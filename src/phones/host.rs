//! The embedded Tendril host: listeners, pairing, sessions and the roster.
//!
//! Built only with the `phones` feature. [`super::Slot`] starts and stops it.

use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant};

use tendril_core::identity::EndpointIdentity;
use tendril_core::pairing::{
    EnrollmentPolicy, IssueOptions, PairOutcome, PairingCodeKind, PairingConfig, PairingManager,
    PairingPathKind,
};
use tendril_core::roster::PeerState;
use tendril_core::session::SessionCloseCode;
use tendril_core::v2::V2PairOutcome;
use tendril_runtime::announce::unix_ms;
use tendril_runtime::providers::egress::{DestClass, classify_destination};
use tendril_runtime::{
    AddressSource, AdvertiseInputs, AdvertiseMode, DEFAULT_PRE_AUTH_TIMEOUT,
    DEFAULT_ROUTE_REFRESH_INTERVAL, DirectListener, HalfOpenGuard, InboundQueue, InboundRouter,
    P2pListener, P2pOptions, P2pRelayMode, P2pV2RosterSync, PathListener, PathStream, RosterAccess,
    RouteAnnouncer, ServedListener, SessionDriver, StateStore, V2ResponderState, V2SessionDriver,
    WakeConfigSpec, WakeTransportSettings, drive_pair_responder_with_store,
    drive_v2_pake_pair_responder_with_store, recv_routed, usable_v2_mailbox_map,
};
use tokio::sync::Mutex as AsyncMutex;
use tokio::task::JoinSet;

use super::bridge::{Session, WeakSession};
use super::{Pairing, bridge, guard, qr};
use crate::app::AppState;
use crate::config::{self, PhoneRelay, Phones as Settings};
use crate::error::{Error, Result};
use crate::store::devices::{self, DeviceState};

/// The reason a phone's sessions are closed with when it is unpaired.
const UNPAIRED: &str = "this phone was unpaired";

/// The reason a session is closed with while the hub's row still says the
/// phone is pending.
const NOT_CONFIRMED: &str = "this phone is not confirmed yet";

/// The reason a session is closed with when the hub cannot read the phone's
/// row.
const ROW_UNREADABLE: &str = "the hub could not check this phone";

/// How long an accept loop waits on its queue before it looks again.
const QUEUE_WAIT: Duration = Duration::from_secs(3600);

/// How often the host closes pairing once no code is live, and stops when it
/// has nothing to serve.
const IDLE_CHECK: Duration = Duration::from_secs(5);

/// How long a host that refused or unpaired a phone keeps serving, so the
/// phone can still be told. It matches the phone's own wait for a
/// confirmation. It is held in memory: a restart drops it, and the phone then
/// waits it out.
const NOTICE_LINGER: Duration = Duration::from_secs(15 * 60);

/// The longest a close frame may take to leave before the session is shut.
const CLOSE_WAIT: Duration = Duration::from_secs(2);

/// How long a host waits after a phone asks to be unpaired before it closes
/// that phone's session, so the answer leaves first.
const ANSWER_GRACE: Duration = Duration::from_millis(300);

/// How long a stopping host waits for its sessions to finish.
const DRAIN_WAIT: Duration = Duration::from_secs(5);

/// The longest the hub waits to bind the listeners of the phones that paired
/// over Wire v2, so an unreachable relay cannot hold the operator's confirm.
const V2_SYNC_WAIT: Duration = Duration::from_secs(10);

/// How many idle checks pass between two tries to bring the `iroh://v2`
/// listeners in step, so one that failed to bind is bound later (about a
/// minute).
const V2_RETRY_TICKS: u32 = 12;

/// The largest wake configuration file the hub reads.
const WAKE_FILE_MAX: u64 = 64 * 1024;

/// The embedded Tendril host.
pub struct Host {
    db: turso::Database,
    store: Arc<StateStore>,
    store_lock: Arc<AsyncMutex<()>>,
    identity: Arc<EndpointIdentity>,
    access: RosterAccess,
    router: Arc<InboundRouter>,
    pair_mgr: Arc<StdMutex<PairingManager>>,
    announcer: Arc<RouteAnnouncer>,
    host_name: String,
    /// Live sessions per phone, closed when the phone is unpaired.
    live: StdMutex<HashMap<String, Vec<WeakSession>>>,
    /// State shared by every Wire v2 pairing and session the host answers.
    v2_state: V2ResponderState,
    /// One `iroh://v2` listener per phone that paired over Wire v2, kept in
    /// step with Tendril's roster.
    v2_sync: P2pV2RosterSync,
    /// The options those listeners bind with, none when the hub offers no
    /// relay route.
    v2_options: Option<P2pOptions>,
    /// Held while the listeners are brought in step, so two changes of the
    /// roster never apply out of order.
    v2_turn: AsyncMutex<()>,
    /// The accept loops, the announcer's timer and the idle check.
    tasks: StdMutex<Vec<tokio::task::JoinHandle<()>>>,
    /// One task per pairing attempt and per session, drained on shutdown.
    work: StdMutex<JoinSet<()>>,
    /// The wake configuration, checked and held for a later wake provider.
    wake: Option<WakeTransportSettings>,
    /// Until when the host stays up after refusing or unpairing a phone.
    linger_until: StdMutex<Option<Instant>>,
}

impl Host {
    pub(super) async fn start(state: &AppState, settings: &Settings) -> Result<Arc<Self>> {
        config::private_dir(&settings.state_dir)?;
        let wake = read_wake(settings.wake_file.as_deref())?;
        let store = Arc::new(StateStore::open_or_create(&settings.state_dir).map_err(tendril)?);
        let identity = Arc::new(store.load_or_generate_identity(None).map_err(tendril)?);
        let access = RosterAccess::from_store(Arc::clone(&store)).map_err(tendril)?;
        let router = Arc::new(InboundRouter::new());
        // Pairing streams are taken only while a code is live, so a stranger
        // who reaches the port cannot make the hub run the code check.
        router.set_pair_enabled(false);
        router.set_v2_pair_enabled(false);

        let direct = DirectListener::bind(settings.listen, None)
            .await
            .map_err(|err| {
                Error::Config(format!(
                    "could not listen for phones on {}: {err} \
                     (set HUB_PHONES_LISTEN or HUB_PHONES=off)",
                    settings.listen
                ))
            })?;
        let served = ServedListener::from_listener(direct.tcp_listener())?;
        let mut served_endpoints = vec![direct.local_endpoint()];
        let handle = tokio::runtime::Handle::current();
        router.spawn_listener(&handle, Box::new(direct));
        // The relay route is offered when it binds. A hub that cannot reach
        // it still serves phones on the LAN and a tailnet.
        let mut v2_relay = None;
        if settings.relay == PhoneRelay::N0 {
            match P2pListener::bind_with_options(
                relay_options(),
                Some(identity.derive_p2p_identity_seed()),
            )
            .await
            {
                Ok(p2p) => {
                    let hints = iroh_hints(&p2p.local_endpoint());
                    if hints.len() < 2 {
                        tracing::warn!(
                            "phones: the relay route has no home relay yet; the hub offers no iroh://v2 route"
                        );
                    }
                    served_endpoints.extend(hints);
                    router.spawn_listener(&handle, Box::new(p2p));
                    v2_relay = Some(P2pRelayMode::N0Public);
                }
                Err(err) => tracing::warn!(
                    error = %tendril_runtime::redact::redact_error(&err),
                    "phones: the relay route did not start; phones reach the hub directly only"
                ),
            }
        }
        let v2_options = state
            .phones
            .v2_options_override()
            .or_else(|| v2_relay.map(v2_listener_options));

        let announcer = Arc::new(RouteAnnouncer::new(
            (*identity).clone(),
            access.clone(),
            AdvertiseInputs {
                mode: AdvertiseMode::Auto,
                served_endpoints,
                listeners: vec![served],
                advertised_endpoints: Vec::new(),
            },
            AddressSource::platform_default(),
        ));
        if let Err(err) = announcer.publish(unix_ms()) {
            tracing::warn!(
                error = %tendril_runtime::redact::redact_error(&err),
                "phones: could not publish the routes"
            );
        }
        let timer = announcer.spawn(Some(DEFAULT_ROUTE_REFRESH_INTERVAL));

        let v2_sync = {
            let access = access.clone();
            // The in-memory roster, which every change the hub makes publishes
            // to: a read that never touches the disk cannot fail and stop a
            // listener for good.
            P2pV2RosterSync::new_with_roster_check(Arc::new(move |peer: &str| {
                let roster = access
                    .roster()
                    .lock()
                    .unwrap_or_else(std::sync::PoisonError::into_inner);
                usable_v2_mailbox_map(&roster).remove(peer)
            }))
        };
        let v2_state = V2ResponderState::new().with_refusal_state(router.refusal_state().clone());
        let host = Arc::new(Self {
            db: state.db.clone(),
            store,
            store_lock: Arc::new(AsyncMutex::new(())),
            identity,
            access,
            router: Arc::clone(&router),
            pair_mgr: Arc::new(StdMutex::new(PairingManager::new(PairingConfig::default()))),
            announcer,
            host_name: state.host.clone(),
            live: StdMutex::new(HashMap::new()),
            v2_state,
            v2_sync,
            v2_options,
            v2_turn: AsyncMutex::new(()),
            tasks: StdMutex::new(vec![timer]),
            work: StdMutex::new(JoinSet::new()),
            wake,
            linger_until: StdMutex::new(None),
        });

        // A failure from here on stops what already runs: the listeners and
        // the announcer's timer.
        if let Err(err) = host.reconcile_revoked().await {
            host.shutdown().await;
            return Err(err);
        }

        let app = guard::phone_router(state.clone());
        let (pair_queue, session_queue) = router.split_queues();
        let (v2_pair_queue, v2_session_queue) = router.split_v2_queues();
        let pairs = drain(
            &host,
            state,
            pair_queue,
            |host, state, stream, guard| async move { host.pair(&state, stream, guard).await },
        );
        let v2_pairs = drain(
            &host,
            state,
            v2_pair_queue,
            |host, state, stream, guard| async move { host.pair_v2(&state, stream, guard).await },
        );
        let sessions = {
            let app = app.clone();
            drain(
                &host,
                state,
                session_queue,
                move |host, state, stream, guard| {
                    let app = app.clone();
                    async move { host.session(&state, app, stream, guard).await }
                },
            )
        };
        let v2_sessions = drain(
            &host,
            state,
            v2_session_queue,
            move |host, state, stream, guard| {
                let app = app.clone();
                async move { host.session_v2(&state, app, stream, guard).await }
            },
        );
        let listeners = {
            let host = Arc::downgrade(&host);
            tokio::spawn(async move {
                if let Some(host) = host.upgrade() {
                    host.sync_v2().await;
                }
            })
        };
        let idle = {
            let host = Arc::downgrade(&host);
            let state = state.clone();
            tokio::spawn(async move {
                let mut every = tokio::time::interval(IDLE_CHECK);
                every.tick().await;
                let mut ticks = 0u32;
                loop {
                    every.tick().await;
                    let Some(host) = host.upgrade() else { break };
                    host.close_pairing_when_no_code_is_live();
                    // A listener that failed to bind is tried again, so a
                    // relay that was down at start does not strand a phone.
                    ticks = ticks.wrapping_add(1);
                    if ticks.is_multiple_of(V2_RETRY_TICKS) {
                        host.sync_v2().await;
                    }
                    if host.is_idle() {
                        // The slot stops the host, which aborts this task:
                        // the stop runs on a task of its own.
                        let state = state.clone();
                        tokio::spawn(async move {
                            state.phones.retire_if_idle(&state, &host).await;
                        });
                    }
                }
            })
        };
        host.tasks_mut()
            .extend([pairs, v2_pairs, sessions, v2_sessions, listeners, idle]);
        tracing::info!(
            listen = %settings.listen,
            relay = ?settings.relay,
            wake = host.wake.is_some(),
            "phones: Tendril host started"
        );
        Ok(host)
    }

    /// Run one pairing attempt or session as a task the host can drain.
    fn track(&self, work: impl std::future::Future<Output = ()> + Send + 'static) {
        let mut set = self
            .work
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        while set.try_join_next().is_some() {}
        set.spawn(work);
    }

    /// How many codes can still be claimed.
    fn live_codes(&self) -> usize {
        self.pair_mgr
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .live_code_count(unix_ms() / 1000)
    }

    /// Stop taking pairing streams once no code can be claimed.
    fn close_pairing_when_no_code_is_live(&self) {
        if self.router.is_pair_enabled() && self.live_codes() == 0 {
            self.router.set_pair_enabled(false);
        }
    }

    /// No code live, no pairing attempt or session running, and no refusal
    /// still waiting to be heard. Whether a phone is paired is the slot's to
    /// ask, against the store.
    pub(super) fn is_idle(&self) -> bool {
        // A pairing attempt or session still running counts as work: a claim
        // burns its code before the phone's row is written, and stopping in
        // that gap would lose the phone the operator is about to confirm.
        let working = {
            let mut work = self
                .work
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            while work.try_join_next().is_some() {}
            !work.is_empty()
        };
        !working
            && !self.lingering()
            && self.live_codes() == 0
            && self
                .live
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner)
                .values()
                .flatten()
                .all(WeakSession::is_gone)
    }

    /// Stay up for [`NOTICE_LINGER`], to deliver a notice just recorded.
    fn linger(&self) {
        *self
            .linger_until
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner) =
            Some(Instant::now() + NOTICE_LINGER);
    }

    fn lingering(&self) -> bool {
        self.linger_until
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .is_some_and(|until| until > Instant::now())
    }

    /// Withdraw every live code: none of them can be claimed any more.
    pub(super) fn withdraw_codes(&self) {
        *self
            .pair_mgr
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner) =
            PairingManager::new(PairingConfig::default());
        self.router.set_pair_enabled(false);
    }

    /// Revoke in Tendril's roster, with a notice, every phone the hub
    /// unpaired while the host was not running.
    async fn reconcile_revoked(&self) -> Result<()> {
        let now = unix_ms() / 1000;
        for device in devices::list(&self.db).await? {
            if device.state != DeviceState::Revoked {
                continue;
            }
            let id = device.id;
            self.update_roster(move |roster| match roster.get(&id) {
                Some(entry) if entry.state != PeerState::Revoked => {
                    roster.revoke_peer_at(&id, true, now)
                }
                _ => Ok(()),
            })
            .await?;
        }
        Ok(())
    }

    fn tasks_mut(&self) -> std::sync::MutexGuard<'_, Vec<tokio::task::JoinHandle<()>>> {
        self.tasks
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    /// Stop serving: no new pairing or session, every live session closed,
    /// and the running ones given a short while to finish before they are
    /// cut, so nothing writes to the store after the hub checkpoints it.
    pub(super) async fn shutdown(&self) {
        self.router.close();
        self.v2_sync.stop_all();
        for task in self.tasks_mut().drain(..) {
            task.abort();
        }
        let live: Vec<_> = self
            .live
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .drain()
            .flat_map(|(_, sessions)| sessions)
            .collect();
        for session in live.iter().filter_map(WeakSession::upgrade) {
            close(&session, SessionCloseCode::NORMAL, "the hub is stopping").await;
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
            tracing::warn!("phones: sessions did not finish in time; they are cut");
            work.abort_all();
            while work.join_next().await.is_some() {}
        }
    }

    /// The wake configuration, when one was given. Nothing sends a wake yet.
    pub fn wake(&self) -> Option<&WakeTransportSettings> {
        self.wake.as_ref()
    }

    /// Issue a pairing code and its signed URI. Earlier codes are withdrawn.
    pub(super) async fn issue(&self) -> Result<Pairing> {
        self.withdraw_codes();
        let announcer = Arc::clone(&self.announcer);
        let pair_mgr = Arc::clone(&self.pair_mgr);
        let host_name = self.host_name.clone();
        let issued = tokio::task::spawn_blocking(move || {
            // Always the long code. Tendril would mint a short LAN code when
            // every route is local, but behind port forwarding or a proxy a
            // stranger's claim arrives from loopback or the gateway too, so
            // code strength must not rest on where a peer seems to be.
            let options = IssueOptions {
                requested_kind: Some(PairingCodeKind::Remote3Group),
                ..IssueOptions::default()
            };
            announcer.issue_pairing_uri(&pair_mgr, &host_name, options, unix_ms())
        })
        .await
        .map_err(|err| Error::Engine(err.to_string()))?
        .map_err(tendril)?;
        let address = issued
            .parsed
            .endpoints
            .iter()
            .find_map(|hint| typable(hint));
        let ttl_secs = PairingConfig::default().ttl_secs;
        self.router.set_pair_enabled(true);
        let ttl = time::Duration::seconds(i64::try_from(ttl_secs).unwrap_or(i64::MAX));
        let expires_at = (time::OffsetDateTime::now_utc() + ttl)
            .format(&time::format_description::well_known::Rfc3339)
            .unwrap_or_default();
        Ok(Pairing {
            qr: qr::Matrix::encode(&issued.uri)?,
            code: issued.parsed.code.clone(),
            uri: issued.uri,
            address,
            expires_at,
        })
    }

    /// Confirm a pending phone whose check string the operator compared.
    pub(super) async fn confirm(&self, device_id: &str, check_string: &str) -> Result<()> {
        let device = self.device(device_id).await?;
        if device.state != DeviceState::Pending {
            return Err(Error::Conflict(
                "only a pending phone can be confirmed".to_string(),
            ));
        }
        let id = device_id.to_string();
        let sas = check_string.to_string();
        self.update_roster(move |roster| roster.confirm_peer(&id, Some(&sas)).map(|_| ()))
            .await
            .map_err(|err| match err {
                Error::Conflict(_) | Error::InvalidArgument(_) => Error::Conflict(
                    "the check string does not match this phone's pairing; pair it again"
                        .to_string(),
                ),
                other => other,
            })?;
        devices::activate(&self.db, device_id).await?;
        self.sync_v2().await;
        Ok(())
    }

    /// Refuse a pending phone: the hub forgets it, and Tendril revokes its key
    /// with a notice, so the phone is told on its next connect. The host stays
    /// up for [`NOTICE_LINGER`] to tell it.
    pub(super) async fn refuse(&self, device_id: &str) -> Result<()> {
        let device = self.device(device_id).await?;
        if device.state != DeviceState::Pending {
            return Err(Error::Conflict(
                "only a pending phone can be refused".to_string(),
            ));
        }
        let id = device_id.to_string();
        let now = unix_ms() / 1000;
        self.update_roster(move |roster| roster.revoke_peer_at(&id, true, now))
            .await?;
        self.linger();
        devices::forget_pending(&self.db, device_id).await?;
        self.sync_v2().await;
        Ok(())
    }

    /// Unpair a phone. The hub refuses its requests first, Tendril revokes
    /// its key with a notice, and every live session closes with Tendril's
    /// revoked code. A phone that was offline hears the notice on its next
    /// connect, and the host stays up for [`NOTICE_LINGER`] to tell it.
    pub(super) async fn revoke(&self, device_id: &str) -> Result<()> {
        devices::revoke(&self.db, device_id).await?;
        self.finish_revoke(device_id).await;
        Ok(())
    }

    /// Unpair the phone that is asking, over its own session. The row goes at
    /// once, so the answer is true; Tendril's roster and the session follow
    /// after [`ANSWER_GRACE`], so the phone hears the answer before the close.
    pub(super) async fn revoke_caller(self: &Arc<Self>, device_id: &str) -> Result<()> {
        devices::revoke(&self.db, device_id).await?;
        self.linger();
        let host = Arc::clone(self);
        let id = device_id.to_string();
        self.track(async move {
            tokio::time::sleep(ANSWER_GRACE).await;
            host.finish_revoke(&id).await;
        });
        Ok(())
    }

    async fn finish_revoke(&self, device_id: &str) {
        let id = device_id.to_string();
        let now = unix_ms() / 1000;
        match self
            .update_roster(move |roster| roster.revoke_peer_at(&id, true, now))
            .await
        {
            Ok(()) => self.linger(),
            Err(err) => tracing::warn!(
                device = %device_id,
                error = %err,
                "phone unpaired in the hub but not in Tendril's roster",
            ),
        }
        self.close_sessions(device_id).await;
        self.sync_v2().await;
    }

    async fn device(&self, device_id: &str) -> Result<devices::Device> {
        devices::get(&self.db, device_id)
            .await?
            .ok_or_else(|| Error::NotFound(format!("no phone {device_id} is paired with this hub")))
    }

    async fn close_sessions(&self, device_id: &str) {
        let sessions = self
            .live
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .remove(device_id)
            .unwrap_or_default();
        for session in sessions.iter().filter_map(WeakSession::upgrade) {
            close(&session, SessionCloseCode::REVOKED, UNPAIRED).await;
        }
    }

    /// How many `iroh://v2` listeners run, one for each phone that paired over
    /// Wire v2 and is active.
    pub fn v2_listener_count(&self) -> usize {
        self.v2_sync.active_listener_count()
    }

    /// Bring the `iroh://v2` listeners in step with Tendril's roster: one for
    /// every active phone that holds Wire v2 secrets, none for a phone that
    /// was refused, unpaired or never confirmed. A change of the roster calls
    /// it, and the sync's own roster check stops a listener whose phone is no
    /// longer usable between calls.
    async fn sync_v2(&self) {
        if self.v2_options.is_none() {
            return;
        }
        if tokio::time::timeout(V2_SYNC_WAIT, self.sync_v2_now())
            .await
            .is_err()
        {
            tracing::warn!(
                "phones: the iroh://v2 listeners took too long to start; phones away from home use the other routes",
            );
        }
    }

    async fn sync_v2_now(&self) {
        let Some(options) = self.v2_options.clone() else {
            return;
        };
        let _turn = self.v2_turn.lock().await;
        let roster = {
            let _held = self.store_lock.lock().await;
            let access = self.access.clone();
            tokio::task::spawn_blocking(move || access.load()).await
        };
        let desired = match roster {
            Ok(Ok(roster)) => usable_v2_mailbox_map(&roster),
            Ok(Err(err)) => {
                tracing::warn!(
                    error = %tendril_runtime::redact::redact_error(&err),
                    "phones: could not read the roster for the iroh://v2 listeners",
                );
                return;
            }
            Err(err) => {
                tracing::warn!(error = %err, "phones: the roster read for the iroh://v2 listeners failed");
                return;
            }
        };
        let handle = tokio::runtime::Handle::current();
        match self
            .v2_sync
            .sync_with_desired(&desired, Some(options), &self.router, &handle)
            .await
        {
            Ok(_) | Err(tendril_runtime::RuntimeError::Closed) => {}
            Err(err) => tracing::warn!(
                error = %tendril_runtime::redact::redact_error(&err),
                "phones: the iroh://v2 listeners did not start; phones away from home use the other routes",
            ),
        }
    }

    /// Change Tendril's roster under its store lock, as its own hosts do.
    async fn update_roster<F>(&self, change: F) -> Result<()>
    where
        F: FnOnce(
                &mut tendril_core::roster::Roster,
            ) -> std::result::Result<(), tendril_core::error::CoreError>
            + Send
            + 'static,
    {
        let _held = self.store_lock.lock().await;
        let access = self.access.clone();
        tokio::task::spawn_blocking(move || {
            access.update(|roster| change(roster).map_err(tendril_runtime::RuntimeError::from))
        })
        .await
        .map_err(|err| Error::Engine(err.to_string()))?
        .map_err(|err| match err {
            tendril_runtime::RuntimeError::Core(core) => core_error(&core),
            other => tendril(other),
        })
    }

    /// Answer one pairing attempt. A phone that pairs is recorded pending.
    async fn pair(&self, state: &AppState, mut stream: Box<dyn PathStream>, guard: HalfOpenGuard) {
        let path_kind = path_kind(stream.as_ref());
        let driven = drive_pair_responder_with_store(
            stream.as_mut(),
            &self.identity,
            &self.pair_mgr,
            &self.store,
            &self.store_lock,
            path_kind,
            unix_ms() / 1000,
            EnrollmentPolicy::default(),
            Some(self.router.rate_limiter()),
            Some(guard),
            DEFAULT_PRE_AUTH_TIMEOUT,
        )
        .await;
        self.close_pairing_when_no_code_is_live();
        let outcome = match driven {
            Ok(result) => result.outcome,
            Err(err) => {
                tracing::debug!(
                    error = %tendril_runtime::redact::redact_error(&err),
                    "phones: a pairing attempt failed",
                );
                return;
            }
        };
        match outcome {
            PairOutcome::ResponderPending {
                device_id,
                pairing_sas,
                name,
                kind,
                ..
            } => {
                self.record_paired(state, &device_id, &name, &kind, &pairing_sas, 1)
                    .await;
            }
            PairOutcome::Rejected { error } => {
                tracing::debug!(
                    error = %tendril_runtime::redact::redact_text(&error),
                    "phones: a pairing claim was refused",
                );
            }
            _ => {}
        }
    }

    /// Answer one Wire v2 pairing attempt with the same code and manager as
    /// Wire v1. A phone that pairs is recorded pending, on wire 2.
    async fn pair_v2(
        &self,
        state: &AppState,
        mut stream: Box<dyn PathStream>,
        guard: HalfOpenGuard,
    ) {
        let path_kind = path_kind(stream.as_ref());
        let driven = drive_v2_pake_pair_responder_with_store(
            stream.as_mut(),
            &self.identity,
            &self.pair_mgr,
            &self.store,
            &self.store_lock,
            path_kind,
            unix_ms() / 1000,
            &self.v2_state,
            Some(self.router.v2_pair_rate_limiter()),
            Some(guard),
            DEFAULT_PRE_AUTH_TIMEOUT,
        )
        .await;
        self.close_pairing_when_no_code_is_live();
        let outcome = match driven {
            Ok(result) => result.outcome,
            Err(err) => {
                tracing::debug!(
                    error = %tendril_runtime::redact::redact_error(&err),
                    "phones: a Wire v2 pairing attempt failed",
                );
                return;
            }
        };
        match outcome {
            V2PairOutcome::ResponderPending {
                device_id,
                pairing_sas,
                name,
                kind,
                ..
            } => {
                self.record_paired(state, &device_id, &name, &kind, &pairing_sas, 2)
                    .await;
                self.sync_v2().await;
            }
            V2PairOutcome::Rejected { error } => {
                tracing::debug!(
                    error = %tendril_runtime::redact::redact_text(&error),
                    "phones: a Wire v2 pairing claim was refused",
                );
            }
            V2PairOutcome::InitiatorPending { .. } => {}
        }
    }

    /// Record a phone that paired on `wire`, pending the operator's confirm.
    async fn record_paired(
        &self,
        state: &AppState,
        device_id: &str,
        name: &str,
        kind: &str,
        check_string: &str,
        wire: u8,
    ) {
        let name = display_name(name);
        let kind = display_name(kind);
        // A phone that pairs again under a key Tendril already holds as
        // active stays active there, so the hub's row keeps it too.
        let still_active = self.store.load_roster().is_ok_and(|roster| {
            roster
                .get(device_id)
                .is_some_and(|entry| entry.state == PeerState::Active)
        });
        if still_active {
            tracing::info!(
                device = %device_id,
                "phones: an active phone paired again; it stays active",
            );
            if let Err(err) = devices::set_wire(&state.db, device_id, wire).await {
                tracing::warn!(
                    device = %device_id,
                    error = %err,
                    "phones: could not record the wire of a phone that paired again",
                );
            }
            return;
        }
        match devices::record_pending(&state.db, device_id, &name, &kind, check_string, wire).await
        {
            Ok(()) => {
                tracing::info!(
                    device = %device_id,
                    wire,
                    "phones: a phone paired and waits for confirmation",
                );
                state.notify();
            }
            Err(err) => {
                tracing::warn!(
                    device = %device_id,
                    error = %err,
                    "phones: could not record a paired phone",
                );
            }
        }
    }

    /// Run one Wire v1 phone session: admitted by Tendril, then checked against
    /// the hub's own row, then served as HTTP/2 until either side ends it.
    async fn session(
        &self,
        state: &AppState,
        app: axum::Router,
        stream: Box<dyn PathStream>,
        guard: HalfOpenGuard,
    ) {
        let roster = {
            let _held = self.store_lock.lock().await;
            match self.store.load_roster() {
                Ok(roster) => roster,
                Err(err) => {
                    tracing::warn!(
                        error = %tendril_runtime::redact::redact_error(&err),
                        "phones: could not read the roster",
                    );
                    return;
                }
            }
        };
        let mut roster = roster;
        let driver = match SessionDriver::accept_with_options(
            stream,
            &self.identity,
            &mut roster,
            unix_ms() / 1000,
            Some(self.router.rate_limiter()),
            Some(guard),
            DEFAULT_PRE_AUTH_TIMEOUT,
        )
        .await
        {
            Ok(driver) => driver,
            Err(err) => {
                tracing::debug!(
                    error = %tendril_runtime::redact::redact_error(&err),
                    "phones: a session was refused",
                );
                return;
            }
        };
        let Some(device_id) = driver.peer_device_id().map(str::to_string) else {
            return;
        };
        let session = Session::V1(Arc::new(driver.into_concurrent()));
        self.serve(state, app, session, device_id, roster).await;
    }

    /// Run one Wire v2 phone session. Tendril keeps the roster on disk for
    /// Wire v2, so the hub reads it once the session is admitted.
    async fn session_v2(
        &self,
        state: &AppState,
        app: axum::Router,
        stream: Box<dyn PathStream>,
        guard: HalfOpenGuard,
    ) {
        let driver = match V2SessionDriver::accept_with_store(
            stream,
            &self.identity,
            &self.store,
            &self.store_lock,
            unix_ms() / 1000,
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
                    "phones: a Wire v2 session was refused",
                );
                return;
            }
        };
        let device_id = driver.peer_device_id().to_string();
        let roster = {
            let _held = self.store_lock.lock().await;
            match self.store.load_roster() {
                Ok(roster) => roster,
                Err(err) => {
                    tracing::warn!(
                        error = %tendril_runtime::redact::redact_error(&err),
                        "phones: could not read the roster",
                    );
                    return;
                }
            }
        };
        let session = Session::V2(Arc::new(driver.into_concurrent()));
        self.serve(state, app, session, device_id, roster).await;
    }

    /// Serve an admitted session of `device_id`: check the hub's own row,
    /// hand over the route set, then bridge HTTP/2 until either side ends it.
    async fn serve(
        &self,
        state: &AppState,
        app: axum::Router,
        session: Session,
        device_id: String,
        roster: tendril_core::roster::Roster,
    ) {
        // Registered before the hub's own check, so an unpairing that lands
        // between the two still finds this session to close.
        self.live
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .entry(device_id.clone())
            .or_default()
            .push(session.downgrade());
        let row = match devices::get(&self.db, &device_id).await {
            Ok(row) => row.map(|device| device.state),
            Err(err) => {
                // Not knowing is not the phone being unpaired: a revoked
                // close would make the app forget its pairing for good.
                tracing::warn!(device = %device_id, error = %err, "phones: could not read a phone's row");
                close(&session, SessionCloseCode::NORMAL, ROW_UNREADABLE).await;
                self.forget_session(&device_id, &session);
                return;
            }
        };
        let admitted = roster
            .get(&device_id)
            .is_some_and(|entry| entry.state == PeerState::Active);
        if row == Some(DeviceState::Pending) && admitted {
            // The operator's confirm reached Tendril and the hub's row has
            // not caught up. The phone is not unpaired; it asks again.
            close(&session, SessionCloseCode::NORMAL, NOT_CONFIRMED).await;
            self.forget_session(&device_id, &session);
            return;
        }
        if row != Some(DeviceState::Active) || !admitted {
            close(&session, SessionCloseCode::REVOKED, UNPAIRED).await;
            self.forget_session(&device_id, &session);
            return;
        }

        if let Err(err) = self
            .announcer
            .on_session_established(&session.route_sink(), session.peer_route_seq(), unix_ms())
            .await
        {
            tracing::debug!(
                error = %tendril_runtime::redact::redact_error(&err),
                "phones: the route set did not reach a phone",
            );
            close(
                &session,
                SessionCloseCode::NORMAL,
                "route set delivery failed",
            )
            .await;
            self.forget_session(&device_id, &session);
            return;
        }
        // The first session after the operator's confirm is the phone picking
        // it up; the web app waits on a tick for that, and only for that one.
        match devices::touch(&self.db, &device_id).await {
            Ok(true) => state.notify(),
            Ok(false) => {}
            Err(err) => {
                tracing::debug!(
                    device = %device_id,
                    error = %err,
                    "phones: could not record a phone as seen",
                );
            }
        }
        tracing::info!(
            device = %device_id,
            provider = ?session.provider_id(),
            wire = match session {
                Session::V1(_) => 1,
                Session::V2(_) => 2,
            },
            "phones: a phone connected",
        );
        bridge::serve(
            session.clone(),
            Arc::new(StdMutex::new(roster)),
            app.layer(axum::Extension(guard::PhoneCaller {
                device_id: device_id.clone(),
            })),
        )
        .await;
        self.forget_session(&device_id, &session);
    }

    fn forget_session(&self, device_id: &str, session: &Session) {
        let mut live = self
            .live
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        if let Some(sessions) = live.get_mut(device_id) {
            sessions.retain(|weak| weak.upgrade().is_some_and(|other| !other.is(session)));
            if sessions.is_empty() {
                live.remove(device_id);
            }
        }
    }
}

/// Take streams off `queue` for as long as the host lives, and run each on a
/// task the host can drain.
fn drain<F, Fut>(
    host: &Arc<Host>,
    state: &AppState,
    queue: InboundQueue,
    run: F,
) -> tokio::task::JoinHandle<()>
where
    F: Fn(Arc<Host>, AppState, Box<dyn PathStream>, HalfOpenGuard) -> Fut + Send + 'static,
    Fut: std::future::Future<Output = ()> + Send + 'static,
{
    let host = Arc::downgrade(host);
    let state = state.clone();
    tokio::spawn(async move {
        loop {
            let (stream, guard) = match recv_routed(&queue, QUEUE_WAIT).await {
                Ok(Some(next)) => next,
                Ok(None) => break,
                Err(()) => continue,
            };
            let Some(host) = host.upgrade() else { break };
            let work = run(Arc::clone(&host), state.clone(), stream, guard);
            host.track(work);
        }
    })
}

/// The hints the relay route adds to the signed pairing URI and the route set:
/// the hub's stable `iroh://` endpoint, which phones that predate Wire v2 pair
/// and reconnect through, and `iroh://v2` on the same home relay, which tells
/// a phone that speaks Wire v2 the hub serves it and where its per-phone
/// endpoints sit.
fn iroh_hints(relay_endpoint: &str) -> Vec<String> {
    let mut hints = vec![relay_endpoint.to_string()];
    let relays: Vec<&str> = relay_endpoint
        .split_once('?')
        .map(|(_, query)| query)
        .unwrap_or_default()
        .split('&')
        .filter_map(|pair| pair.strip_prefix("relay="))
        .filter(|relay| !relay.is_empty())
        .collect();
    if !relays.is_empty() {
        let query: Vec<String> = relays
            .iter()
            .map(|relay| format!("relay={relay}"))
            .collect();
        hints.push(format!("iroh://v2?{}", query.join("&")));
    }
    hints
}

/// The options a phone's `iroh://v2` listener binds with: Tendril's per-phone
/// settings, with no Pkarr and no direct addresses in the hint, and port
/// mapping as the relay listener has it.
fn v2_listener_options(relay: P2pRelayMode) -> P2pOptions {
    P2pOptions::for_v2_listener(relay).with_port_mapping(relay_options().port_mapping)
}

/// The options of the hub's relay listener: the public relays, and nothing
/// published or looked up through Pkarr. Phones dial the signed and URI routes
/// through hint dialers that never resolve a record, so the record would only
/// tell the public where the hub's node id lives and from which address.
fn relay_options() -> P2pOptions {
    P2pOptions::default()
        .with_publish_pkarr(false)
        .with_resolve_pkarr(false)
}

/// Whether a pairing stream came over the LAN, which decides whether a short
/// LAN code may be claimed on it. A direct connection from outside the
/// private ranges is remote, as Tendril's own host decides.
fn path_kind(stream: &dyn PathStream) -> PairingPathKind {
    use tendril_core::policy::ProviderId;
    match stream.provider_id() {
        ProviderId::Local => PairingPathKind::Lan,
        ProviderId::Direct => {
            let lan = stream.peer_ip().is_some_and(|ip: IpAddr| {
                matches!(
                    classify_destination(ip),
                    DestClass::Loopback | DestClass::Lan
                )
            });
            if lan {
                PairingPathKind::Lan
            } else {
                PairingPathKind::Remote
            }
        }
        _ => PairingPathKind::Remote,
    }
}

/// Read and check the wake configuration: a private file of Tendril's
/// `WakeConfigSpec` keys. A bad one stops the host, so it is not found broken
/// the day a wake is first sent.
fn read_wake(path: Option<&std::path::Path>) -> Result<Option<WakeTransportSettings>> {
    let Some(path) = path else {
        return Ok(None);
    };
    let meta = std::fs::symlink_metadata(path).map_err(|err| {
        Error::Config(format!(
            "HUB_PHONES_WAKE_FILE {} cannot be read: {err}",
            path.display()
        ))
    })?;
    if !meta.is_file() || meta.len() > WAKE_FILE_MAX {
        return Err(Error::Config(format!(
            "HUB_PHONES_WAKE_FILE {} must be a regular file of at most {WAKE_FILE_MAX} bytes",
            path.display()
        )));
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        if meta.permissions().mode() & 0o077 != 0 {
            return Err(Error::Config(format!(
                "HUB_PHONES_WAKE_FILE {} holds secrets and must be readable by its \
                 owner only (chmod 600)",
                path.display()
            )));
        }
    }
    let raw = zeroize::Zeroizing::new(std::fs::read(path)?);
    let spec: WakeConfigSpec = serde_json::from_slice(&raw).map_err(|err| {
        Error::Config(format!(
            "HUB_PHONES_WAKE_FILE {} is not a wake configuration: line {} column {}",
            path.display(),
            err.line(),
            err.column()
        ))
    })?;
    WakeTransportSettings::from_spec(spec).map_err(|err| {
        Error::Config(format!(
            "HUB_PHONES_WAKE_FILE {}: {}",
            path.display(),
            tendril_runtime::redact::redact_error(&err)
        ))
    })
}

/// A Tendril runtime failure, redacted, as a hub error.
fn tendril(err: tendril_runtime::RuntimeError) -> Error {
    match err {
        tendril_runtime::RuntimeError::Core(core) => core_error(&core),
        other => Error::Engine(format!(
            "tendril: {}",
            tendril_runtime::redact::redact_error(&other)
        )),
    }
}

fn core_error(err: &tendril_core::error::CoreError) -> Error {
    use tendril_core::error::CoreError;
    match err {
        CoreError::PeerNotFound(_) => {
            Error::NotFound("Tendril does not know this phone".to_string())
        }
        CoreError::PeerRevoked(_) => Error::Conflict("this phone is unpaired".to_string()),
        other => Error::Conflict(format!(
            "tendril: {}",
            tendril_core::redact::redact_text(&other.to_string())
        )),
    }
}

/// Send a close frame, for at most [`CLOSE_WAIT`], then shut the session: a
/// phone that stopped reading cannot hold the hub.
async fn close(session: &Session, code: u16, reason: &str) {
    let _ = tokio::time::timeout(CLOSE_WAIT, session.send_close(code, reason)).await;
    session.shutdown();
}

/// The address a hint names, when a person on another device could dial it:
/// a LAN or tailnet address, never a loopback, unspecified or link-local one.
fn typable(hint: &str) -> Option<String> {
    let addr: SocketAddr = hint
        .strip_prefix("direct:")
        .or_else(|| hint.strip_prefix("overlay://"))?
        .parse()
        .ok()?;
    let ip = addr.ip();
    let link_local = match ip {
        IpAddr::V4(v4) => v4.is_link_local(),
        IpAddr::V6(v6) => v6.segments()[0] & 0xffc0 == 0xfe80,
    };
    (!ip.is_loopback() && !ip.is_unspecified() && !link_local).then(|| addr.to_string())
}

/// A name a phone sent, cut to something a list can show: one line, at most
/// 64 characters, with no control or invisible formatting characters. Bidi
/// overrides and zero-width marks are dropped, so a name cannot reorder or hide
/// the text around it. The phone chose it; it grants nothing.
fn display_name(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .filter(|c| !c.is_control() && !is_format(*c))
        .take(64)
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.is_empty() {
        "phone".to_string()
    } else {
        trimmed.to_string()
    }
}

/// Unicode format characters (general category Cf) a name can carry: soft
/// hyphen, Arabic number signs and letter mark, the Syriac and Mongolian
/// marks, zero-width and directional marks, bidi embeddings, overrides and
/// isolates, invisible operators, the byte order mark, interlinear annotation
/// and tag characters.
fn is_format(c: char) -> bool {
    matches!(
        c,
        '\u{00AD}'
            | '\u{0600}'..='\u{0605}'
            | '\u{061C}'
            | '\u{06DD}'
            | '\u{070F}'
            | '\u{180E}'
            | '\u{200B}'..='\u{200F}'
            | '\u{202A}'..='\u{202E}'
            | '\u{2060}'..='\u{2064}'
            | '\u{2066}'..='\u{206F}'
            | '\u{FEFF}'
            | '\u{FFF9}'..='\u{FFFB}'
            | '\u{E0001}'
            | '\u{E0020}'..='\u{E007F}'
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_relay_listener_publishes_nothing_to_pkarr() {
        let options = relay_options();
        assert!(!options.publish_pkarr, "the hub's address is not published");
        assert!(!options.resolve_pkarr, "the hub looks nothing up");
    }

    #[test]
    fn the_v2_hint_follows_the_home_relay_of_the_stable_one() {
        let stable = "iroh://abc?relay=https://relay.example/";
        assert_eq!(
            iroh_hints(stable),
            vec![
                stable.to_string(),
                "iroh://v2?relay=https://relay.example/".to_string()
            ]
        );
        assert_eq!(
            iroh_hints("iroh://abc"),
            vec!["iroh://abc".to_string()],
            "no relay, no v2 hint"
        );
    }

    #[test]
    fn the_v2_listeners_publish_nothing_and_map_ports_as_the_relay_listener_does() {
        let options = v2_listener_options(P2pRelayMode::N0Public);
        assert!(!options.publish_pkarr && !options.resolve_pkarr);
        assert!(!options.advertise_direct_addrs);
        assert_eq!(options.port_mapping, relay_options().port_mapping);
    }

    #[test]
    fn the_signed_uri_carries_each_iroh_hint_once_and_keeps_the_direct_one() {
        let identity = EndpointIdentity::generate().expect("identity");
        let access = RosterAccess::memory(tendril_core::roster::Roster::new());
        let mut served = vec!["direct:192.168.1.5:47319".to_string()];
        served.extend(iroh_hints("iroh://abc?relay=https://relay.example/"));
        let announcer = RouteAnnouncer::new(
            identity,
            access,
            AdvertiseInputs {
                mode: AdvertiseMode::Auto,
                served_endpoints: served,
                listeners: Vec::new(),
                advertised_endpoints: Vec::new(),
            },
            AddressSource::platform_default(),
        );
        announcer.publish(unix_ms()).expect("publish");
        let manager = StdMutex::new(PairingManager::new(PairingConfig::default()));
        let issued = announcer
            .issue_pairing_uri(&manager, "hub", IssueOptions::default(), unix_ms())
            .expect("a pairing URI");
        let hints = issued.parsed.endpoints;
        let count = |prefix: &str| hints.iter().filter(|h| h.starts_with(prefix)).count();
        assert_eq!(count("iroh://v2"), 1, "{hints:?}");
        assert_eq!(count("iroh://abc"), 1, "{hints:?}");
        assert_eq!(count("direct:"), 1, "{hints:?}");
        assert!(hints.len() <= 6, "{hints:?}");
    }

    #[test]
    fn a_phone_name_loses_controls_and_bidi_marks() {
        assert_eq!(display_name("Pixel\u{202E}9 gnirts"), "Pixel9 gnirts");
        assert_eq!(display_name("a\u{200B}b\u{2066}c\u{2069}\u{FEFF}"), "abc");
        assert_eq!(display_name("line\nbreak\t"), "linebreak");
        assert_eq!(display_name("\u{202E}\u{200F}"), "phone");
        assert_eq!(display_name(&"x".repeat(100)).len(), 64);
    }
}
