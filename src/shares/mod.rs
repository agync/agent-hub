//! Public artifact sharing through a dedicated embedded Tendril `ShareHost`.
//!
//! Isolated from [`crate::phones`]: separate `<data_dir>/tendril-shares/`
//! state directory, independent `EndpointIdentity`, no direct TCP listener,
//! no pairing handlers, and no phone router attachment. Shares speak the
//! read-only `artifact-share/v1` protocol ([`protocol`]).
//!
//! The host starts on demand when the first public share is minted, or at
//! startup when unexpired active shares already exist in `hub.db`, and stops
//! again once zero active shares and zero live sessions remain.

#[cfg(all(feature = "shares", unix))]
mod host;
pub mod protocol;

use std::collections::HashMap;
use std::path::Path;
#[cfg(all(feature = "shares", unix))]
use std::sync::Arc;

use serde::Serialize;

use crate::config::Shares as Settings;
use crate::error::{Error, Result};
use crate::phones::qr;

#[cfg(all(feature = "shares", unix))]
pub use host::Host;

/// Maximum number of active public shares allowed by Tendril's `ShareTable`.
pub const MAX_ACTIVE_SHARES: usize = 64;

/// Error message returned when public shares are requested on a build without
/// the `shares` feature (or on a non-Unix target).
pub const UNAVAILABLE_UNBUILT: &str =
    "public shares are unavailable: this binary was built without shares";

/// A newly minted public share, returned once with its full viewer URL.
#[derive(Debug, Clone, Serialize)]
pub struct IssuedPublicShare {
    pub share_id: String,
    pub url: String,
    pub tendril_uri: String,
    pub qr: qr::Matrix,
    pub pinned_version: Option<i64>,
    pub resolved_version: i64,
    pub require_protected: bool,
    pub audience: String,
    pub max_devices: Option<u8>,
    pub label: String,
    pub created_at: String,
    pub expires_at: Option<String>,
    pub warnings: Vec<String>,
}

/// Parameters for minting a new public artifact share.
#[derive(Debug, Clone)]
pub struct IssueParams {
    pub artifact_id: String,
    pub pinned_version: Option<i64>,
    pub resolved_version: i64,
    pub require_protected: bool,
    pub audience: String,
    pub max_devices: Option<u8>,
    pub ttl_secs: Option<u64>,
    pub label: String,
}

/// Live view of a device that claimed a slot on a `claim` share.
#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
pub struct ClaimedDeviceView {
    pub device_id: String,
    pub name: Option<String>,
    pub claimed_at: u64,
    pub kicked: bool,
}

/// Live runtime state reported by the embedded `ShareHost` for one share.
#[derive(Debug, Clone)]
pub struct LiveShareSummary {
    pub share_id: String,
    pub active_sessions: usize,
    pub claimed_devices: Vec<ClaimedDeviceView>,
}

/// On-demand lifecycle handle for the dedicated public-shares Tendril host.
pub struct Slot {
    settings: std::result::Result<Settings, String>,
    #[cfg(all(feature = "shares", unix))]
    current: Arc<std::sync::Mutex<Option<Arc<Host>>>>,
    /// Serialises start, idle retirement, and shutdown so they never interleave.
    #[cfg(all(feature = "shares", unix))]
    turn: Arc<tokio::sync::Mutex<()>>,
    /// Test override replacing configured transports with a loopback `/v1/relay`.
    #[cfg(all(feature = "shares", unix))]
    relay_override: std::sync::Mutex<Option<String>>,
    /// Test override replacing default `n0` iroh options.
    #[cfg(all(feature = "shares", unix))]
    p2p_override: std::sync::Mutex<Option<tendril_runtime::P2pOptions>>,
}

impl Slot {
    /// Build a slot for `settings`. Invalid configuration is retained so the
    /// hub keeps serving and reports why public shares are unavailable.
    pub fn new(settings: Result<Settings>) -> Self {
        Self {
            settings: settings.map_err(|err| err.to_string()),
            #[cfg(all(feature = "shares", unix))]
            current: Arc::new(std::sync::Mutex::new(None)),
            #[cfg(all(feature = "shares", unix))]
            turn: Arc::new(tokio::sync::Mutex::new(())),
            #[cfg(all(feature = "shares", unix))]
            relay_override: std::sync::Mutex::new(None),
            #[cfg(all(feature = "shares", unix))]
            p2p_override: std::sync::Mutex::new(None),
        }
    }

    /// Replace configured transports with a loopback `/v1/relay` URL so
    /// hermetic tests never contact public `n0` relays.
    #[doc(hidden)]
    #[cfg(all(feature = "shares", unix))]
    pub fn use_relay_override(&self, relay_url: String) {
        *self
            .relay_override
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner) = Some(relay_url);
    }

    /// Replace default `n0` iroh options for the next started host.
    #[doc(hidden)]
    #[cfg(all(feature = "shares", unix))]
    pub fn use_p2p_override(&self, options: tendril_runtime::P2pOptions) {
        *self
            .p2p_override
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner) = Some(options);
    }

    #[cfg(all(feature = "shares", unix))]
    fn relay_override(&self) -> Option<String> {
        self.relay_override
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .clone()
    }

    #[cfg(all(feature = "shares", unix))]
    fn p2p_override(&self) -> Option<tendril_runtime::P2pOptions> {
        self.p2p_override
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .clone()
    }

    /// Whether public shares are built in and enabled by configuration.
    pub fn enabled(&self) -> bool {
        cfg!(all(feature = "shares", unix)) && self.settings.as_ref().is_ok_and(|s| s.enabled)
    }

    /// Whether this hub can currently mint and serve public shares.
    pub fn available(&self) -> bool {
        self.unavailable_reason().is_none()
    }

    /// Human-readable reason public shares cannot currently run, if any.
    pub fn unavailable_reason(&self) -> Option<String> {
        if !cfg!(all(feature = "shares", unix)) {
            return Some(UNAVAILABLE_UNBUILT.to_string());
        }
        let settings = match &self.settings {
            Ok(settings) => settings,
            Err(message) => return Some(message.clone()),
        };
        if !settings.enabled {
            return Some("public shares are disabled (HUB_SHARES=off)".to_string());
        }
        if !self.has_transport(settings) {
            return Some(
                "no transport configured (enable HUB_SHARES_P2P or set HUB_SHARES_RELAY)"
                    .to_string(),
            );
        }
        None
    }

    /// Configured viewer URL, or the default static viewer URL.
    pub fn viewer_url(&self) -> String {
        self.settings
            .as_ref()
            .map(|s| s.viewer_url.clone())
            .unwrap_or_else(|_| crate::config::DEFAULT_SHARES_VIEWER_URL.to_string())
    }

    /// Whether the embedded `ShareHost` is currently running.
    pub fn is_running(&self) -> bool {
        #[cfg(all(feature = "shares", unix))]
        {
            self.running().is_some()
        }
        #[cfg(not(all(feature = "shares", unix)))]
        {
            false
        }
    }

    #[cfg(all(feature = "shares", unix))]
    fn has_transport(&self, settings: &Settings) -> bool {
        settings.p2p == crate::config::ShareP2p::N0
            || settings.relay.is_some()
            || self.relay_override().is_some()
            || self.p2p_override().is_some()
    }

    #[cfg(not(all(feature = "shares", unix)))]
    fn has_transport(&self, settings: &Settings) -> bool {
        settings.p2p == crate::config::ShareP2p::N0 || settings.relay.is_some()
    }

    fn settings(&self) -> Result<&Settings> {
        if !cfg!(all(feature = "shares", unix)) {
            return Err(Error::Unavailable(UNAVAILABLE_UNBUILT.to_string()));
        }
        let settings = self
            .settings
            .as_ref()
            .map_err(|message| Error::Config(message.clone()))?;
        if !settings.enabled {
            return Err(Error::Unavailable(
                "public shares are disabled (HUB_SHARES=off)".to_string(),
            ));
        }
        if !self.has_transport(settings) {
            return Err(Error::Config(
                "no transport configured (enable HUB_SHARES_P2P or set HUB_SHARES_RELAY)"
                    .to_string(),
            ));
        }
        Ok(settings)
    }

    /// Start the `ShareHost` only when shares are available and `hub.db` holds
    /// at least one active unexpired share. Returns `Ok(())` cleanly otherwise.
    #[cfg_attr(not(all(feature = "shares", unix)), allow(unused_variables))]
    pub async fn start_if_active(&self, db: &turso::Database, data_dir: &Path) -> Result<()> {
        if !self.available() || !crate::store::public_shares::any_active(db).await? {
            return Ok(());
        }
        #[cfg(all(feature = "shares", unix))]
        {
            let settings = self.settings()?;
            self.start(db, data_dir, settings).await?;
        }
        Ok(())
    }

    /// Mint a new public share, starting the `ShareHost` on demand if needed.
    ///
    /// Withdraws the Tendril share if persisting the row into `hub.db` fails.
    #[cfg_attr(not(all(feature = "shares", unix)), allow(unused_variables))]
    pub async fn issue(
        &self,
        db: &turso::Database,
        data_dir: &Path,
        params: IssueParams,
    ) -> Result<IssuedPublicShare> {
        let settings = self.settings()?;
        #[cfg(all(feature = "shares", unix))]
        {
            let (audience, label) = validate_issue_params(&params)?;
            let (host, _issue_guard) = self.start_for_issue(db, data_dir, settings).await?;
            host.issue(db, params, settings, audience, label).await
        }
        #[cfg(not(all(feature = "shares", unix)))]
        {
            let _ = settings;
            Err(Error::Unavailable(UNAVAILABLE_UNBUILT.to_string()))
        }
    }

    /// Withdraw one share from Tendril if the host is running. Missing shares
    /// are ignored.
    #[cfg_attr(not(all(feature = "shares", unix)), allow(unused_variables))]
    pub async fn withdraw(&self, share_id: &str) -> Result<()> {
        #[cfg(all(feature = "shares", unix))]
        if let Some(host) = self.running() {
            host.withdraw(share_id).await?;
        }
        Ok(())
    }

    /// Best-effort withdrawal of multiple shares from Tendril. Never panics.
    #[cfg_attr(not(all(feature = "shares", unix)), allow(unused_variables))]
    pub async fn withdraw_many(&self, share_ids: &[String]) {
        #[cfg(all(feature = "shares", unix))]
        if let Some(host) = self.running() {
            for sid in share_ids {
                if let Err(err) = host.withdraw(sid).await {
                    tracing::warn!(
                        share_id = %sid,
                        error = %err,
                        "shares: failed to withdraw share from Tendril",
                    );
                }
            }
        }
    }

    /// Kick a claimed device from a `claim` share.
    #[cfg_attr(not(all(feature = "shares", unix)), allow(unused_variables))]
    pub async fn kick_device(&self, share_id: &str, device_id: &str) -> Result<()> {
        #[cfg(all(feature = "shares", unix))]
        {
            let Some(host) = self.running() else {
                return Err(Error::NotFound(format!(
                    "no active public share {share_id}"
                )));
            };
            host.kick_device(share_id, device_id).await
        }
        #[cfg(not(all(feature = "shares", unix)))]
        {
            Err(Error::Unavailable(UNAVAILABLE_UNBUILT.to_string()))
        }
    }

    /// Snapshot live session counts and claimed devices keyed by `share_id`.
    pub fn live_summaries(&self) -> HashMap<String, LiveShareSummary> {
        #[cfg(all(feature = "shares", unix))]
        if let Some(host) = self.running() {
            return host.live_summaries();
        }
        HashMap::new()
    }

    /// Stop the running `ShareHost` and drain active sessions.
    pub async fn shutdown(&self) {
        #[cfg(all(feature = "shares", unix))]
        {
            let _turn = self.turn.lock().await;
            let host = self.lock_current().take();
            if let Some(host) = host {
                host.shutdown().await;
            }
        }
    }

    #[cfg(all(feature = "shares", unix))]
    fn lock_current(&self) -> std::sync::MutexGuard<'_, Option<Arc<Host>>> {
        self.current
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    #[cfg(all(feature = "shares", unix))]
    fn running(&self) -> Option<Arc<Host>> {
        self.lock_current().clone()
    }

    #[cfg(all(feature = "shares", unix))]
    async fn start(
        &self,
        db: &turso::Database,
        data_dir: &Path,
        settings: &Settings,
    ) -> Result<Arc<Host>> {
        let _turn = self.turn.lock().await;
        self.ensure_host_locked(db, data_dir, settings).await
    }

    /// Start (or reuse) the host and acquire an `IssueGuard` before releasing
    /// `self.turn`, closing the gap where idle retirement could stop the host
    /// before `Host::issue` begins.
    #[cfg(all(feature = "shares", unix))]
    async fn start_for_issue(
        &self,
        db: &turso::Database,
        data_dir: &Path,
        settings: &Settings,
    ) -> Result<(Arc<Host>, host::IssueGuard)> {
        let _turn = self.turn.lock().await;
        let host = self.ensure_host_locked(db, data_dir, settings).await?;
        let guard = host.begin_issue();
        Ok((host, guard))
    }

    #[cfg(all(feature = "shares", unix))]
    async fn ensure_host_locked(
        &self,
        db: &turso::Database,
        data_dir: &Path,
        settings: &Settings,
    ) -> Result<Arc<Host>> {
        if let Some(host) = self.running() {
            return Ok(host);
        }
        let host = Host::start(
            db,
            data_dir,
            settings,
            self.relay_override(),
            self.p2p_override(),
            Arc::clone(&self.current),
            Arc::clone(&self.turn),
        )
        .await?;
        *self.lock_current() = Some(Arc::clone(&host));
        Ok(host)
    }
}

/// Maximum permitted public share lifetime (100 years), keeping RFC 3339
/// timestamps within safe formatting bounds.
#[cfg(all(feature = "shares", unix))]
const MAX_SHARE_TTL_SECS: u64 = 100 * 365 * 24 * 60 * 60;

#[cfg(all(feature = "shares", unix))]
fn validate_issue_params(
    params: &IssueParams,
) -> Result<(tendril_core::share::ShareAudience, Option<String>)> {
    use tendril_core::share::{MAX_SHARE_CLAIM_DEVICES, MAX_SHARE_LABEL_LEN, ShareAudience};

    if let Some(ttl_secs) = params.ttl_secs
        && (ttl_secs == 0 || ttl_secs > MAX_SHARE_TTL_SECS)
    {
        return Err(Error::InvalidArgument(format!(
            "ttl_secs must be between 1 and {MAX_SHARE_TTL_SECS} seconds or omitted"
        )));
    }
    let audience = match params.audience.as_str() {
        "any" => {
            if params.max_devices.is_some() {
                return Err(Error::InvalidArgument(
                    "max_devices is only valid when audience is 'claim'".to_string(),
                ));
            }
            ShareAudience::Any
        }
        "claim" => {
            let max_devices = params.max_devices.unwrap_or(3);
            if !(1..=MAX_SHARE_CLAIM_DEVICES).contains(&max_devices) {
                return Err(Error::InvalidArgument(format!(
                    "max_devices must be between 1 and {MAX_SHARE_CLAIM_DEVICES}"
                )));
            }
            ShareAudience::Claim { max_devices }
        }
        other => {
            return Err(Error::InvalidArgument(format!(
                "unknown share audience '{other}'; expected 'any' or 'claim'"
            )));
        }
    };
    let trimmed = params.label.trim();
    let label = if trimmed.is_empty() {
        None
    } else {
        if trimmed.len() > MAX_SHARE_LABEL_LEN || trimmed.bytes().any(|b| b < 0x20 || b == 0x7f) {
            return Err(Error::InvalidArgument(format!(
                "label must be at most {MAX_SHARE_LABEL_LEN} UTF-8 bytes without control characters"
            )));
        }
        Some(trimmed.to_string())
    };
    Ok((audience, label))
}

#[cfg(all(test, feature = "shares", unix))]
mod tests {
    use super::*;

    #[test]
    fn max_active_shares_matches_tendril() {
        assert_eq!(MAX_ACTIVE_SHARES, tendril_core::share::MAX_ACTIVE_SHARES);
    }
}
