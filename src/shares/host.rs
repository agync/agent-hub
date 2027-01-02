//! Isolated embedded Tendril 0.9.0 `ShareHost` and `artifact-share/v1` server.
//!
//! Built only with `#[cfg(all(feature = "shares", unix))]`. Managed exclusively
//! by [`super::Slot`].

use std::collections::{HashMap, HashSet};
use std::io::Read;
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex as StdMutex, Weak};
use std::time::Duration;

use tendril_core::crypto::{b64url_decode_array, b64url_encode, is_valid_ed25519_public_key};
use tendril_core::error::CoreError;
use tendril_core::identity::EndpointIdentity;
use tendril_core::relay_auth::{RelayAuthRole, RelayAuthSecret, RelayTicket, verify_relay_ticket};
use tendril_core::roster::Roster;
use tendril_core::session::SessionCloseCode;
use tendril_core::share::{ShareAudience, ShareDroppedHint};
use tendril_core::v2::canonical_relay_host;
use tendril_runtime::{
    ConcurrentV2Session, DEFAULT_PRE_AUTH_TIMEOUT, HalfOpenGuard, InboundQueue, InboundRouter,
    IssueShareOptions, P2pOptions, P2pRelayMode, PathStream, RelayClientAuth, RelayListenerConfig,
    RosterAccess, RosterStamp, SessionEvent, ShareGuestQuota, ShareHostSupervisor, ShareP2pConfig,
    ShareRelayConfig, StateStore, V2ResponderState, V2SessionDriver, recv_routed,
};
use tokio::sync::{Mutex as AsyncMutex, Notify, Semaphore, watch};
use tokio::task::JoinSet;

use super::protocol::{
    self, CHUNK_MAX_BYTES, ErrorResponse, MAX_ARTIFACT_BYTES, MetaResponse, NotModifiedResponse,
    PRE_FETCH_IDLE_TIMEOUT, PROTOCOL_VERSION, TRANSFER_CONCURRENCY, TRANSFER_DEADLINE,
};
use super::{ClaimedDeviceView, IssueParams, IssuedPublicShare, LiveShareSummary};
use crate::config::{self, ShareP2p, Shares as Settings};
use crate::error::{Error, Result};
use crate::phones::qr;
use crate::store::public_shares::{self, NewPublicShare, ResolveOutcome};

/// Endpoint-wide ceiling on simultaneous authenticated public share sessions.
const SHARE_GUEST_MAX_TOTAL: usize = 16;

/// Largest `/v1/relay` auth file accepted from `HUB_SHARES_RELAY_AUTH_FILE`.
const RELAY_AUTH_FILE_MAX: u64 = 64 * 1024;

/// How long an accept loop waits on its queue before checking again.
const QUEUE_WAIT: Duration = Duration::from_secs(3600);

/// Periodic check for retiring an idle host when no active shares remain.
const IDLE_CHECK: Duration = Duration::from_secs(5);

/// Maximum wait for a close frame to leave before shutting the session.
const CLOSE_WAIT: Duration = Duration::from_secs(2);

/// Maximum brief wait for the client to send `CLOSE(1000)` after `not_modified`.
const CLIENT_CLOSE_WAIT: Duration = Duration::from_secs(5);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum ClientCloseWait {
    None,
    Brief,
    UntilDeadline,
}

fn close_wait_budget(
    mode: ClientCloseWait,
    remaining: Duration,
    brief_wait: Duration,
) -> Option<Duration> {
    match mode {
        ClientCloseWait::None => None,
        ClientCloseWait::Brief => Some(remaining.min(brief_wait)),
        ClientCloseWait::UntilDeadline => Some(remaining),
    }
}

/// Maximum wait for active sessions to drain on shutdown.
const DRAIN_WAIT: Duration = Duration::from_secs(5);

/// Dedicated Tendril `ShareHost` isolated from `src/phones/`.
pub struct Host {
    db: turso::Database,
    data_dir: PathBuf,
    store: Arc<StateStore>,
    /// Shared across `V2SessionDriver::accept_with_store` and post-accept roster reloads.
    store_lock: Arc<AsyncMutex<()>>,
    identity: Arc<EndpointIdentity>,
    access: RosterAccess,
    /// Last on-disk roster stamp known to be loaded into `access`, updated under `store_lock`.
    synced_stamp: Arc<StdMutex<Option<Option<RosterStamp>>>>,
    router: Arc<InboundRouter>,
    supervisor: Arc<ShareHostSupervisor>,
    v2_state: V2ResponderState,
    transfer_sem: Arc<Semaphore>,
    in_flight_issues: AtomicUsize,
    active_sessions: StdMutex<HashMap<String, usize>>,
    live: StdMutex<Vec<Weak<ConcurrentV2Session>>>,
    idle_notify: Arc<Notify>,
    tasks: StdMutex<Vec<tokio::task::JoinHandle<()>>>,
    work: StdMutex<JoinSet<()>>,
}

impl Host {
    pub(super) async fn start(
        db: &turso::Database,
        data_dir: &Path,
        settings: &Settings,
        relay_override: Option<String>,
        p2p_override: Option<P2pOptions>,
        slot_current: Arc<StdMutex<Option<Arc<Host>>>>,
        slot_turn: Arc<AsyncMutex<()>>,
    ) -> Result<Arc<Self>> {
        config::private_dir(&settings.state_dir)?;
        let store = Arc::new(StateStore::open_or_create(&settings.state_dir).map_err(tendril)?);
        let identity = Arc::new(store.load_or_generate_identity(None).map_err(tendril)?);

        let relay_auth = if relay_override.is_none() {
            read_relay_auth(
                settings.relay_auth_file.as_deref(),
                settings.relay.as_deref(),
                &identity,
            )?
        } else {
            None
        };

        let access = RosterAccess::from_store(Arc::clone(&store))
            .map_err(tendril)?
            .with_local_signer(
                identity.host_id(),
                identity.signing_key().public_key().clone(),
            );
        let router = Arc::new(InboundRouter::new());
        router.set_pair_enabled(false);
        router.set_v2_pair_enabled(false);

        let quota = ShareGuestQuota::with_max_total(SHARE_GUEST_MAX_TOTAL);
        let v2_state = V2ResponderState::new()
            .with_refusal_state(router.refusal_state().clone())
            .with_share_guest_quota(quota.clone());
        v2_state.set_accept_streams(false);

        let mut supervisor = ShareHostSupervisor::with_roster_access(
            (*identity).clone(),
            access.clone(),
            Arc::clone(&router),
            quota,
        );
        // Each standby pool adds 2 sockets per share, which would trip a
        // default tendril-relay's max_active_per_ip (64) at 21 shares.
        let relay_listener_config = RelayListenerConfig::new().without_standby();
        if let Some(url) = relay_override {
            supervisor = supervisor
                .with_relay(ShareRelayConfig::new(url).with_listener_config(relay_listener_config));
        } else {
            if let Some(ref url) = settings.relay {
                supervisor = supervisor.with_relay(
                    ShareRelayConfig::new(url.clone())
                        .with_auth(relay_auth)
                        .with_listener_config(relay_listener_config),
                );
            }
            if let Some(opts) = p2p_override {
                supervisor = supervisor.with_p2p(ShareP2pConfig::from_options(opts));
            } else if settings.p2p == ShareP2p::N0 {
                supervisor = supervisor.with_p2p(ShareP2pConfig::new(P2pRelayMode::N0Public));
            }
        }
        let supervisor = Arc::new(supervisor);

        if let Err(err) = reconcile_on_startup(db, &supervisor).await {
            supervisor.shutdown().await;
            router.close();
            return Err(err);
        }
        if let Err(err) = supervisor.rehydrate_from_roster().await.map_err(tendril) {
            supervisor.shutdown().await;
            router.close();
            return Err(err);
        }
        let synced_stamp: Arc<StdMutex<Option<Option<RosterStamp>>>> =
            Arc::new(StdMutex::new(None));
        let init_sync = {
            let store = Arc::clone(&store);
            let access = access.clone();
            let synced = Arc::clone(&synced_stamp);
            tokio::task::spawn_blocking(move || sync_roster_locked(&store, &access, &synced)).await
        };
        match init_sync {
            Ok(Ok(())) => {}
            Ok(Err(err)) => {
                supervisor.shutdown().await;
                router.close();
                return Err(tendril(err));
            }
            Err(err) => {
                supervisor.shutdown().await;
                router.close();
                return Err(Error::Engine(format!(
                    "shares: initial roster sync failed: {err}"
                )));
            }
        }
        Arc::clone(&supervisor).start_expiry_sweep();

        let host = Arc::new(Self {
            db: db.clone(),
            data_dir: data_dir.to_path_buf(),
            store,
            store_lock: Arc::new(AsyncMutex::new(())),
            identity,
            access,
            synced_stamp,
            router: Arc::clone(&router),
            supervisor,
            v2_state,
            transfer_sem: Arc::new(Semaphore::new(TRANSFER_CONCURRENCY)),
            in_flight_issues: AtomicUsize::new(0),
            active_sessions: StdMutex::new(HashMap::new()),
            live: StdMutex::new(Vec::new()),
            idle_notify: Arc::new(Notify::new()),
            tasks: StdMutex::new(Vec::new()),
            work: StdMutex::new(JoinSet::new()),
        });

        let (_v2_pair_queue, v2_session_queue) = router.split_v2_queues();
        let sessions = drain(&host, v2_session_queue);
        let idle = spawn_idle_task(&host, slot_current, slot_turn);
        host.tasks
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .extend([sessions, idle]);

        tracing::info!(
            p2p = ?settings.p2p,
            relay = settings.relay.is_some(),
            "shares: dedicated Tendril ShareHost started",
        );
        Ok(host)
    }

    pub(super) async fn issue(
        &self,
        db: &turso::Database,
        params: IssueParams,
        settings: &Settings,
        audience: ShareAudience,
        label: Option<String>,
    ) -> Result<IssuedPublicShare> {
        // Reclaim expired Tendril entries before checking the 64-share cap.
        self.supervisor
            .sweep_expired_once(unix_secs())
            .await
            .map_err(tendril)?;

        let (cap, _path) =
            protocol::expected_capability(&params.artifact_id, params.pinned_version);
        let mut opts = IssueShareOptions::new(vec![cap])
            .with_ttl_secs(params.ttl_secs)
            .with_audience(audience)
            .with_host_name(settings.display_name.clone())
            .with_advertise_local(false);
        if let Some(ref text) = label {
            opts = opts.with_label(text.clone());
        }

        let issued = self
            .supervisor
            .issue_share_uri(opts, Vec::new())
            .await
            .map_err(tendril)?;

        let url = format!("{}#{}", settings.viewer_url, issued.uri);
        let qr = match qr::Matrix::encode(&url) {
            Ok(matrix) => matrix,
            Err(err) => {
                let _ = self.supervisor.withdraw_share(&issued.share_id).await;
                return Err(err);
            }
        };
        let expires_at = match issued.expires_at {
            Some(ts) => match format_unix_rfc3339(ts) {
                Some(formatted) => Some(formatted),
                None => {
                    let _ = self.supervisor.withdraw_share(&issued.share_id).await;
                    return Err(Error::InvalidArgument(
                        "share expiry timestamp cannot be formatted as RFC 3339".to_string(),
                    ));
                }
            },
            None => None,
        };
        let label_text = label.unwrap_or_default();
        let warnings: Vec<String> = issued
            .dropped
            .into_iter()
            .map(format_dropped_warning)
            .collect();

        let inserted = match public_shares::insert(
            db,
            NewPublicShare {
                share_id: &issued.share_id,
                artifact_id: &params.artifact_id,
                pinned_version: params.pinned_version,
                require_protected: params.require_protected,
                audience: &params.audience,
                max_devices: audience.max_devices(),
                label: &label_text,
                expires_at: expires_at.as_deref(),
            },
        )
        .await
        {
            Ok(row) => row,
            Err(err) => {
                let _ = self.supervisor.withdraw_share(&issued.share_id).await;
                return Err(err);
            }
        };

        Ok(IssuedPublicShare {
            share_id: issued.share_id,
            url,
            tendril_uri: issued.uri,
            qr,
            pinned_version: params.pinned_version,
            resolved_version: params.resolved_version,
            require_protected: params.require_protected,
            audience: params.audience,
            max_devices: audience.max_devices(),
            label: label_text,
            created_at: inserted.created_at,
            expires_at,
            warnings,
        })
    }

    pub(super) async fn withdraw(&self, share_id: &str) -> Result<()> {
        match self.supervisor.withdraw_share(share_id).await {
            Ok(()) | Err(tendril_runtime::RuntimeError::Core(CoreError::ShareNotFound(_))) => {}
            Err(err) => return Err(tendril(err)),
        }
        self.idle_notify.notify_one();
        Ok(())
    }

    pub(super) async fn kick_device(&self, share_id: &str, device_id: &str) -> Result<()> {
        self.supervisor
            .kick_share_device(share_id, device_id)
            .await
            .map_err(tendril)
    }

    pub(super) fn live_summaries(&self) -> HashMap<String, LiveShareSummary> {
        let summaries = match self.supervisor.list_shares() {
            Ok(list) => list,
            Err(err) => {
                tracing::debug!(
                    error = %tendril_runtime::redact::redact_error(&err),
                    "shares: could not read live Tendril share summaries",
                );
                return HashMap::new();
            }
        };
        let active = self
            .active_sessions
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        summaries
            .into_iter()
            .map(|summary| {
                let active_sessions = active.get(&summary.share_id).copied().unwrap_or(0);
                let claimed_devices = summary
                    .claimed_devices
                    .into_iter()
                    .map(|dev| ClaimedDeviceView {
                        device_id: dev.device_id,
                        name: dev.name,
                        claimed_at: dev.claimed_at,
                        kicked: dev.kicked,
                    })
                    .collect();
                (
                    summary.share_id.clone(),
                    LiveShareSummary {
                        share_id: summary.share_id,
                        active_sessions,
                        claimed_devices,
                    },
                )
            })
            .collect()
    }

    pub(super) async fn shutdown(&self) {
        self.router.close();
        self.supervisor.shutdown().await;
        let tasks: Vec<_> = self
            .tasks
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .drain(..)
            .collect();
        for task in tasks {
            task.abort();
        }
        let live: Vec<_> = self
            .live
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .drain(..)
            .collect();
        for weak in live {
            if let Some(session) = weak.upgrade() {
                close_session(&session, SessionCloseCode::NORMAL, "the hub is stopping").await;
            }
        }
        let mut work = std::mem::take(
            &mut *self
                .work
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner),
        );
        let drained = tokio::time::timeout(DRAIN_WAIT, async {
            while work.join_next().await.is_some() {}
        })
        .await;
        if drained.is_err() {
            tracing::warn!("shares: sessions did not finish in time; aborting");
            work.abort_all();
            while work.join_next().await.is_some() {}
        }
    }

    fn track(&self, fut: impl std::future::Future<Output = ()> + Send + 'static) {
        let mut set = self
            .work
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        while set.try_join_next().is_some() {}
        set.spawn(fut);
    }

    pub(super) fn begin_issue(self: &Arc<Self>) -> IssueGuard {
        self.in_flight_issues.fetch_add(1, Ordering::AcqRel);
        IssueGuard {
            host: Arc::clone(self),
        }
    }

    fn is_idle(&self) -> bool {
        if self.in_flight_issues.load(Ordering::Acquire) > 0 {
            return false;
        }
        let has_work = {
            let mut set = self
                .work
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            while set.try_join_next().is_some() {}
            !set.is_empty()
        };
        if has_work {
            return false;
        }
        let active_empty = self
            .active_sessions
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .is_empty();
        if !active_empty {
            return false;
        }
        let mut live = self
            .live
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        live.retain(|weak| weak.strong_count() > 0);
        live.is_empty()
    }

    async fn handle_stream(self: Arc<Self>, stream: Box<dyn PathStream>, guard: HalfOpenGuard) {
        let driver = match V2SessionDriver::accept_with_store(
            stream,
            &self.identity,
            &self.store,
            &self.store_lock,
            unix_secs(),
            &self.v2_state,
            Some(self.router.v2_session_rate_limiter()),
            Some(guard),
            DEFAULT_PRE_AUTH_TIMEOUT,
        )
        .await
        {
            Ok(driver) => driver,
            Err(err) => {
                tracing::debug!(
                    error = %tendril_runtime::redact::redact_error(&err),
                    "shares: a share session was refused",
                );
                return;
            }
        };

        let Some(sid) = driver.matched_share_sid().map(str::to_string) else {
            let mut driver = driver;
            let _ = tokio::time::timeout(
                CLOSE_WAIT,
                driver.send_close(SessionCloseCode::POLICY_VIOLATION, "not a share session"),
            )
            .await;
            return;
        };

        // `accept_with_store` persists Claim roster updates directly to disk
        // and consumes `take_pending_claimed_device()` internally. Check the
        // on-disk stamp against `synced_stamp` under `store_lock` so concurrent
        // Claim handshakes always wait until the latest roster is loaded.
        {
            let _held = self.store_lock.lock().await;
            let store = Arc::clone(&self.store);
            let access = self.access.clone();
            let synced_stamp = Arc::clone(&self.synced_stamp);
            match tokio::task::spawn_blocking(move || {
                sync_roster_locked(&store, &access, &synced_stamp)
            })
            .await
            {
                Ok(Ok(())) => {}
                Ok(Err(err)) => {
                    tracing::warn!(
                        share_id = %sid,
                        error = %tendril_runtime::redact::redact_error(&err),
                        "shares: failed to reload roster after share accept",
                    );
                    let mut driver = driver;
                    let _ = tokio::time::timeout(
                        CLOSE_WAIT,
                        driver.send_close(SessionCloseCode::INTERNAL_ERROR, "roster reload failed"),
                    )
                    .await;
                    return;
                }
                Err(err) => {
                    tracing::warn!(
                        share_id = %sid,
                        error = %err,
                        "shares: roster reload task failed",
                    );
                    return;
                }
            }
        }

        let session = Arc::new(driver.into_concurrent());
        {
            let mut live = self
                .live
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            live.retain(|weak| weak.strong_count() > 0);
            live.push(Arc::downgrade(&session));
        }
        let _active_guard = ActiveSessionGuard::new(Arc::clone(&self), sid.clone());
        self.serve_share(&session, &sid).await;
    }

    async fn serve_share(&self, session: &Arc<ConcurrentV2Session>, sid: &str) {
        let roster = self.supervisor.roster_access().roster();

        let first_frame =
            match tokio::time::timeout(PRE_FETCH_IDLE_TIMEOUT, next_app_frame(session, roster))
                .await
            {
                Ok(Some(frame)) => frame,
                Ok(None) => return,
                Err(_) => {
                    close_session(session, SessionCloseCode::NORMAL, "fetch timed out").await;
                    return;
                }
            };

        let req = match protocol::parse_fetch_request(&first_frame) {
            Ok(req) => req,
            Err(reason) => {
                close_session(session, SessionCloseCode::PROTOCOL_ERROR, reason).await;
                return;
            }
        };

        // Single reader task for the rest of the session: enforces fetch-once
        // semantics and wakes the streaming loop immediately on disconnect.
        let (cancel_tx, cancel_rx) = watch::channel(false);
        let mut watcher = {
            let session = Arc::clone(session);
            let roster = Arc::clone(roster);
            tokio::spawn(async move {
                loop {
                    match session.next_event_locked_now(&roster).await {
                        Ok(Some(SessionEvent::AppData(_))) => {
                            close_session(
                                &session,
                                SessionCloseCode::PROTOCOL_ERROR,
                                "only one fetch request is allowed per session",
                            )
                            .await;
                            let _ = cancel_tx.send(true);
                            break;
                        }
                        Ok(Some(SessionEvent::Closed { .. })) | Ok(None) | Err(_) => {
                            let _ = cancel_tx.send(true);
                            break;
                        }
                        Ok(Some(_)) => continue,
                    }
                }
            })
        };

        let deadline = tokio::time::Instant::now() + TRANSFER_DEADLINE;
        let wait_mode = match tokio::time::timeout_at(
            deadline,
            self.serve_fetch(session, sid, req, roster, cancel_rx),
        )
        .await
        {
            Ok(mode) => mode,
            Err(_) => {
                close_session(session, SessionCloseCode::NORMAL, "transfer deadline").await;
                ClientCloseWait::None
            }
        };

        let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
        if let Some(budget) = close_wait_budget(wait_mode, remaining, CLIENT_CLOSE_WAIT) {
            if budget.is_zero() {
                if !watcher.is_finished() {
                    watcher.abort();
                    close_session(session, SessionCloseCode::NORMAL, "done").await;
                }
            } else if tokio::time::timeout(budget, &mut watcher).await.is_err() {
                watcher.abort();
                close_session(session, SessionCloseCode::NORMAL, "done").await;
            }
        } else {
            watcher.abort();
        }
    }

    /// Serves one validated `fetch` request and reports how long the caller
    /// should wait for the client's `CLOSE(1000)` frame.
    async fn serve_fetch(
        &self,
        session: &Arc<ConcurrentV2Session>,
        sid: &str,
        req: protocol::FetchRequest,
        roster: &Arc<StdMutex<Roster>>,
        mut cancel_rx: watch::Receiver<bool>,
    ) -> ClientCloseWait {
        let now_rfc3339 = crate::store::now_rfc3339();
        let resolved = match public_shares::resolve_for_fetch(&self.db, sid, &now_rfc3339).await {
            Ok(ResolveOutcome::Ok(resolved)) => *resolved,
            Ok(ResolveOutcome::MissingOrInactive) => {
                send_error_and_close(
                    session,
                    "share_revoked",
                    "this share link is no longer active",
                )
                .await;
                return ClientCloseWait::None;
            }
            Ok(ResolveOutcome::Expired) => {
                send_error_and_close(session, "share_expired", "this share link has expired").await;
                return ClientCloseWait::None;
            }
            Ok(ResolveOutcome::PolicyBlocked) => {
                send_error_and_close(
                    session,
                    "policy_blocked",
                    "this share requires an encrypted artifact version",
                )
                .await;
                return ClientCloseWait::None;
            }
            Err(err) => {
                tracing::warn!(
                    share_id = %sid,
                    error = %err,
                    "shares: failed to resolve shared artifact",
                );
                close_session(
                    session,
                    SessionCloseCode::INTERNAL_ERROR,
                    "share lookup failed",
                )
                .await;
                return ClientCloseWait::None;
            }
        };

        let (_cap, expected_path) =
            protocol::expected_capability(&resolved.artifact_id, resolved.pinned_version);
        let (auth_res, _audit) =
            session.authorize_path_locked("artifact.read", &expected_path, unix_secs(), roster);
        if let Err(err) = auth_res {
            let (code, message) = match err {
                CoreError::ShareExpired => ("share_expired", "this share link has expired"),
                CoreError::ShareDeviceKicked => (
                    "share_device_kicked",
                    "this device no longer has access to the share",
                ),
                CoreError::ShareNotFound(_) => {
                    ("share_revoked", "this share link is no longer active")
                }
                _ => (
                    "unauthorized",
                    "share does not grant access to this artifact",
                ),
            };
            send_error_and_close(session, code, message).await;
            return ClientCloseWait::None;
        }

        if resolved.size_bytes < 0 || resolved.size_bytes as u64 > MAX_ARTIFACT_BYTES {
            send_error_and_close(session, "too_large", "artifact exceeds maximum share size").await;
            return ClientCloseWait::None;
        }
        let expected_len = resolved.size_bytes as u64;

        let full_path = match resolve_blob_path(&self.data_dir, &resolved.path) {
            Ok(path) => path,
            Err(_) => {
                send_error_and_close(session, "not_found", "artifact version is not available")
                    .await;
                return ClientCloseWait::None;
            }
        };

        // Hold off concurrent delete/squash/backup across digest backfill and fd open.
        let holding = crate::store::hold_removals().await;
        let sha256 = match resolved.sha256 {
            Some(hex) if protocol::is_valid_sha256_hex(&hex) => hex,
            _ => {
                match public_shares::ensure_version_sha256(
                    &self.db,
                    &self.data_dir,
                    &resolved.artifact_id,
                    resolved.version,
                    &resolved.path,
                )
                .await
                {
                    Ok(hex) => hex,
                    Err(Error::NotFound(_)) => {
                        drop(holding);
                        send_error_and_close(
                            session,
                            "not_found",
                            "artifact version is not available",
                        )
                        .await;
                        return ClientCloseWait::None;
                    }
                    Err(err) => {
                        drop(holding);
                        tracing::warn!(
                            share_id = %sid,
                            error = %err,
                            "shares: failed to compute artifact digest",
                        );
                        close_session(session, SessionCloseCode::INTERNAL_ERROR, "digest failed")
                            .await;
                        return ClientCloseWait::None;
                    }
                }
            }
        };

        if req.if_none_match_sha256.as_deref() == Some(sha256.as_str()) {
            drop(holding);
            let frame = protocol::encode_control(&NotModifiedResponse {
                v: PROTOCOL_VERSION,
                op: "not_modified",
                version: resolved.version,
                sha256,
            });
            return if session.send_data(&frame).await.is_ok() {
                ClientCloseWait::Brief
            } else {
                ClientCloseWait::None
            };
        }

        let open_res = tokio::task::spawn_blocking(move || open_regular_blob(&full_path)).await;
        drop(holding);
        let mut file = match open_res {
            Ok(Ok((file, file_len)))
                if file_len == expected_len && file_len <= MAX_ARTIFACT_BYTES =>
            {
                file
            }
            Ok(Ok(_)) => {
                tracing::warn!(share_id = %sid, "shares: artifact blob length mismatch");
                close_session(
                    session,
                    SessionCloseCode::INTERNAL_ERROR,
                    "artifact size mismatch",
                )
                .await;
                return ClientCloseWait::None;
            }
            Ok(Err(err)) if err.kind() == std::io::ErrorKind::NotFound => {
                send_error_and_close(session, "not_found", "artifact version is not available")
                    .await;
                return ClientCloseWait::None;
            }
            Ok(Err(err)) => {
                tracing::warn!(share_id = %sid, error = %err, "shares: failed to open blob");
                close_session(session, SessionCloseCode::INTERNAL_ERROR, "read failed").await;
                return ClientCloseWait::None;
            }
            Err(err) => {
                tracing::warn!(share_id = %sid, error = %err, "shares: blob open task failed");
                close_session(session, SessionCloseCode::INTERNAL_ERROR, "read failed").await;
                return ClientCloseWait::None;
            }
        };

        if *cancel_rx.borrow() {
            return ClientCloseWait::None;
        }
        let _permit = tokio::select! {
            biased;
            changed = cancel_rx.changed() => {
                let _ = changed;
                return ClientCloseWait::None;
            }
            acquired = self.transfer_sem.clone().acquire_owned() => match acquired {
                Ok(permit) => permit,
                Err(_) => {
                    close_session(session, SessionCloseCode::INTERNAL_ERROR, "hub stopping").await;
                    return ClientCloseWait::None;
                }
            },
        };

        if *cancel_rx.borrow() {
            return ClientCloseWait::None;
        }
        if session.tick_locked(unix_secs(), roster).await.is_err() {
            return ClientCloseWait::None;
        }

        let meta_frame = protocol::encode_control(&MetaResponse {
            v: PROTOCOL_VERSION,
            op: "meta",
            title: resolved.title,
            description: resolved.description,
            kind: resolved.kind,
            version: resolved.version,
            live_tracking: resolved.pinned_version.is_none(),
            protected: resolved.protected,
            envelope: resolved.envelope,
            size_bytes: resolved.size_bytes,
            sha256,
            chunks: protocol::chunk_count(expected_len),
            updated_at: resolved.updated_at,
        });
        if session.send_data(&meta_frame).await.is_err() {
            return ClientCloseWait::None;
        }

        let mut seq: u32 = 0;
        let mut total_sent: u64 = 0;
        let mut buf = vec![0u8; CHUNK_MAX_BYTES];
        loop {
            if *cancel_rx.borrow() {
                return ClientCloseWait::None;
            }
            if let Err(err) = session.tick_locked(unix_secs(), roster).await {
                tracing::debug!(
                    share_id = %sid,
                    error = %tendril_runtime::redact::redact_error(&err),
                    "shares: closing transfer after roster update",
                );
                return ClientCloseWait::None;
            }
            let (next_file, next_buf, read_res) = match tokio::task::spawn_blocking(move || {
                let res = read_full_chunk(&mut file, &mut buf);
                (file, buf, res)
            })
            .await
            {
                Ok(triple) => triple,
                Err(err) => {
                    tracing::warn!(share_id = %sid, error = %err, "shares: chunk read task failed");
                    close_session(session, SessionCloseCode::INTERNAL_ERROR, "read failed").await;
                    return ClientCloseWait::None;
                }
            };
            file = next_file;
            buf = next_buf;
            let filled = match read_res {
                Ok(n) => n,
                Err(err) => {
                    tracing::warn!(share_id = %sid, error = %err, "shares: failed reading blob");
                    close_session(session, SessionCloseCode::INTERNAL_ERROR, "read failed").await;
                    return ClientCloseWait::None;
                }
            };
            if filled == 0 {
                break;
            }
            if *cancel_rx.borrow() {
                return ClientCloseWait::None;
            }
            if let Err(err) = session.tick_locked(unix_secs(), roster).await {
                tracing::debug!(
                    share_id = %sid,
                    error = %tendril_runtime::redact::redact_error(&err),
                    "shares: closing transfer after roster update",
                );
                return ClientCloseWait::None;
            }
            let frame = protocol::encode_chunk(seq, &buf[..filled]);
            if session.send_data(&frame).await.is_err() {
                return ClientCloseWait::None;
            }
            seq = match seq.checked_add(1) {
                Some(next) => next,
                None => {
                    close_session(
                        session,
                        SessionCloseCode::INTERNAL_ERROR,
                        "chunk sequence overflow",
                    )
                    .await;
                    return ClientCloseWait::None;
                }
            };
            total_sent = total_sent.saturating_add(filled as u64);
        }

        if total_sent != expected_len {
            tracing::warn!(share_id = %sid, "shares: artifact blob length changed during transfer");
            close_session(
                session,
                SessionCloseCode::INTERNAL_ERROR,
                "artifact size mismatch",
            )
            .await;
            return ClientCloseWait::None;
        }

        if session.send_data(&protocol::encode_done()).await.is_ok() {
            ClientCloseWait::UntilDeadline
        } else {
            ClientCloseWait::None
        }
    }
}

pub(super) struct IssueGuard {
    host: Arc<Host>,
}

impl Drop for IssueGuard {
    fn drop(&mut self) {
        if self.host.in_flight_issues.fetch_sub(1, Ordering::AcqRel) == 1 {
            self.host.idle_notify.notify_one();
        }
    }
}

fn sync_roster_locked(
    store: &StateStore,
    access: &RosterAccess,
    synced_stamp: &StdMutex<Option<Option<RosterStamp>>>,
) -> std::result::Result<(), tendril_runtime::RuntimeError> {
    let disk_stamp = store.roster_stamp()?;
    let already_synced = synced_stamp
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
        .as_ref()
        .is_some_and(|known| *known == disk_stamp);
    if !already_synced {
        access.reload()?;
        *synced_stamp
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner) = Some(disk_stamp);
    }
    Ok(())
}

fn format_dropped_warning(dropped: ShareDroppedHint) -> String {
    let reason = tendril_core::redact::redact_text(&dropped.reason);
    let kind = dropped
        .hint
        .split_once(':')
        .map(|(scheme, _)| scheme)
        .filter(|s| {
            !s.is_empty()
                && s.len() <= 16
                && s.bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'+' | b'-' | b'.'))
        })
        .unwrap_or("endpoint");
    format!("dropped {kind} hint ({reason})")
}

struct ActiveSessionGuard {
    host: Arc<Host>,
    sid: String,
}

impl ActiveSessionGuard {
    fn new(host: Arc<Host>, sid: String) -> Self {
        let mut active = host
            .active_sessions
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        *active.entry(sid.clone()).or_insert(0) += 1;
        drop(active);
        Self { host, sid }
    }
}

impl Drop for ActiveSessionGuard {
    fn drop(&mut self) {
        let mut active = self
            .host
            .active_sessions
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        if let Some(count) = active.get_mut(&self.sid) {
            *count = count.saturating_sub(1);
            if *count == 0 {
                active.remove(&self.sid);
            }
        }
        drop(active);
        self.host.idle_notify.notify_one();
    }
}

fn drain(host: &Arc<Host>, queue: InboundQueue) -> tokio::task::JoinHandle<()> {
    let host = Arc::downgrade(host);
    tokio::spawn(async move {
        loop {
            let (stream, guard) = match recv_routed(&queue, QUEUE_WAIT).await {
                Ok(Some(next)) => next,
                Ok(None) => break,
                Err(()) => continue,
            };
            let Some(host) = host.upgrade() else { break };
            let runner = Arc::clone(&host);
            host.track(async move { runner.handle_stream(stream, guard).await });
        }
    })
}

fn spawn_idle_task(
    host: &Arc<Host>,
    slot_current: Arc<StdMutex<Option<Arc<Host>>>>,
    slot_turn: Arc<AsyncMutex<()>>,
) -> tokio::task::JoinHandle<()> {
    let weak = Arc::downgrade(host);
    let notify = Arc::clone(&host.idle_notify);
    tokio::spawn(async move {
        let mut ticker = tokio::time::interval(IDLE_CHECK);
        ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        ticker.tick().await;
        loop {
            tokio::select! {
                _ = ticker.tick() => {}
                _ = notify.notified() => {}
            }
            let Some(host) = weak.upgrade() else { break };
            if !host.is_idle() {
                continue;
            }
            match public_shares::any_active(&host.db).await {
                Ok(false) => {}
                Ok(true) => continue,
                Err(err) => {
                    tracing::debug!(error = %err, "shares: failed checking active shares");
                    continue;
                }
            }
            // Stop on a separate task because shutdown aborts this idle loop.
            let slot_current = Arc::clone(&slot_current);
            let slot_turn = Arc::clone(&slot_turn);
            tokio::spawn(async move {
                let _turn = slot_turn.lock().await;
                let matches_current = slot_current
                    .lock()
                    .unwrap_or_else(std::sync::PoisonError::into_inner)
                    .as_ref()
                    .is_some_and(|current| Arc::ptr_eq(current, &host));
                if !matches_current || !host.is_idle() {
                    return;
                }
                match public_shares::any_active(&host.db).await {
                    Ok(false) => {}
                    Ok(true) => return,
                    Err(err) => {
                        tracing::debug!(error = %err, "shares: failed re-checking active shares");
                        return;
                    }
                }
                slot_current
                    .lock()
                    .unwrap_or_else(std::sync::PoisonError::into_inner)
                    .take();
                tracing::info!("shares: no active shares or sessions remain; ShareHost stops");
                host.shutdown().await;
            });
        }
    })
}

async fn reconcile_on_startup(
    db: &turso::Database,
    supervisor: &ShareHostSupervisor,
) -> Result<()> {
    // Prune expired Tendril entries so live roster matches unexpired hub rows.
    let _ = supervisor
        .sweep_expired_once(unix_secs())
        .await
        .map_err(tendril)?;

    let db_active: HashSet<String> = public_shares::list_active_ids(db)
        .await?
        .into_iter()
        .collect();
    let roster_shares: HashSet<String> = supervisor
        .list_shares()
        .map_err(tendril)?
        .into_iter()
        .map(|summary| summary.share_id)
        .collect();

    for sid in roster_shares.difference(&db_active) {
        match supervisor.withdraw_share(sid).await {
            Ok(()) | Err(tendril_runtime::RuntimeError::Core(CoreError::ShareNotFound(_))) => {}
            Err(err) => {
                tracing::warn!(
                    share_id = %sid,
                    error = %tendril_runtime::redact::redact_error(&err),
                    "shares: failed to withdraw orphaned share from Tendril roster",
                );
            }
        }
    }

    let missing: Vec<String> = db_active.difference(&roster_shares).cloned().collect();
    if !missing.is_empty() {
        let count = public_shares::mark_revoked_batch(db, &missing).await?;
        tracing::warn!(
            count,
            "shares: marked active share rows revoked because they are absent from Tendril roster",
        );
    }
    Ok(())
}

async fn next_app_frame(
    session: &Arc<ConcurrentV2Session>,
    roster: &Arc<StdMutex<Roster>>,
) -> Option<Vec<u8>> {
    loop {
        match session.next_event_locked_now(roster).await {
            Ok(Some(SessionEvent::AppData(frame))) => return Some(frame),
            Ok(Some(SessionEvent::Closed { .. })) | Ok(None) | Err(_) => return None,
            Ok(Some(_)) => continue,
        }
    }
}

async fn send_error_and_close(
    session: &Arc<ConcurrentV2Session>,
    code: &'static str,
    message: &'static str,
) {
    let frame = protocol::encode_control(&ErrorResponse {
        v: PROTOCOL_VERSION,
        op: "error",
        code,
        message,
    });
    let _ = tokio::time::timeout(CLOSE_WAIT, session.send_data(&frame)).await;
    close_session(session, SessionCloseCode::POLICY_VIOLATION, code).await;
}

async fn close_session(session: &Arc<ConcurrentV2Session>, code: u16, reason: &str) {
    let _ = tokio::time::timeout(CLOSE_WAIT, session.send_close(code, reason)).await;
    session.shutdown();
}

/// Read and validate `HUB_SHARES_RELAY_AUTH_FILE` (owner-only regular file,
/// at most 64 KiB, wiped via `Zeroizing`). Accepts either a raw HMAC secret or
/// a non-self-issued wildcard (`target_pub == "*"`, `role != Dial`) register ticket.
fn read_relay_auth(
    path: Option<&Path>,
    relay_url: Option<&str>,
    identity: &EndpointIdentity,
) -> Result<Option<RelayClientAuth>> {
    let Some(path) = path else {
        return Ok(None);
    };
    let meta = std::fs::symlink_metadata(path).map_err(|err| {
        Error::Config(format!(
            "HUB_SHARES_RELAY_AUTH_FILE {} cannot be read: {err}",
            path.display()
        ))
    })?;
    if !meta.is_file() || meta.len() > RELAY_AUTH_FILE_MAX {
        return Err(Error::Config(format!(
            "HUB_SHARES_RELAY_AUTH_FILE {} must be a regular file of at most {RELAY_AUTH_FILE_MAX} bytes",
            path.display()
        )));
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        if meta.permissions().mode() & 0o077 != 0 {
            return Err(Error::Config(format!(
                "HUB_SHARES_RELAY_AUTH_FILE {} holds secrets and must be readable by its \
                 owner only (chmod 600)",
                path.display()
            )));
        }
    }

    let raw = zeroize::Zeroizing::new(std::fs::read(path)?);
    let mut trimmed: &[u8] = &raw;
    while let Some(&b) = trimmed.last() {
        if matches!(b, b'\n' | b'\r') {
            trimmed = &trimmed[..trimmed.len() - 1];
        } else {
            break;
        }
    }
    if trimmed.is_empty() {
        return Err(Error::Config(format!(
            "HUB_SHARES_RELAY_AUTH_FILE {} must not be empty",
            path.display()
        )));
    }

    let leading = trimmed
        .iter()
        .position(|b| !b.is_ascii_whitespace())
        .ok_or_else(|| {
            Error::Config(format!(
                "HUB_SHARES_RELAY_AUTH_FILE {} must not be empty",
                path.display()
            ))
        })?;
    if trimmed[leading] == b'{' {
        let ticket: RelayTicket = serde_json::from_slice(&trimmed[leading..]).map_err(|err| {
            Error::Config(format!(
                "HUB_SHARES_RELAY_AUTH_FILE {} is not a valid relay ticket: line {} column {}",
                path.display(),
                err.line(),
                err.column()
            ))
        })?;
        validate_wildcard_register_ticket(&ticket, relay_url, identity, path)?;
        return Ok(Some(RelayClientAuth::Ticket(ticket)));
    }

    let secret = RelayAuthSecret::from_bytes(trimmed).map_err(|_| {
        Error::Config(format!(
            "HUB_SHARES_RELAY_AUTH_FILE {} must hold a valid HMAC secret (1..=4096 bytes)",
            path.display()
        ))
    })?;
    Ok(Some(RelayClientAuth::HmacSecret(secret)))
}

fn validate_wildcard_register_ticket(
    ticket: &RelayTicket,
    relay_url: Option<&str>,
    identity: &EndpointIdentity,
    path: &Path,
) -> Result<()> {
    let invalid = |reason: &str| {
        Error::Config(format!(
            "HUB_SHARES_RELAY_AUTH_FILE {} is invalid: {reason}",
            path.display()
        ))
    };
    if ticket.role == RelayAuthRole::Dial {
        return Err(invalid("ticket role must allow register (not dial)"));
    }
    if ticket.target_pub != "*" {
        return Err(invalid(
            "public share relay tickets must use wildcard target_pub \"*\"",
        ));
    }
    let issuer_bytes =
        b64url_decode_array::<32>(&ticket.issuer_pub).map_err(|_| invalid("invalid issuer_pub"))?;
    if !is_valid_ed25519_public_key(&issuer_bytes) {
        return Err(invalid("invalid Ed25519 issuer_pub"));
    }
    let host_ed25519_b64 = b64url_encode(identity.signing_key().public_key().ed25519_bytes());
    if ticket.issuer_pub == host_ed25519_b64 {
        return Err(invalid("relay ticket must not be self-issued"));
    }
    let ticket_host = canonical_relay_host(&ticket.relay_host)
        .map_err(|_| invalid("invalid ticket relay_host"))?;
    let expected_host = if let Some(url_str) = relay_url {
        let parsed = url::Url::parse(url_str).map_err(|_| invalid("invalid HUB_SHARES_RELAY"))?;
        let Some(host) = parsed.host_str() else {
            return Err(invalid("HUB_SHARES_RELAY has no host"));
        };
        canonical_relay_host(host).map_err(|_| invalid("invalid HUB_SHARES_RELAY host"))?
    } else {
        ticket_host
    };
    verify_relay_ticket(
        ticket,
        &[issuer_bytes],
        &expected_host,
        RelayAuthRole::Register,
        &[0u8; 32],
        unix_secs(),
    )
    .map_err(|err| invalid(&tendril_core::redact::redact_text(&err.to_string())))?;
    Ok(())
}

fn resolve_blob_path(data_dir: &Path, rel: &str) -> Result<PathBuf> {
    if rel.is_empty() {
        return Err(Error::InvalidArgument("blob path is empty".to_string()));
    }
    let rel_path = Path::new(rel);
    if !rel_path
        .components()
        .all(|component| matches!(component, Component::Normal(_)))
    {
        return Err(Error::InvalidArgument(format!(
            "blob path '{rel}' is not a safe relative path"
        )));
    }
    Ok(data_dir.join(rel_path))
}

fn open_regular_blob(path: &Path) -> std::io::Result<(std::fs::File, u64)> {
    let meta = std::fs::symlink_metadata(path)?;
    if !meta.is_file() {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidInput,
            "artifact blob is not a regular file",
        ));
    }
    let file = std::fs::File::open(path)?;
    let opened_len = file.metadata()?.len();
    Ok((file, opened_len))
}

fn read_full_chunk(file: &mut std::fs::File, buf: &mut [u8]) -> std::io::Result<usize> {
    let mut filled = 0;
    while filled < buf.len() {
        match file.read(&mut buf[filled..]) {
            Ok(0) => break,
            Ok(n) => filled += n,
            Err(err) if err.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(err) => return Err(err),
        }
    }
    Ok(filled)
}

fn unix_secs() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|since| since.as_secs())
        .unwrap_or(0)
}

fn format_unix_rfc3339(ts: u64) -> Option<String> {
    let secs = i64::try_from(ts).ok()?;
    let dt = time::OffsetDateTime::from_unix_timestamp(secs).ok()?;
    dt.format(&time::format_description::well_known::Rfc3339)
        .ok()
}

fn tendril(err: tendril_runtime::RuntimeError) -> Error {
    match err {
        tendril_runtime::RuntimeError::Core(core) => core_error(&core),
        other => Error::Engine(format!(
            "tendril: {}",
            tendril_runtime::redact::redact_error(&other)
        )),
    }
}

fn core_error(err: &CoreError) -> Error {
    match err {
        CoreError::ShareLimitReached => Error::Conflict(
            "active public share limit (64) reached; revoke or wait for a share to expire"
                .to_string(),
        ),
        CoreError::ShareNotFound(_) => {
            Error::NotFound("Tendril does not know this public share".to_string())
        }
        CoreError::ShareDeviceKicked => {
            Error::Conflict("this device was already kicked from the share".to_string())
        }
        CoreError::ShareExpired => Error::Conflict("this share link has expired".to_string()),
        other => Error::Conflict(format!(
            "tendril: {}",
            tendril_core::redact::redact_text(&other.to_string())
        )),
    }
}

#[cfg(test)]
mod tests {
    use super::{CLIENT_CLOSE_WAIT, ClientCloseWait, close_wait_budget};
    use std::time::Duration;

    #[test]
    fn close_wait_budget_uses_full_remaining_after_done() {
        let remaining = Duration::from_secs(85);
        assert_eq!(
            close_wait_budget(ClientCloseWait::UntilDeadline, remaining, CLIENT_CLOSE_WAIT),
            Some(remaining)
        );
    }

    #[test]
    fn close_wait_budget_caps_brief_wait_at_limit() {
        assert_eq!(
            close_wait_budget(
                ClientCloseWait::Brief,
                Duration::from_secs(85),
                CLIENT_CLOSE_WAIT
            ),
            Some(CLIENT_CLOSE_WAIT)
        );
        let smaller = Duration::from_secs(2);
        assert_eq!(
            close_wait_budget(ClientCloseWait::Brief, smaller, CLIENT_CLOSE_WAIT),
            Some(smaller)
        );
    }

    #[test]
    fn close_wait_budget_returns_none_when_disabled() {
        assert_eq!(
            close_wait_budget(
                ClientCloseWait::None,
                Duration::from_secs(85),
                CLIENT_CLOSE_WAIT
            ),
            None
        );
    }

    #[test]
    fn close_wait_budget_handles_zero_remaining() {
        assert_eq!(
            close_wait_budget(ClientCloseWait::Brief, Duration::ZERO, CLIENT_CLOSE_WAIT),
            Some(Duration::ZERO)
        );
        assert_eq!(
            close_wait_budget(
                ClientCloseWait::UntilDeadline,
                Duration::ZERO,
                CLIENT_CLOSE_WAIT
            ),
            Some(Duration::ZERO)
        );
        assert_eq!(
            close_wait_budget(ClientCloseWait::None, Duration::ZERO, CLIENT_CLOSE_WAIT),
            None
        );
    }
}
