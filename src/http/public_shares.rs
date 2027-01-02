//! Operator REST routes for public artifact sharing through Tendril.
//!
//! Available to the operator in the web app (owned `Host`, admin auth, and
//! same-origin browser request on writes) and to confirmed paired phones over
//! Tendril ([`crate::phones::guard`]). Hub `/s/{token}` links stay web-only.

use axum::Json;
use axum::body::Bytes;
use axum::extract::State;
use axum::http::{HeaderMap, StatusCode};
use serde::{Deserialize, Serialize};

use crate::app::AppState;
use crate::error::Error;
use crate::http::devices::{operator_for, operator_write_for};
use crate::http::problem::{Problem, ProblemPath, ProblemQuery};
use crate::shares::{ClaimedDeviceView, IssueParams, IssuedPublicShare, LiveShareSummary};
use crate::store::public_shares::{self, HubPublicShareRow, PreflightResult, PublicShareRow};

const DEFAULT_TTL_SECS: u64 = 7 * 24 * 60 * 60;
const HOST_MSG: &str =
    "public shares are managed through the hub's address or HUB_PUBLIC_URL, not another name";
const PHONE_MSG: &str = "public shares are managed from the web app";
const ORIGIN_MSG: &str = "public shares are managed from the hub's own web app";

fn operator(state: &AppState, headers: &HeaderMap) -> std::result::Result<(), Problem> {
    // Requests inside `as_phone` already passed Tendril mutual auth, active
    // device verification, and `phones::guard::ALLOWED`, and carry `Host: hub`.
    if crate::principal::on_phone() {
        return Ok(());
    }
    operator_for(state, headers, HOST_MSG, PHONE_MSG)
}

fn operator_write(state: &AppState, headers: &HeaderMap) -> std::result::Result<(), Problem> {
    if crate::principal::on_phone() {
        return Ok(());
    }
    operator_write_for(state, headers, HOST_MSG, PHONE_MSG, ORIGIN_MSG)
}

fn default_ttl() -> Option<u64> {
    Some(DEFAULT_TTL_SECS)
}

fn deserialize_optional_ttl<'de, D>(deserializer: D) -> std::result::Result<Option<u64>, D::Error>
where
    D: serde::Deserializer<'de>,
{
    Option::<u64>::deserialize(deserializer)
}

#[derive(Debug, Default, Deserialize)]
pub struct PreflightQuery {
    pub version: Option<i64>,
}

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CreatePublicShareBody {
    #[serde(default)]
    pub pin_version: Option<i64>,
    #[serde(default = "default_ttl", deserialize_with = "deserialize_optional_ttl")]
    pub ttl_secs: Option<u64>,
    #[serde(default)]
    pub audience: Option<String>,
    #[serde(default)]
    pub max_devices: Option<u8>,
    #[serde(default)]
    pub label: Option<String>,
}

impl Default for CreatePublicShareBody {
    fn default() -> Self {
        Self {
            pin_version: None,
            ttl_secs: default_ttl(),
            audience: None,
            max_devices: None,
            label: None,
        }
    }
}

#[derive(Debug, Serialize)]
pub struct PublicShareSummary {
    pub share_id: String,
    pub artifact_id: String,
    pub pinned_version: Option<i64>,
    pub require_protected: bool,
    pub audience: String,
    pub max_devices: Option<u8>,
    pub label: String,
    pub created_at: String,
    pub expires_at: Option<String>,
    pub revoked_at: Option<String>,
    pub active_sessions: usize,
    pub claimed_devices: Vec<ClaimedDeviceView>,
}

impl PublicShareSummary {
    fn from_row(row: PublicShareRow, live: Option<&LiveShareSummary>) -> Self {
        Self {
            share_id: row.share_id,
            artifact_id: row.artifact_id,
            pinned_version: row.pinned_version,
            require_protected: row.require_protected,
            audience: row.audience,
            max_devices: row.max_devices,
            label: row.label,
            created_at: row.created_at,
            expires_at: row.expires_at,
            revoked_at: row.revoked_at,
            active_sessions: live.map_or(0, |summary| summary.active_sessions),
            claimed_devices: live
                .map(|summary| summary.claimed_devices.clone())
                .unwrap_or_default(),
        }
    }
}

#[derive(Debug, Serialize)]
pub struct HubPublicShareSummary {
    pub share_id: String,
    pub project_id: String,
    pub artifact_id: String,
    pub artifact_title: String,
    pub pinned_version: Option<i64>,
    pub current_version: i64,
    pub require_protected: bool,
    pub audience: String,
    pub max_devices: Option<u8>,
    pub label: String,
    pub created_at: String,
    pub expires_at: Option<String>,
    pub revoked_at: Option<String>,
    pub active_sessions: usize,
    pub claimed_devices: Vec<ClaimedDeviceView>,
}

impl HubPublicShareSummary {
    fn from_row(row: HubPublicShareRow, live: Option<&LiveShareSummary>) -> Self {
        Self {
            share_id: row.share_id,
            project_id: row.project_id,
            artifact_id: row.artifact_id,
            artifact_title: row.artifact_title,
            pinned_version: row.pinned_version,
            current_version: row.current_version,
            require_protected: row.require_protected,
            audience: row.audience,
            max_devices: row.max_devices,
            label: row.label,
            created_at: row.created_at,
            expires_at: row.expires_at,
            revoked_at: row.revoked_at,
            active_sessions: live.map_or(0, |summary| summary.active_sessions),
            claimed_devices: live
                .map(|summary| summary.claimed_devices.clone())
                .unwrap_or_default(),
        }
    }
}

#[derive(Debug, Serialize)]
pub struct PublicShareList<T> {
    pub enabled: bool,
    pub available: bool,
    pub reason: Option<String>,
    pub viewer_url: String,
    pub active_total: usize,
    pub max_active: usize,
    pub shares: Vec<T>,
}

#[derive(Debug, Serialize)]
pub struct RevokeAllResponse {
    pub revoked: usize,
}

/// `GET /api/v1/artifacts/{id}/public-shares/preflight`
pub async fn preflight(
    State(state): State<AppState>,
    ProblemPath(id): ProblemPath<String>,
    ProblemQuery(query): ProblemQuery<PreflightQuery>,
    headers: HeaderMap,
) -> std::result::Result<Json<PreflightResult>, Problem> {
    operator(&state, &headers)?;
    let result = public_shares::preflight(
        &state.db,
        &state.data_dir,
        Some(&state.host),
        &id,
        query.version,
    )
    .await
    .map_err(|err| Problem::from_error(&err))?;
    Ok(Json(result))
}

/// `GET /api/v1/artifacts/{id}/public-shares`
pub async fn list_for_artifact(
    State(state): State<AppState>,
    ProblemPath(id): ProblemPath<String>,
    headers: HeaderMap,
) -> std::result::Result<Json<PublicShareList<PublicShareSummary>>, Problem> {
    operator(&state, &headers)?;
    let rows = public_shares::list_for_artifact(&state.db, &id)
        .await
        .map_err(|err| Problem::from_error(&err))?;
    let active_total = public_shares::list_active_ids(&state.db)
        .await
        .map_err(|err| Problem::from_error(&err))?
        .len();
    let live = state.shares.live_summaries();
    let shares = rows
        .into_iter()
        .map(|row| {
            let summary = live.get(&row.share_id);
            PublicShareSummary::from_row(row, summary)
        })
        .collect();
    Ok(Json(PublicShareList {
        enabled: state.shares.enabled(),
        available: state.shares.available(),
        reason: state.shares.unavailable_reason(),
        viewer_url: state.shares.viewer_url(),
        active_total,
        max_active: crate::shares::MAX_ACTIVE_SHARES,
        shares,
    }))
}

/// `POST /api/v1/artifacts/{id}/public-shares`
pub async fn create(
    State(state): State<AppState>,
    ProblemPath(id): ProblemPath<String>,
    headers: HeaderMap,
    body: Bytes,
) -> std::result::Result<(StatusCode, Json<IssuedPublicShare>), Problem> {
    operator_write(&state, &headers)?;
    // Reject unavailable/unbuilt binaries before reading the body or store so
    // an empty POST without a JSON content type still reports 503.
    if !state.shares.enabled() {
        let reason = state
            .shares
            .unavailable_reason()
            .unwrap_or_else(|| crate::shares::UNAVAILABLE_UNBUILT.to_string());
        return Err(Problem::from_error(&Error::Unavailable(reason)));
    }

    let payload = if body.iter().all(|byte| byte.is_ascii_whitespace()) {
        CreatePublicShareBody::default()
    } else {
        serde_json::from_slice::<CreatePublicShareBody>(&body).map_err(|err| {
            Problem::from_error(&Error::InvalidArgument(format!(
                "public share body must be valid JSON: {err}"
            )))
        })?
    };

    let check = public_shares::preflight(
        &state.db,
        &state.data_dir,
        Some(&state.host),
        &id,
        payload.pin_version,
    )
    .await
    .map_err(|err| Problem::from_error(&err))?;
    if !check.eligible {
        return Err(Problem::from_error(&Error::Forbidden(
            check
                .blocked_reason
                .unwrap_or_else(|| "this artifact cannot be shared publicly".to_string()),
        )));
    }

    let audience = payload.audience.unwrap_or_else(|| "any".to_string());
    let max_devices = match audience.as_str() {
        "claim" => Some(payload.max_devices.unwrap_or(3)),
        _ => payload.max_devices,
    };
    let issued = state
        .shares
        .issue(
            &state.db,
            &state.data_dir,
            IssueParams {
                artifact_id: id,
                pinned_version: payload.pin_version,
                resolved_version: check.resolved_version,
                require_protected: check.protected || check.confidential,
                audience,
                max_devices,
                ttl_secs: payload.ttl_secs,
                label: payload.label.unwrap_or_default(),
            },
        )
        .await
        .map_err(|err| Problem::from_error(&err))?;

    state.notify();
    Ok((StatusCode::CREATED, Json(issued)))
}

/// `DELETE /api/v1/artifacts/{id}/public-shares/{share_id}`
pub async fn revoke_for_artifact(
    State(state): State<AppState>,
    ProblemPath((id, share_id)): ProblemPath<(String, String)>,
    headers: HeaderMap,
) -> std::result::Result<StatusCode, Problem> {
    operator_write(&state, &headers)?;
    let revoked = public_shares::revoke_for_artifact(&state.db, &id, &share_id)
        .await
        .map_err(|err| Problem::from_error(&err))?;
    if !revoked {
        return Err(Problem::from_error(&Error::NotFound(format!(
            "no active public share {share_id} for artifact {id}"
        ))));
    }
    if let Err(err) = state.shares.withdraw(&share_id).await {
        tracing::warn!(
            share_id = %share_id,
            error = %err,
            "shares: failed to withdraw revoked share from Tendril",
        );
    }
    state.notify();
    Ok(StatusCode::NO_CONTENT)
}

/// `DELETE /api/v1/artifacts/{id}/public-shares/{share_id}/devices/{device_id}`
pub async fn kick_device(
    State(state): State<AppState>,
    ProblemPath((id, share_id, device_id)): ProblemPath<(String, String, String)>,
    headers: HeaderMap,
) -> std::result::Result<StatusCode, Problem> {
    operator_write(&state, &headers)?;
    let exists = public_shares::list_for_artifact(&state.db, &id)
        .await
        .map_err(|err| Problem::from_error(&err))?
        .into_iter()
        .any(|row| row.share_id == share_id && row.revoked_at.is_none());
    if !exists {
        return Err(Problem::from_error(&Error::NotFound(format!(
            "no active public share {share_id} for artifact {id}"
        ))));
    }
    state
        .shares
        .kick_device(&share_id, &device_id)
        .await
        .map_err(|err| Problem::from_error(&err))?;
    state.notify();
    Ok(StatusCode::NO_CONTENT)
}

/// `GET /api/v1/public-shares`
pub async fn list_all(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> std::result::Result<Json<PublicShareList<HubPublicShareSummary>>, Problem> {
    operator(&state, &headers)?;
    let rows = public_shares::list_all(&state.db)
        .await
        .map_err(|err| Problem::from_error(&err))?;
    let active_total = public_shares::list_active_ids(&state.db)
        .await
        .map_err(|err| Problem::from_error(&err))?
        .len();
    let live = state.shares.live_summaries();
    let shares = rows
        .into_iter()
        .map(|row| {
            let summary = live.get(&row.share_id);
            HubPublicShareSummary::from_row(row, summary)
        })
        .collect();
    Ok(Json(PublicShareList {
        enabled: state.shares.enabled(),
        available: state.shares.available(),
        reason: state.shares.unavailable_reason(),
        viewer_url: state.shares.viewer_url(),
        active_total,
        max_active: crate::shares::MAX_ACTIVE_SHARES,
        shares,
    }))
}

/// `DELETE /api/v1/public-shares`
pub async fn revoke_all(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> std::result::Result<Json<RevokeAllResponse>, Problem> {
    operator_write(&state, &headers)?;
    let revoked = public_shares::revoke_all_active(&state.db)
        .await
        .map_err(|err| Problem::from_error(&err))?;
    state.withdraw_public_shares(&revoked).await;
    state.notify();
    Ok(Json(RevokeAllResponse {
        revoked: revoked.len(),
    }))
}
