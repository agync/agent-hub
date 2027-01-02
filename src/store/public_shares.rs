//! Public Tendril artifact share metadata, fetch resolution, digest caching,
//! and pre-share disclosure hygiene scanning.
//!
//! Only capability policy, expiry, and revocation state live in `hub.db`;
//! Tendril share secrets (`sk`) and transport seeds never enter this table.

use std::collections::HashMap;
use std::io::{BufRead, BufReader, Read};
use std::path::{Component, Path, PathBuf};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use time::OffsetDateTime;
use time::format_description::well_known::Rfc3339;
use turso::{Database, Row, Value};

use crate::error::{Error, Result};
use crate::store::{WriteTx, engine};

const HEX: &[u8; 16] = b"0123456789abcdef";
const HASH_CHUNK_BYTES: usize = 64 * 1024;
const SCAN_CHUNK_BYTES: usize = 16 * 1024;
const SCAN_OVERLAP_BYTES: usize = 256;
const FINDINGS_CAP: usize = 20;
const SQL_IN_CHUNK: usize = 500;
const GENERIC_HOSTS: [&str; 3] = ["localhost", "local", "agent-hub"];

/// One row from `artifact_public_shares`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct PublicShareRow {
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
}

/// Parameters for inserting a new public share metadata row.
#[derive(Debug, Clone)]
pub struct NewPublicShare<'a> {
    pub share_id: &'a str,
    pub artifact_id: &'a str,
    pub pinned_version: Option<i64>,
    pub require_protected: bool,
    pub audience: &'a str,
    pub max_devices: Option<u8>,
    pub label: &'a str,
    pub expires_at: Option<&'a str>,
}

/// One row for the hub-wide public share listing, joined with its artifact.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct HubPublicShareRow {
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
}

/// Target artifact version resolved atomically for one share fetch.
#[derive(Debug, Clone)]
pub struct ResolvedPublicArtifact {
    pub share_id: String,
    pub artifact_id: String,
    pub project_id: String,
    pub project_confidential: bool,
    pub title: String,
    pub description: String,
    pub kind: String,
    pub version: i64,
    pub pinned_version: Option<i64>,
    pub require_protected: bool,
    pub protected: bool,
    pub envelope: Option<serde_json::Value>,
    pub size_bytes: i64,
    pub sha256: Option<String>,
    pub path: String,
    pub updated_at: String,
}

/// Result of resolving a public share against `hub.db` in one query.
#[derive(Debug, Clone)]
pub enum ResolveOutcome {
    Ok(Box<ResolvedPublicArtifact>),
    MissingOrInactive,
    Expired,
    PolicyBlocked,
}

/// One redacted disclosure warning from the pre-share hygiene scanner.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct HygieneFinding {
    pub category: String,
    pub line: usize,
    pub snippet: String,
}

/// Policy and disclosure check result before creating a public share.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct PreflightResult {
    pub eligible: bool,
    pub blocked_reason: Option<String>,
    pub protected: bool,
    pub confidential: bool,
    pub resolved_version: i64,
    pub skipped: bool,
    pub skip_reason: Option<String>,
    pub findings: Vec<HygieneFinding>,
    pub findings_truncated: bool,
}

/// Insert a new active public share metadata row.
pub async fn insert(db: &Database, new: NewPublicShare<'_>) -> Result<PublicShareRow> {
    let created_at = crate::store::now_rfc3339();
    let tx = super::begin_write(db).await?;
    tx.execute(
        "INSERT INTO artifact_public_shares(
            share_id, artifact_id, pinned_version, require_protected,
            audience, max_devices, label, created_at, expires_at, revoked_at
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, NULL)",
        vec![
            Value::Text(new.share_id.to_string()),
            Value::Text(new.artifact_id.to_string()),
            opt_int(new.pinned_version),
            Value::Integer(i64::from(new.require_protected)),
            Value::Text(new.audience.to_string()),
            opt_int(new.max_devices.map(i64::from)),
            Value::Text(new.label.to_string()),
            Value::Text(created_at.clone()),
            opt_text(new.expires_at),
        ],
    )
    .await
    .map_err(engine)?;
    tx.commit().await.map_err(engine)?;

    Ok(PublicShareRow {
        share_id: new.share_id.to_string(),
        artifact_id: new.artifact_id.to_string(),
        pinned_version: new.pinned_version,
        require_protected: new.require_protected,
        audience: new.audience.to_string(),
        max_devices: new.max_devices,
        label: new.label.to_string(),
        created_at,
        expires_at: new.expires_at.map(str::to_string),
        revoked_at: None,
    })
}

/// Revoke an active public share by id. Returns whether a row transitioned.
pub async fn revoke(db: &Database, share_id: &str) -> Result<bool> {
    let now = crate::store::now_rfc3339();
    let _turn = super::write_turn().await?;
    let conn = super::connect(db)?;
    let changed = conn
        .execute(
            "UPDATE artifact_public_shares SET revoked_at = ?1 WHERE share_id = ?2 AND revoked_at IS NULL",
            vec![Value::Text(now), Value::Text(share_id.to_string())],
        )
        .await
        .map_err(engine)?;
    Ok(changed > 0)
}

/// Revoke an active public share scoped to `artifact_id`.
pub async fn revoke_for_artifact(db: &Database, artifact_id: &str, share_id: &str) -> Result<bool> {
    let now = crate::store::now_rfc3339();
    let _turn = super::write_turn().await?;
    let conn = super::connect(db)?;
    let changed = conn
        .execute(
            "UPDATE artifact_public_shares
             SET revoked_at = ?1
             WHERE share_id = ?2 AND revoked_at IS NULL AND artifact_id = ?3",
            vec![
                Value::Text(now),
                Value::Text(share_id.to_string()),
                Value::Text(artifact_id.to_string()),
            ],
        )
        .await
        .map_err(engine)?;
    Ok(changed > 0)
}

/// Revoke every active public share and return the revoked share ids.
pub async fn revoke_all_active(db: &Database) -> Result<Vec<String>> {
    let now = crate::store::now_rfc3339();
    let tx = super::begin_write(db).await?;
    let ids = select_ids(
        &tx,
        "SELECT share_id FROM artifact_public_shares WHERE revoked_at IS NULL",
        Vec::new(),
    )
    .await?;
    if !ids.is_empty() {
        tx.execute(
            "UPDATE artifact_public_shares SET revoked_at = ?1 WHERE revoked_at IS NULL",
            vec![Value::Text(now)],
        )
        .await
        .map_err(engine)?;
    }
    tx.commit().await.map_err(engine)?;
    Ok(ids)
}

/// Mark active rows matching `share_ids` as revoked in one transaction.
pub async fn mark_revoked_batch(db: &Database, share_ids: &[String]) -> Result<usize> {
    if share_ids.is_empty() {
        return Ok(0);
    }
    let now = crate::store::now_rfc3339();
    let tx = super::begin_write(db).await?;
    let mut updated = 0usize;
    for chunk in share_ids.chunks(SQL_IN_CHUNK) {
        let holes: Vec<String> = (2..=chunk.len() + 1).map(|i| format!("?{i}")).collect();
        let sql = format!(
            "UPDATE artifact_public_shares
             SET revoked_at = ?1
             WHERE revoked_at IS NULL AND share_id IN ({})",
            holes.join(", ")
        );
        let mut params = Vec::with_capacity(chunk.len() + 1);
        params.push(Value::Text(now.clone()));
        params.extend(chunk.iter().cloned().map(Value::Text));
        let changed = tx.execute(&sql, params).await.map_err(engine)?;
        updated += changed as usize;
    }
    tx.commit().await.map_err(engine)?;
    Ok(updated)
}

/// List all public shares for an artifact, newest first.
pub async fn list_for_artifact(db: &Database, artifact_id: &str) -> Result<Vec<PublicShareRow>> {
    let conn = super::connect(db)?;
    let mut rows = conn
        .query(
            "SELECT share_id, artifact_id, pinned_version, require_protected,
                    audience, max_devices, label, created_at, expires_at, revoked_at
             FROM artifact_public_shares
             WHERE artifact_id = ?1
             ORDER BY created_at DESC, share_id DESC",
            vec![Value::Text(artifact_id.to_string())],
        )
        .await
        .map_err(engine)?;
    let mut shares = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        shares.push(public_share_from_row(&row)?);
    }
    Ok(shares)
}

/// List all public shares across active projects, newest first.
pub async fn list_all(db: &Database) -> Result<Vec<HubPublicShareRow>> {
    let conn = super::connect(db)?;
    let mut rows = conn
        .query(
            "SELECT s.share_id, a.project_id, s.artifact_id, a.title,
                    s.pinned_version, a.current_ver, s.require_protected,
                    s.audience, s.max_devices, s.label, s.created_at,
                    s.expires_at, s.revoked_at
             FROM artifact_public_shares s
             JOIN artifacts a ON a.id = s.artifact_id
             JOIN projects p ON p.id = a.project_id
             WHERE p.status = 'active'
             ORDER BY s.created_at DESC, s.share_id DESC",
            (),
        )
        .await
        .map_err(engine)?;
    let mut shares = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        shares.push(hub_public_share_from_row(&row)?);
    }
    Ok(shares)
}

/// Return share ids that are neither revoked nor expired right now.
pub async fn list_active_ids(db: &Database) -> Result<Vec<String>> {
    let now = OffsetDateTime::now_utc();
    let conn = super::connect(db)?;
    let mut rows = conn
        .query(
            "SELECT share_id, expires_at FROM artifact_public_shares WHERE revoked_at IS NULL",
            (),
        )
        .await
        .map_err(engine)?;
    let mut ids = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        let share_id = required_text(&row, 0)?;
        let expires_at = opt_text_at(&row, 1)?;
        if !is_expired(expires_at.as_deref(), now) {
            ids.push(share_id);
        }
    }
    Ok(ids)
}

/// Return whether at least one unrevoked, unexpired public share exists.
pub async fn any_active(db: &Database) -> Result<bool> {
    let now = OffsetDateTime::now_utc();
    let conn = super::connect(db)?;
    let mut rows = conn
        .query(
            "SELECT expires_at FROM artifact_public_shares WHERE revoked_at IS NULL",
            (),
        )
        .await
        .map_err(engine)?;
    while let Some(row) = rows.next().await.map_err(engine)? {
        let expires_at = opt_text_at(&row, 0)?;
        if !is_expired(expires_at.as_deref(), now) {
            return Ok(true);
        }
    }
    Ok(false)
}

/// Count active, unexpired public shares for one artifact on an existing
/// connection or transaction.
pub(crate) async fn count_active_for_artifact_on(
    conn: &turso::Connection,
    artifact_id: &str,
) -> Result<i64> {
    let now = OffsetDateTime::now_utc();
    let mut rows = conn
        .query(
            "SELECT expires_at
             FROM artifact_public_shares
             WHERE revoked_at IS NULL AND artifact_id = ?1",
            vec![Value::Text(artifact_id.to_string())],
        )
        .await
        .map_err(engine)?;
    let mut count = 0i64;
    while let Some(row) = rows.next().await.map_err(engine)? {
        let expires_at = opt_text_at(&row, 0)?;
        if !is_expired(expires_at.as_deref(), now) {
            count += 1;
        }
    }
    Ok(count)
}

/// Count active, unexpired public shares per artifact in batched queries.
pub async fn count_active_by_artifact(
    db: &Database,
    artifact_ids: &[String],
) -> Result<HashMap<String, i64>> {
    let mut counts = HashMap::new();
    if artifact_ids.is_empty() {
        return Ok(counts);
    }
    let now = OffsetDateTime::now_utc();
    let conn = super::connect(db)?;
    for chunk in artifact_ids.chunks(SQL_IN_CHUNK) {
        let holes: Vec<String> = (1..=chunk.len()).map(|i| format!("?{i}")).collect();
        let sql = format!(
            "SELECT artifact_id, expires_at
             FROM artifact_public_shares
             WHERE revoked_at IS NULL AND artifact_id IN ({})",
            holes.join(", ")
        );
        let params: Vec<Value> = chunk.iter().cloned().map(Value::Text).collect();
        let mut rows = conn.query(&sql, params).await.map_err(engine)?;
        while let Some(row) = rows.next().await.map_err(engine)? {
            let artifact_id = required_text(&row, 0)?;
            let expires_at = opt_text_at(&row, 1)?;
            if !is_expired(expires_at.as_deref(), now) {
                *counts.entry(artifact_id).or_insert(0) += 1;
            }
        }
    }
    Ok(counts)
}

/// Resolve a share for fetch in one SQL join and enforce revocation, expiry,
/// project status, and protection-downgrade policy.
pub async fn resolve_for_fetch(
    db: &Database,
    share_id: &str,
    now_rfc3339: &str,
) -> Result<ResolveOutcome> {
    let now = parse_rfc3339(now_rfc3339)
        .ok_or_else(|| Error::InvalidArgument("invalid RFC 3339 timestamp".to_string()))?;
    let conn = super::connect(db)?;
    let mut rows = conn
        .query(
            "SELECT s.share_id, s.artifact_id, a.project_id, p.confidential,
                    v.title, v.description, v.kind, v.version, s.pinned_version,
                    s.require_protected, v.encrypted, v.envelope, v.size_bytes,
                    v.sha256, v.path, v.created_at, s.revoked_at, s.expires_at, p.status
             FROM artifact_public_shares s
             JOIN artifacts a ON a.id = s.artifact_id
             JOIN projects p ON p.id = a.project_id
             JOIN artifact_versions v
               ON v.artifact_id = s.artifact_id
              AND v.version = COALESCE(s.pinned_version, a.current_ver)
              AND v.version <= a.current_ver
             WHERE s.share_id = ?1",
            vec![Value::Text(share_id.to_string())],
        )
        .await
        .map_err(engine)?;
    let Some(row) = rows.next().await.map_err(engine)? else {
        return Ok(ResolveOutcome::MissingOrInactive);
    };

    let revoked_at = opt_text_at(&row, 16)?;
    let status = required_text(&row, 18)?;
    if revoked_at.is_some() || status != "active" {
        return Ok(ResolveOutcome::MissingOrInactive);
    }

    let expires_at = opt_text_at(&row, 17)?;
    if is_expired(expires_at.as_deref(), now) {
        return Ok(ResolveOutcome::Expired);
    }

    let project_confidential = int_at(&row, 3)? != 0;
    let require_protected = int_at(&row, 9)? != 0;
    let protected = int_at(&row, 10)? != 0;
    if (require_protected || project_confidential) && !protected {
        return Ok(ResolveOutcome::PolicyBlocked);
    }

    let envelope = match opt_text_at(&row, 11)? {
        Some(json) => Some(
            serde_json::from_str(&json)
                .map_err(|err| Error::Engine(format!("stored envelope is not JSON: {err}")))?,
        ),
        None => None,
    };

    Ok(ResolveOutcome::Ok(Box::new(ResolvedPublicArtifact {
        share_id: required_text(&row, 0)?,
        artifact_id: required_text(&row, 1)?,
        project_id: required_text(&row, 2)?,
        project_confidential,
        title: required_text(&row, 4)?,
        description: opt_text_at(&row, 5)?.unwrap_or_default(),
        kind: required_text(&row, 6)?,
        version: int_at(&row, 7)?,
        pinned_version: opt_int_at(&row, 8)?,
        require_protected,
        protected,
        envelope,
        size_bytes: int_at(&row, 12)?,
        sha256: opt_text_at(&row, 13)?.filter(|hex| !hex.is_empty()),
        path: required_text(&row, 14)?,
        updated_at: required_text(&row, 15)?,
    })))
}

/// Return the stored lowercase hex SHA-256 of an artifact version, computing
/// and persisting it with a streaming 64 KiB reader if not yet cached.
pub async fn ensure_version_sha256(
    db: &Database,
    data_dir: &Path,
    artifact_id: &str,
    version: i64,
    rel_path: &str,
) -> Result<String> {
    let conn = super::connect(db)?;
    let mut rows = conn
        .query(
            "SELECT sha256 FROM artifact_versions WHERE artifact_id = ?1 AND version = ?2",
            vec![
                Value::Text(artifact_id.to_string()),
                Value::Integer(version),
            ],
        )
        .await
        .map_err(engine)?;
    let Some(row) = rows.next().await.map_err(engine)? else {
        return Err(Error::NotFound(format!(
            "artifact {artifact_id} has no version {version}"
        )));
    };
    if let Some(existing) = opt_text_at(&row, 0)?.filter(|hex| !hex.is_empty()) {
        return Ok(existing);
    }
    drop(rows);
    drop(conn);

    let full_path = resolve_blob_path(data_dir, rel_path)?;
    let label = format!("artifact {artifact_id} version {version} content");
    let digest = tokio::task::spawn_blocking(move || sha256_file(&full_path, &label))
        .await
        .map_err(|err| Error::Engine(format!("hashing task failed: {err}")))??;

    let _turn = super::write_turn().await?;
    let conn = super::connect(db)?;
    conn.execute(
        "UPDATE artifact_versions
         SET sha256 = ?1
         WHERE artifact_id = ?2 AND version = ?3 AND (sha256 IS NULL OR sha256 = '')",
        vec![
            Value::Text(digest.clone()),
            Value::Text(artifact_id.to_string()),
            Value::Integer(version),
        ],
    )
    .await
    .map_err(engine)?;
    Ok(digest)
}

/// Evaluate confidentiality policy and scan a plain artifact version for
/// accidental local paths, private network addresses, credentials, or internal
/// identifiers.
pub async fn preflight(
    db: &Database,
    data_dir: &Path,
    host_name: Option<&str>,
    artifact_id: &str,
    version: Option<i64>,
) -> Result<PreflightResult> {
    if let Some(v) = version
        && v < 1
    {
        return Err(Error::InvalidArgument(format!(
            "artifact version must be 1 or more, got {v}"
        )));
    }

    let conn = super::connect(db)?;
    let (sql, params) = match version {
        Some(v) => (
            "SELECT a.project_id, p.confidential, p.status,
                    v.version, v.title, v.description, v.encrypted, v.path
             FROM artifacts a
             JOIN projects p ON p.id = a.project_id
             JOIN artifact_versions v
               ON v.artifact_id = a.id
              AND v.version = ?2
              AND v.version <= a.current_ver
             WHERE a.id = ?1",
            vec![Value::Text(artifact_id.to_string()), Value::Integer(v)],
        ),
        None => (
            "SELECT a.project_id, p.confidential, p.status,
                    v.version, v.title, v.description, v.encrypted, v.path
             FROM artifacts a
             JOIN projects p ON p.id = a.project_id
             JOIN artifact_versions v
               ON v.artifact_id = a.id
              AND v.version = a.current_ver
              AND v.version <= a.current_ver
             WHERE a.id = ?1",
            vec![Value::Text(artifact_id.to_string())],
        ),
    };
    let mut rows = conn.query(sql, params).await.map_err(engine)?;
    let Some(row) = rows.next().await.map_err(engine)? else {
        return Err(match version {
            Some(v) => Error::NotFound(format!("artifact {artifact_id} has no version {v}")),
            None => Error::NotFound(format!("artifact {artifact_id} not found")),
        });
    };

    let project_id = required_text(&row, 0)?;
    let confidential = int_at(&row, 1)? != 0;
    let status = required_text(&row, 2)?;
    if status != "active" {
        return Err(Error::NotFound(format!("artifact {artifact_id} not found")));
    }
    let resolved_version = int_at(&row, 3)?;
    let title = required_text(&row, 4)?;
    let description = opt_text_at(&row, 5)?.unwrap_or_default();
    let protected = int_at(&row, 6)? != 0;
    let rel_path = required_text(&row, 7)?;
    drop(rows);
    drop(conn);

    if confidential && !protected {
        return Ok(PreflightResult {
            eligible: false,
            blocked_reason: Some(
                "plain public shares are not allowed in confidential projects; encrypt the artifact first"
                    .to_string(),
            ),
            protected: false,
            confidential: true,
            resolved_version,
            skipped: true,
            skip_reason: Some("policy_blocked".to_string()),
            findings: Vec::new(),
            findings_truncated: false,
        });
    }

    if protected {
        return Ok(PreflightResult {
            eligible: true,
            blocked_reason: None,
            protected: true,
            confidential,
            resolved_version,
            skipped: true,
            skip_reason: Some("encrypted".to_string()),
            findings: Vec::new(),
            findings_truncated: false,
        });
    }

    let full_path = resolve_blob_path(data_dir, &rel_path)?;
    let host_owned = host_name.map(str::to_string);
    let label = format!("artifact {artifact_id} version {resolved_version} content");
    let (findings, findings_truncated) = tokio::task::spawn_blocking(move || {
        scan_artifact_content(
            &title,
            &description,
            &full_path,
            &label,
            &project_id,
            host_owned.as_deref(),
        )
    })
    .await
    .map_err(|err| Error::Engine(format!("hygiene scan task failed: {err}")))??;

    Ok(PreflightResult {
        eligible: true,
        blocked_reason: None,
        protected: false,
        confidential,
        resolved_version,
        skipped: false,
        skip_reason: None,
        findings,
        findings_truncated,
    })
}

/// Remove all public share rows for a deleted artifact inside its `WriteTx` and
/// return the share ids that were active prior to deletion.
pub(crate) async fn revoke_artifact_in_tx(
    tx: &WriteTx,
    artifact_id: &str,
    now: &str,
) -> Result<Vec<String>> {
    let _ = now;
    let active = select_ids(
        tx,
        "SELECT share_id FROM artifact_public_shares WHERE artifact_id = ?1 AND revoked_at IS NULL",
        vec![Value::Text(artifact_id.to_string())],
    )
    .await?;
    tx.execute(
        "DELETE FROM artifact_public_shares WHERE artifact_id = ?1",
        vec![Value::Text(artifact_id.to_string())],
    )
    .await
    .map_err(engine)?;
    Ok(active)
}

/// Revoke active shares pinned strictly below `target_version` inside the
/// squash `WriteTx`. Shares tracking latest (`pinned_version IS NULL`) remain
/// active.
pub(crate) async fn revoke_pinned_below_in_tx(
    tx: &WriteTx,
    artifact_id: &str,
    target_version: i64,
    now: &str,
) -> Result<Vec<String>> {
    let ids = select_ids(
        tx,
        "SELECT share_id
         FROM artifact_public_shares
         WHERE artifact_id = ?1
           AND pinned_version IS NOT NULL
           AND pinned_version < ?2
           AND revoked_at IS NULL",
        vec![
            Value::Text(artifact_id.to_string()),
            Value::Integer(target_version),
        ],
    )
    .await?;
    if !ids.is_empty() {
        tx.execute(
            "UPDATE artifact_public_shares
             SET revoked_at = ?3
             WHERE artifact_id = ?1
               AND pinned_version IS NOT NULL
               AND pinned_version < ?2
               AND revoked_at IS NULL",
            vec![
                Value::Text(artifact_id.to_string()),
                Value::Integer(target_version),
                Value::Text(now.to_string()),
            ],
        )
        .await
        .map_err(engine)?;
    }
    Ok(ids)
}

/// Revoke active plain (`require_protected = 0`) public shares in a project
/// inside the confidentiality transition `WriteTx`.
pub(crate) async fn revoke_plain_in_project_in_tx(
    tx: &WriteTx,
    project_id: &str,
    now: &str,
) -> Result<Vec<String>> {
    let ids = select_ids(
        tx,
        "SELECT s.share_id
         FROM artifact_public_shares s
         JOIN artifacts a ON a.id = s.artifact_id
         WHERE a.project_id = ?1 AND s.require_protected = 0 AND s.revoked_at IS NULL",
        vec![Value::Text(project_id.to_string())],
    )
    .await?;
    if !ids.is_empty() {
        tx.execute(
            "UPDATE artifact_public_shares
             SET revoked_at = ?2
             WHERE require_protected = 0
               AND revoked_at IS NULL
               AND artifact_id IN (SELECT id FROM artifacts WHERE project_id = ?1)",
            vec![
                Value::Text(project_id.to_string()),
                Value::Text(now.to_string()),
            ],
        )
        .await
        .map_err(engine)?;
    }
    Ok(ids)
}

/// Remove all public share rows for artifacts in `project_id` inside the
/// project-delete `WriteTx`, returning the share ids that were active.
pub(crate) async fn revoke_project_in_tx(
    tx: &WriteTx,
    project_id: &str,
    now: &str,
) -> Result<Vec<String>> {
    let _ = now;
    let active = select_ids(
        tx,
        "SELECT s.share_id
         FROM artifact_public_shares s
         JOIN artifacts a ON a.id = s.artifact_id
         WHERE a.project_id = ?1 AND s.revoked_at IS NULL",
        vec![Value::Text(project_id.to_string())],
    )
    .await?;
    tx.execute(
        "DELETE FROM artifact_public_shares
         WHERE artifact_id IN (SELECT id FROM artifacts WHERE project_id = ?1)",
        vec![Value::Text(project_id.to_string())],
    )
    .await
    .map_err(engine)?;
    Ok(active)
}

/// Compute lowercase 64-character hex SHA-256 of an in-memory buffer.
pub(crate) fn sha256_hex(bytes: &[u8]) -> String {
    encode_hex(&Sha256::digest(bytes))
}

fn sha256_file(path: &Path, label: &str) -> Result<String> {
    let mut file = match std::fs::File::open(path) {
        Ok(file) => file,
        Err(err) if err.kind() == std::io::ErrorKind::NotFound => {
            return Err(Error::NotFound(format!(
                "{label} is not on the data volume; the store is inconsistent"
            )));
        }
        Err(err) => return Err(err.into()),
    };
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; HASH_CHUNK_BYTES];
    loop {
        let read = file.read(&mut buf)?;
        if read == 0 {
            break;
        }
        hasher.update(&buf[..read]);
    }
    Ok(encode_hex(&hasher.finalize()))
}

fn encode_hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        out.push(HEX[(byte >> 4) as usize] as char);
        out.push(HEX[(byte & 0x0f) as usize] as char);
    }
    out
}

fn resolve_blob_path(data_dir: &Path, rel: &str) -> Result<PathBuf> {
    let path = Path::new(rel);
    if rel.is_empty()
        || rel.contains('\0')
        || rel.contains("..")
        || path.is_absolute()
        || !path
            .components()
            .all(|comp| matches!(comp, Component::Normal(_) | Component::CurDir))
        || !path
            .components()
            .any(|comp| matches!(comp, Component::Normal(_)))
    {
        return Err(Error::InvalidArgument(format!(
            "blob path '{rel}' is not a safe relative path"
        )));
    }
    Ok(data_dir.join(path))
}

/// Scan text line-by-line for disclosure findings, capping at 20 findings.
pub fn scan_text_for_hygiene(
    text: &str,
    project_id: &str,
    host_name: Option<&str>,
) -> (Vec<HygieneFinding>, bool) {
    let matcher = HygieneMatcher::new(project_id, host_name);
    let mut findings = Vec::new();
    let mut truncated = false;
    for (idx, line) in text.lines().enumerate() {
        scan_line_into(line, idx + 1, 0, &matcher, &mut findings, &mut truncated);
        if truncated {
            break;
        }
    }
    (findings, truncated)
}

fn scan_artifact_content(
    title: &str,
    description: &str,
    path: &Path,
    label: &str,
    project_id: &str,
    host_name: Option<&str>,
) -> Result<(Vec<HygieneFinding>, bool)> {
    let file = match std::fs::File::open(path) {
        Ok(file) => file,
        Err(err) if err.kind() == std::io::ErrorKind::NotFound => {
            return Err(Error::NotFound(format!(
                "{label} is not on the data volume; the store is inconsistent"
            )));
        }
        Err(err) => return Err(err.into()),
    };
    let matcher = HygieneMatcher::new(project_id, host_name);
    let mut findings = Vec::new();
    let mut truncated = false;

    for meta in [title, description] {
        for line in meta.lines() {
            scan_line_into(line, 0, 0, &matcher, &mut findings, &mut truncated);
            if truncated {
                return Ok((findings, true));
            }
        }
    }

    let reader = BufReader::with_capacity(HASH_CHUNK_BYTES, file);
    scan_reader_for_hygiene(reader, &matcher, &mut findings, &mut truncated)?;
    Ok((findings, truncated))
}

fn scan_reader_for_hygiene<R: BufRead>(
    mut reader: R,
    matcher: &HygieneMatcher<'_>,
    findings: &mut Vec<HygieneFinding>,
    truncated: &mut bool,
) -> std::io::Result<()> {
    let mut buf = Vec::with_capacity(SCAN_CHUNK_BYTES);
    let mut line_no = 1usize;
    let mut skip_before = 0usize;

    loop {
        let avail = reader.fill_buf()?;
        if avail.is_empty() {
            if !buf.is_empty() {
                if buf.last() == Some(&b'\r') {
                    buf.pop();
                }
                let text = String::from_utf8_lossy(&buf);
                scan_line_into(&text, line_no, skip_before, matcher, findings, truncated);
            }
            return Ok(());
        }

        let space = SCAN_CHUNK_BYTES.saturating_sub(buf.len());
        if let Some(nl_pos) = avail.iter().position(|&b| b == b'\n')
            && nl_pos <= space
        {
            buf.extend_from_slice(&avail[..nl_pos]);
            reader.consume(nl_pos + 1);
            if buf.last() == Some(&b'\r') {
                buf.pop();
            }
            let text = String::from_utf8_lossy(&buf);
            scan_line_into(&text, line_no, skip_before, matcher, findings, truncated);
            if *truncated {
                return Ok(());
            }
            buf.clear();
            skip_before = 0;
            line_no += 1;
            continue;
        }

        let take = avail.len().min(space);
        buf.extend_from_slice(&avail[..take]);
        reader.consume(take);
        if buf.len() >= SCAN_CHUNK_BYTES {
            let text = String::from_utf8_lossy(&buf);
            scan_line_into(&text, line_no, skip_before, matcher, findings, truncated);
            if *truncated {
                return Ok(());
            }
            let mut drain_to = buf.len().saturating_sub(SCAN_OVERLAP_BYTES);
            while drain_to < buf.len() && (buf[drain_to] & 0xC0) == 0x80 {
                drain_to += 1;
            }
            buf.drain(..drain_to);
            skip_before = buf.len();
        }
    }
}

struct HygieneMatcher<'a> {
    project_id: Option<&'a str>,
    host_name: Option<&'a str>,
}

impl<'a> HygieneMatcher<'a> {
    fn new(project_id: &'a str, host_name: Option<&'a str>) -> Self {
        let project_id = (project_id.len() >= 4).then_some(project_id);
        let host_name = host_name
            .map(str::trim)
            .filter(|host| host.len() >= 4)
            .filter(|host| {
                !GENERIC_HOSTS
                    .iter()
                    .any(|generic| host.eq_ignore_ascii_case(generic))
            });
        Self {
            project_id,
            host_name,
        }
    }
}

fn push_finding(
    findings: &mut Vec<HygieneFinding>,
    truncated: &mut bool,
    category: &str,
    line: usize,
    snippet: String,
    end_byte: usize,
    skip_before: usize,
) -> bool {
    if end_byte <= skip_before {
        return true;
    }
    if findings.len() >= FINDINGS_CAP {
        *truncated = true;
        return false;
    }
    findings.push(HygieneFinding {
        category: category.to_string(),
        line,
        snippet: truncate_snippet(&snippet, 80),
    });
    true
}

fn scan_line_into(
    line: &str,
    line_no: usize,
    skip_before: usize,
    matcher: &HygieneMatcher<'_>,
    findings: &mut Vec<HygieneFinding>,
    truncated: &mut bool,
) {
    let mut emit = |category: &str, snippet: String, end_byte: usize| {
        push_finding(
            findings,
            truncated,
            category,
            line_no,
            snippet,
            end_byte,
            skip_before,
        )
    };

    if !scan_home_paths(line, &mut emit) {
        return;
    }
    if !scan_private_network(line, &mut emit) {
        return;
    }
    if !scan_credentials(line, &mut emit) {
        return;
    }
    if let Some(project_id) = matcher.project_id
        && !scan_exact_id(
            line,
            project_id,
            false,
            true,
            "project_id [redacted]",
            &mut emit,
        )
    {
        return;
    }
    if let Some(host_name) = matcher.host_name {
        let _ = scan_exact_id(
            line,
            host_name,
            true,
            false,
            "host_name [redacted]",
            &mut emit,
        );
    }
}

fn scan_home_paths(line: &str, emit: &mut impl FnMut(&str, String, usize) -> bool) -> bool {
    let bytes = line.as_bytes();
    let mut i = 0usize;
    'outer: while i < bytes.len() {
        // Drive-letter Windows user path: C:\Users\<name> or C:/Users/<name>.
        if bytes[i].is_ascii_alphabetic()
            && !prev_is_alnum(bytes, i)
            && bytes.len() >= i + 9
            && bytes[i + 1] == b':'
            && (bytes[i + 2..i + 9].eq_ignore_ascii_case(b"\\users\\")
                || bytes[i + 2..i + 9].eq_ignore_ascii_case(b"/users/"))
        {
            let name_end = take_while_ascii(bytes, i + 9, is_path_name_byte);
            if name_end > i + 9 {
                let sep = if bytes[i + 2] == b'\\' { "\\" } else { "/" };
                let snippet = format!("{}:{sep}Users{sep}[redacted]", bytes[i] as char);
                if !emit("home_path", snippet, name_end) {
                    return false;
                }
                i = name_end;
                continue;
            }
        }

        // POSIX home path: /home/<name> or /Users/<name>.
        for (prefix, redacted) in [
            (b"/home/".as_slice(), "/home/[redacted]"),
            (b"/Users/".as_slice(), "/Users/[redacted]"),
        ] {
            if bytes[i..].starts_with(prefix) && !prev_is_alnum(bytes, i) {
                let is_drive_prefixed =
                    i >= 2 && bytes[i - 1] == b':' && bytes[i - 2].is_ascii_alphabetic();
                if !is_drive_prefixed {
                    let name_start = i + prefix.len();
                    let name_end = take_while_ascii(bytes, name_start, is_path_name_byte);
                    if name_end > name_start {
                        if !emit("home_path", redacted.to_string(), name_end) {
                            return false;
                        }
                        i = name_end;
                        continue 'outer;
                    }
                }
            }
        }
        i += 1;
    }
    true
}

fn scan_private_network(line: &str, emit: &mut impl FnMut(&str, String, usize) -> bool) -> bool {
    let bytes = line.as_bytes();
    let mut i = 0usize;
    'outer: while i < bytes.len() {
        // Loopback host:port literals.
        for host in [b"localhost:".as_slice(), b"127.0.0.1:".as_slice()] {
            if bytes[i..].len() > host.len()
                && bytes[i..i + host.len()].eq_ignore_ascii_case(host)
                && !prev_is_host_char(bytes, i)
            {
                let port_start = i + host.len();
                let port_end = take_while_ascii(bytes, port_start, |b| b.is_ascii_digit());
                if port_end > port_start {
                    let snippet = line[i..port_end].to_string();
                    if !emit("private_network", snippet, port_end) {
                        return false;
                    }
                    i = port_end;
                    continue 'outer;
                }
            }
        }

        // Tailnet MagicDNS names (*.ts.net).
        if bytes[i..].len() >= 7
            && bytes[i..i + 7].eq_ignore_ascii_case(b".ts.net")
            && i > 0
            && is_host_label_byte(bytes[i - 1])
            && !next_is_host_label_char(bytes, i + 7)
        {
            if !emit("private_network", "[redacted].ts.net".to_string(), i + 7) {
                return false;
            }
            i += 7;
            continue;
        }

        // RFC 1918 and CGNAT IPv4 literals.
        if bytes[i].is_ascii_digit()
            && !prev_is_alnum_or_dot(bytes, i)
            && let Some((a, b, end)) = parse_ipv4_prefix(bytes, i)
            && ipv4_is_private_or_cgnat(a, b)
            && ipv4_has_right_boundary(bytes, end)
        {
            let snippet = if a == 10 {
                "10.[redacted]".to_string()
            } else {
                format!("{a}.{b}.[redacted]")
            };
            if !emit("private_network", snippet, end) {
                return false;
            }
            i = end;
            continue;
        }
        i += 1;
    }
    true
}

fn scan_credentials(line: &str, emit: &mut impl FnMut(&str, String, usize) -> bool) -> bool {
    let bytes = line.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        // PEM private key header.
        if bytes[i..].starts_with(b"-----BEGIN ")
            && let Some(key_end) = find_private_key_header_end(bytes, i + 11)
        {
            if !emit(
                "credential",
                "-----BEGIN [redacted] PRIVATE KEY-----".to_string(),
                key_end,
            ) {
                return false;
            }
            i = key_end;
            continue;
        }

        if !prev_is_word_char(bytes, i) {
            // Authorization bearer token.
            if bytes[i..].len() >= 7
                && bytes[i..i + 6].eq_ignore_ascii_case(b"bearer")
                && matches!(bytes[i + 6], b' ' | b'\t')
            {
                let mut tok_start = i + 6;
                while tok_start < bytes.len() && matches!(bytes[tok_start], b' ' | b'\t') {
                    tok_start += 1;
                }
                let tok_end = take_while_ascii(bytes, tok_start, is_bearer_token_byte);
                if tok_end - tok_start >= 8 {
                    if !emit("credential", "Bearer [redacted]".to_string(), tok_end) {
                        return false;
                    }
                    i = tok_end;
                    continue;
                }
            }

            // GitHub classic token prefix.
            if bytes[i..].starts_with(b"ghp_") {
                let end = take_while_ascii(bytes, i + 4, |b| b.is_ascii_alphanumeric());
                if end - (i + 4) >= 10 {
                    if !emit("credential", "ghp_[redacted]".to_string(), end) {
                        return false;
                    }
                    i = end;
                    continue;
                }
            }

            // GitHub fine-grained token prefix.
            if bytes[i..].starts_with(b"github_pat_") {
                let end =
                    take_while_ascii(bytes, i + 11, |b| b.is_ascii_alphanumeric() || b == b'_');
                if end - (i + 11) >= 10 {
                    if !emit("credential", "github_pat_[redacted]".to_string(), end) {
                        return false;
                    }
                    i = end;
                    continue;
                }
            }

            // API secret key prefix.
            if bytes[i..].starts_with(b"sk-") {
                let end = take_while_ascii(bytes, i + 3, |b| {
                    b.is_ascii_alphanumeric() || b == b'_' || b == b'-'
                });
                if end - (i + 3) >= 12 {
                    if !emit("credential", "sk-[redacted]".to_string(), end) {
                        return false;
                    }
                    i = end;
                    continue;
                }
            }

            // AWS access key id.
            if bytes[i..].starts_with(b"AKIA") && bytes.len() >= i + 20 {
                let body = &bytes[i + 4..i + 20];
                let end = i + 20;
                if body
                    .iter()
                    .all(|b| b.is_ascii_digit() || b.is_ascii_uppercase())
                    && (end == bytes.len()
                        || !(bytes[end].is_ascii_digit() || bytes[end].is_ascii_uppercase()))
                {
                    if !emit("credential", "AKIA[redacted]".to_string(), end) {
                        return false;
                    }
                    i = end;
                    continue;
                }
            }
        }
        i += 1;
    }
    true
}

fn scan_exact_id(
    line: &str,
    needle: &str,
    case_insensitive: bool,
    allow_underscore_boundary: bool,
    redacted_snippet: &str,
    emit: &mut impl FnMut(&str, String, usize) -> bool,
) -> bool {
    let haystack = line.as_bytes();
    let target = needle.as_bytes();
    if target.is_empty() || haystack.len() < target.len() {
        return true;
    }
    let is_id_char = |ch: char| {
        ch.is_ascii_alphanumeric() || ch == '-' || (allow_underscore_boundary && ch == '_')
    };
    let mut i = 0usize;
    while i + target.len() <= haystack.len() {
        let slice = &haystack[i..i + target.len()];
        let matched = if case_insensitive {
            slice.eq_ignore_ascii_case(target)
        } else {
            slice == target
        };
        if matched && line.is_char_boundary(i) && line.is_char_boundary(i + target.len()) {
            let prev_ok = line[..i]
                .chars()
                .next_back()
                .is_none_or(|ch| !is_id_char(ch));
            let next_ok = line[i + target.len()..]
                .chars()
                .next()
                .is_none_or(|ch| !is_id_char(ch));
            if prev_ok && next_ok {
                if !emit(
                    "internal_id",
                    redacted_snippet.to_string(),
                    i + target.len(),
                ) {
                    return false;
                }
                i += target.len();
                continue;
            }
        }
        i += 1;
    }
    true
}

fn find_private_key_header_end(bytes: &[u8], start: usize) -> Option<usize> {
    const SUFFIX: &[u8] = b"PRIVATE KEY-----";
    let mut i = start;
    while i + SUFFIX.len() <= bytes.len() {
        if bytes[i..].starts_with(SUFFIX) {
            return Some(i + SUFFIX.len());
        }
        let b = bytes[i];
        if !b.is_ascii_uppercase() && b != b' ' {
            return None;
        }
        i += 1;
    }
    None
}

fn parse_ipv4_prefix(bytes: &[u8], start: usize) -> Option<(u8, u8, usize)> {
    let mut idx = start;
    let mut octets = [0u8; 4];
    for (slot, octet) in octets.iter_mut().enumerate() {
        let mut digits = 0usize;
        let mut value = 0u16;
        while idx < bytes.len() && bytes[idx].is_ascii_digit() {
            digits += 1;
            if digits > 3 {
                return None;
            }
            value = value * 10 + u16::from(bytes[idx] - b'0');
            idx += 1;
        }
        if digits == 0 || value > 255 {
            return None;
        }
        *octet = value as u8;
        if slot < 3 {
            if idx >= bytes.len() || bytes[idx] != b'.' {
                return None;
            }
            idx += 1;
        }
    }
    Some((octets[0], octets[1], idx))
}

fn ipv4_is_private_or_cgnat(a: u8, b: u8) -> bool {
    a == 10
        || (a == 172 && (16..=31).contains(&b))
        || (a == 192 && b == 168)
        || (a == 100 && (64..=127).contains(&b))
}

fn ipv4_has_right_boundary(bytes: &[u8], end: usize) -> bool {
    if end >= bytes.len() {
        return true;
    }
    let next = bytes[end];
    if next.is_ascii_alphanumeric() {
        return false;
    }
    if next == b'.' && end + 1 < bytes.len() && bytes[end + 1].is_ascii_digit() {
        return false;
    }
    true
}

fn take_while_ascii(bytes: &[u8], start: usize, pred: impl Fn(u8) -> bool) -> usize {
    let mut end = start;
    while end < bytes.len() && pred(bytes[end]) {
        end += 1;
    }
    end
}

fn is_path_name_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-')
}

fn is_host_label_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b == b'-'
}

fn is_bearer_token_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'~' | b'+' | b'/' | b'=' | b'-')
}

fn prev_is_alnum(bytes: &[u8], idx: usize) -> bool {
    idx > 0 && bytes[idx - 1].is_ascii_alphanumeric()
}

fn prev_is_alnum_or_dot(bytes: &[u8], idx: usize) -> bool {
    idx > 0 && (bytes[idx - 1].is_ascii_alphanumeric() || bytes[idx - 1] == b'.')
}

fn prev_is_host_char(bytes: &[u8], idx: usize) -> bool {
    idx > 0
        && (bytes[idx - 1].is_ascii_alphanumeric()
            || bytes[idx - 1] == b'-'
            || bytes[idx - 1] == b'.')
}

fn prev_is_word_char(bytes: &[u8], idx: usize) -> bool {
    idx > 0 && (bytes[idx - 1].is_ascii_alphanumeric() || bytes[idx - 1] == b'_')
}

fn next_is_host_label_char(bytes: &[u8], idx: usize) -> bool {
    idx < bytes.len() && (bytes[idx].is_ascii_alphanumeric() || bytes[idx] == b'-')
}

fn truncate_snippet(snippet: &str, max_chars: usize) -> String {
    let count = snippet.chars().count();
    if count <= max_chars {
        return snippet.to_string();
    }
    let keep = max_chars.saturating_sub(3);
    let mut out: String = snippet.chars().take(keep).collect();
    out.push_str("...");
    out
}

fn parse_rfc3339(stamp: &str) -> Option<OffsetDateTime> {
    OffsetDateTime::parse(stamp, &Rfc3339).ok()
}

pub(crate) fn is_expired(expires_at: Option<&str>, now: OffsetDateTime) -> bool {
    let Some(raw) = expires_at else {
        return false;
    };
    match parse_rfc3339(raw) {
        Some(exp) => exp <= now,
        None => true,
    }
}

async fn select_ids(
    conn: &turso::Connection,
    sql: &str,
    params: Vec<Value>,
) -> Result<Vec<String>> {
    let mut rows = conn.query(sql, params).await.map_err(engine)?;
    let mut ids = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        ids.push(required_text(&row, 0)?);
    }
    Ok(ids)
}

fn public_share_from_row(row: &Row) -> Result<PublicShareRow> {
    Ok(PublicShareRow {
        share_id: required_text(row, 0)?,
        artifact_id: required_text(row, 1)?,
        pinned_version: opt_int_at(row, 2)?,
        require_protected: int_at(row, 3)? != 0,
        audience: required_text(row, 4)?,
        max_devices: opt_u8_at(row, 5)?,
        label: opt_text_at(row, 6)?.unwrap_or_default(),
        created_at: required_text(row, 7)?,
        expires_at: opt_text_at(row, 8)?,
        revoked_at: opt_text_at(row, 9)?,
    })
}

fn hub_public_share_from_row(row: &Row) -> Result<HubPublicShareRow> {
    Ok(HubPublicShareRow {
        share_id: required_text(row, 0)?,
        project_id: required_text(row, 1)?,
        artifact_id: required_text(row, 2)?,
        artifact_title: required_text(row, 3)?,
        pinned_version: opt_int_at(row, 4)?,
        current_version: int_at(row, 5)?,
        require_protected: int_at(row, 6)? != 0,
        audience: required_text(row, 7)?,
        max_devices: opt_u8_at(row, 8)?,
        label: opt_text_at(row, 9)?.unwrap_or_default(),
        created_at: required_text(row, 10)?,
        expires_at: opt_text_at(row, 11)?,
        revoked_at: opt_text_at(row, 12)?,
    })
}

fn required_text(row: &Row, index: usize) -> Result<String> {
    opt_text_at(row, index)?
        .ok_or_else(|| Error::Engine("public share row is missing a column".to_string()))
}

fn opt_text_at(row: &Row, index: usize) -> Result<Option<String>> {
    match row.get_value(index).map_err(engine)? {
        Value::Text(text) => Ok(Some(text)),
        Value::Null => Ok(None),
        other => Err(Error::Engine(format!(
            "expected text in a public share column, found {other:?}"
        ))),
    }
}

fn int_at(row: &Row, index: usize) -> Result<i64> {
    match row.get_value(index).map_err(engine)? {
        Value::Integer(value) => Ok(value),
        other => Err(Error::Engine(format!(
            "expected integer in a public share column, found {other:?}"
        ))),
    }
}

fn opt_int_at(row: &Row, index: usize) -> Result<Option<i64>> {
    match row.get_value(index).map_err(engine)? {
        Value::Integer(value) => Ok(Some(value)),
        Value::Null => Ok(None),
        other => Err(Error::Engine(format!(
            "expected integer or null in a public share column, found {other:?}"
        ))),
    }
}

fn opt_u8_at(row: &Row, index: usize) -> Result<Option<u8>> {
    match opt_int_at(row, index)? {
        Some(value) => u8::try_from(value)
            .map(Some)
            .map_err(|_| Error::Engine(format!("max_devices value {value} out of u8 range"))),
        None => Ok(None),
    }
}

fn opt_text(value: Option<&str>) -> Value {
    match value {
        Some(text) => Value::Text(text.to_string()),
        None => Value::Null,
    }
}

fn opt_int(value: Option<i64>) -> Value {
    match value {
        Some(number) => Value::Integer(number),
        None => Value::Null,
    }
}

#[cfg(test)]
mod tests {
    use std::io::Cursor;

    use super::{
        FINDINGS_CAP, HygieneMatcher, is_expired, parse_rfc3339, resolve_blob_path,
        scan_reader_for_hygiene, scan_text_for_hygiene,
    };

    #[test]
    fn scans_home_paths_and_redacts_usernames() {
        let posix = format!("/{}/alice/notes", "home");
        let mac = format!("/{}/bob/src", "Users");
        let win = format!("C:\\{}\\carol\\doc", "Users");
        let text = format!(
            "posix={posix}\nmac=\"{mac}\"\nwin={win}\nurl=https://example.com/{}/about",
            "home"
        );
        let (findings, truncated) = scan_text_for_hygiene(&text, "p1", None);
        assert!(!truncated);
        assert_eq!(findings.len(), 3);
        assert_eq!(findings[0].category, "home_path");
        assert_eq!(findings[0].line, 1);
        assert!(!findings[0].snippet.contains("alice"));
        assert_eq!(findings[1].line, 2);
        assert!(!findings[1].snippet.contains("bob"));
        assert_eq!(findings[2].line, 3);
        assert!(!findings[2].snippet.contains("carol"));
    }

    #[test]
    fn scans_private_network_literals_and_skips_public_or_versions() {
        let text = "box.tail1234.ts.net\n10.2.3.4\n172.16.0.1\n192.168.1.50\n100.64.0.9\nhttp://localhost:8080\nhttp://127.0.0.1:4173\n8.8.8.8\nv1.10.2.3\n172.32.0.1";
        let (findings, truncated) = scan_text_for_hygiene(text, "p1", None);
        assert!(!truncated);
        let lines: Vec<usize> = findings.iter().map(|f| f.line).collect();
        assert_eq!(lines, vec![1, 2, 3, 4, 5, 6, 7]);
        assert!(findings.iter().all(|f| f.category == "private_network"));
        assert!(!findings[0].snippet.contains("tail1234"));
        assert!(!findings[3].snippet.contains("50"));
    }

    #[test]
    fn scans_credentials_without_echoing_secret_values() {
        let bearer_secret = "eyJhbGciOiJIUzI1NiJ9.supersecret";
        let ghp_secret = "ghp_1234567890abcdef";
        let pat_secret = "github_pat_1234567890_abcdef";
        let sk_secret = "sk-proj-1234567890abcdef";
        let aws_secret = "AKIA1234567890ABCDEF";
        let text = format!(
            "Authorization: Bearer {bearer_secret}\n\
             {ghp_secret}\n\
             {pat_secret}\n\
             {sk_secret}\n\
             {aws_secret}\n\
             -----BEGIN RSA PRIVATE KEY-----\n\
             Bearer of bad news\n\
             disk-image-1234567890"
        );
        let (findings, truncated) = scan_text_for_hygiene(&text, "p1", None);
        assert!(!truncated);
        assert_eq!(findings.len(), 6);
        for secret in [
            bearer_secret,
            "1234567890abcdef",
            "1234567890_abcdef",
            "1234567890ABCDEF",
        ] {
            assert!(
                findings.iter().all(|f| !f.snippet.contains(secret)),
                "snippet leaked secret fragment: {secret}"
            );
        }
        assert!(findings.iter().all(|f| f.category == "credential"));
    }

    #[test]
    fn scans_internal_identifiers_and_skips_generic_hosts() {
        let (findings, truncated) = scan_text_for_hygiene(
            "project alpha-proj on nas-box\nnot-alpha-proj-2",
            "alpha-proj",
            Some("nas-box"),
        );
        assert!(!truncated);
        assert_eq!(findings.len(), 2);
        assert!(findings.iter().all(|f| f.category == "internal_id"));
        assert!(findings.iter().all(|f| f.line == 1));

        for generic in ["localhost", "LOCAL", "agent-hub", "abc"] {
            let (none, _) = scan_text_for_hygiene(generic, "p1", Some(generic));
            assert!(none.is_empty(), "generic host {generic} should be skipped");
        }
    }

    #[test]
    fn caps_findings_at_twenty_and_marks_truncated() {
        let mut lines = Vec::new();
        for i in 0..25 {
            lines.push(format!("/{}/user{i}/file", "home"));
        }
        let (findings, truncated) = scan_text_for_hygiene(&lines.join("\n"), "p1", None);
        assert_eq!(findings.len(), FINDINGS_CAP);
        assert!(truncated);
    }

    #[test]
    fn streaming_scanner_catches_token_across_chunk_boundary() {
        let mut data = vec![b'x'; super::SCAN_CHUNK_BYTES - 5];
        data.extend_from_slice(b" sk-1234567890abcdef trailing");
        let matcher = HygieneMatcher::new("p1", None);
        let mut findings = Vec::new();
        let mut truncated = false;
        scan_reader_for_hygiene(Cursor::new(data), &matcher, &mut findings, &mut truncated)
            .expect("scan");
        assert!(!truncated);
        assert_eq!(findings.len(), 1);
        assert_eq!(findings[0].category, "credential");
        assert_eq!(findings[0].line, 1);
        assert!(!findings[0].snippet.contains("1234567890abcdef"));
    }

    #[test]
    fn rfc3339_expiry_compares_instants_and_fails_closed() {
        let now = parse_rfc3339("2027-01-02T10:00:00Z").expect("now");
        assert!(!is_expired(None, now));
        assert!(!is_expired(Some("2027-01-02T10:00:01Z"), now));
        assert!(is_expired(Some("2027-01-02T10:00:00Z"), now));
        // Same instant expressed with a positive timezone offset is expired.
        assert!(is_expired(Some("2027-01-02T11:00:00+01:00"), now));
        // One second ahead expressed with a negative offset is still active.
        assert!(!is_expired(Some("2027-01-02T05:00:01-05:00"), now));
        // Unparseable values fail closed as expired.
        assert!(is_expired(Some("not-a-timestamp"), now));
    }

    #[test]
    fn resolve_blob_path_rejects_traversal_and_absolute_paths() {
        let root = std::path::Path::new("data");
        assert!(resolve_blob_path(root, "artifacts/p/a/v1.md").is_ok());
        assert!(resolve_blob_path(root, "").is_err());
        assert!(resolve_blob_path(root, ".").is_err());
        assert!(resolve_blob_path(root, "./.").is_err());
        assert!(resolve_blob_path(root, "../secret").is_err());
        assert!(resolve_blob_path(root, "/etc/passwd").is_err());
    }

    #[test]
    fn scanner_handles_multibyte_utf8_without_panicking() {
        let sample_path = format!("/{}/alice", "home");
        let text = format!("caf\u{00e9} \u{2014} sk-1234567890abcdef and \u{00fc}{sample_path}");
        let (findings, truncated) = scan_text_for_hygiene(&text, "proj-utf8", Some("my-host"));
        assert!(!truncated);
        assert_eq!(findings.len(), 2);
        assert_eq!(findings[0].category, "home_path");
        assert_eq!(findings[1].category, "credential");
    }
}
