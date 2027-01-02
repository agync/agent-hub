//! Integration and hermetic Tendril E2E tests for public artifact shares.

mod common;

use agent_hub::app::AppState;
use agent_hub::author::Writer;
use agent_hub::http::router;
use agent_hub::mcp::http_router as mcp_router;
use agent_hub::phones::guard::{ALLOWED, PhoneCaller, REFUSED, phone_router};
use agent_hub::store::artifacts::{
    self as artifact_store, EnvelopeUpdate, NewArtifact, UpdateOptions,
};
use agent_hub::store::projects;
use agent_hub::store::public_shares::{self, NewPublicShare};
use axum::Router;
use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use common::http::{get, json_body, post, problem_body, request, text_body};
use common::state::{ADMIN_TOKEN, TestState, open, open_with};
use common::stdio::PROTOCOL_VERSION;
use serde_json::{Value, json};
use tower::ServiceExt;
use turso::Value as DbValue;

const BEARER: &str = "Bearer token";

const PUBLIC_SHARE_ROUTES: &[(&str, &str)] = &[
    ("GET", "/api/v1/artifacts/{id}/public-shares/preflight"),
    ("GET", "/api/v1/artifacts/{id}/public-shares"),
    ("POST", "/api/v1/artifacts/{id}/public-shares"),
    ("DELETE", "/api/v1/artifacts/{id}/public-shares/{share_id}"),
    (
        "DELETE",
        "/api/v1/artifacts/{id}/public-shares/{share_id}/devices/{device_id}",
    ),
    ("GET", "/api/v1/public-shares"),
    ("DELETE", "/api/v1/public-shares"),
];

async fn call_app(state: &AppState, mut req: Request<Body>) -> axum::response::Response {
    let headers = req.headers_mut();
    headers
        .entry("sec-fetch-site")
        .or_insert(axum::http::HeaderValue::from_static("same-origin"));
    headers
        .entry(header::HOST)
        .or_insert(axum::http::HeaderValue::from_static("127.0.0.1:8080"));
    router(state.clone()).oneshot(req).await.expect("router")
}

async fn publish_plain(
    state: &TestState,
    project_id: &str,
    title: &str,
    content: &[u8],
) -> artifact_store::Artifact {
    artifact_store::publish(
        &state.db,
        state.dir(),
        NewArtifact {
            writer: &Writer::human(),
            project_id,
            title,
            description: "test artifact",
            label: None,
            kind: "markdown",
            content,
            envelope: None,
            session_id: None,
        },
        None,
    )
    .await
    .expect("publish plain artifact")
}

async fn publish_protected(
    state: &TestState,
    project_id: &str,
    title: &str,
    content: &[u8],
) -> artifact_store::Artifact {
    artifact_store::publish(
        &state.db,
        state.dir(),
        NewArtifact {
            writer: &Writer::human(),
            project_id,
            title,
            description: "protected test artifact",
            label: None,
            kind: "markdown",
            content,
            envelope: Some(json!({
                "alg": "AES-256-GCM",
                "v": 1,
                "salt": "0011223344556677",
                "iv": "aabbccddeeff"
            })),
            session_id: None,
        },
        None,
    )
    .await
    .expect("publish protected artifact")
}

async fn insert_share_row(
    state: &TestState,
    share_id: &str,
    artifact_id: &str,
    pinned_version: Option<i64>,
    require_protected: bool,
) {
    public_shares::insert(
        &state.db,
        NewPublicShare {
            share_id,
            artifact_id,
            pinned_version,
            require_protected,
            audience: "any",
            max_devices: None,
            label: "",
            expires_at: None,
        },
    )
    .await
    .expect("insert share row");
}

struct McpClient {
    app: Router,
    session: Option<String>,
    next: u64,
}

impl McpClient {
    fn builder(&self) -> axum::http::request::Builder {
        let mut builder = Request::builder()
            .uri("/mcp")
            .method("POST")
            .header(header::HOST, "127.0.0.1")
            .header(header::CONTENT_TYPE, "application/json")
            .header(header::ACCEPT, "application/json, text/event-stream")
            .header(header::AUTHORIZATION, format!("Bearer {ADMIN_TOKEN}"));
        if let Some(session) = &self.session {
            builder = builder.header("mcp-session-id", session);
        }
        builder
    }

    async fn send(&self, body: Value) -> axum::response::Response {
        self.app
            .clone()
            .oneshot(
                self.builder()
                    .body(Body::from(body.to_string()))
                    .expect("build mcp request"),
            )
            .await
            .expect("mcp request")
    }

    async fn connect(app: Router) -> Self {
        let mut client = Self {
            app,
            session: None,
            next: 0,
        };
        let response = client
            .send(json!({
                "jsonrpc": "2.0",
                "id": 0,
                "method": "initialize",
                "params": {
                    "protocolVersion": PROTOCOL_VERSION,
                    "capabilities": {},
                    "clientInfo": {"name": "public-shares-test", "version": "0.0.0"},
                },
            }))
            .await;
        assert_eq!(response.status(), StatusCode::OK, "mcp session opens");
        client.session = response
            .headers()
            .get("mcp-session-id")
            .and_then(|value| value.to_str().ok())
            .map(str::to_string);
        let _ = text_body(response).await;
        client
            .send(json!({"jsonrpc": "2.0", "method": "notifications/initialized"}))
            .await;
        client
    }

    async fn call_ok(&mut self, name: &str, arguments: Value) -> Value {
        self.next += 1;
        let id = self.next;
        let response = self
            .send(json!({
                "jsonrpc": "2.0",
                "id": id,
                "method": "tools/call",
                "params": {"name": name, "arguments": arguments},
            }))
            .await;
        let body = text_body(response).await;
        let message = body
            .lines()
            .filter_map(|line| line.strip_prefix("data:"))
            .filter_map(|data| serde_json::from_str::<Value>(data.trim()).ok())
            .find(|msg| msg["id"] == id)
            .or_else(|| serde_json::from_str::<Value>(&body).ok())
            .unwrap_or_else(|| panic!("no MCP answer to {name}: {body}"));
        assert_ne!(
            message.pointer("/result/isError"),
            Some(&json!(true)),
            "{name} failed: {message}"
        );
        message
            .pointer("/result/structuredContent")
            .cloned()
            .unwrap_or_else(|| panic!("{name} returned no structuredContent: {message}"))
    }
}

#[tokio::test]
async fn migration_v35_fresh_db_and_public_shares_count_batching() {
    let state = open("ps-v35-batch").await;
    assert_eq!(
        state.schema_version,
        agent_hub::store::schema::SUPPORTED_MAX
    );
    assert!(state.schema_version >= 35);

    projects::create(&state.db, "docs-proj", "Docs")
        .await
        .expect("create project");
    let first = publish_plain(&state, "docs-proj", "First", b"one").await;
    let second = publish_plain(&state, "docs-proj", "Second", b"two").await;

    insert_share_row(&state, "shr_0000000000000001", &first.id, None, false).await;
    insert_share_row(&state, "shr_0000000000000002", &first.id, Some(1), false).await;
    insert_share_row(&state, "shr_0000000000000003", &second.id, None, false).await;
    let revoked = public_shares::revoke(&state.db, "shr_0000000000000003")
        .await
        .expect("revoke");
    assert!(revoked);

    let listed = artifact_store::list_with_session(&state.db, "docs-proj", None)
        .await
        .expect("list artifacts");
    let count_of = |id: &str| {
        listed
            .iter()
            .find(|a| a.id == id)
            .expect("artifact present")
            .public_shares_count
    };
    assert_eq!(count_of(&first.id), 2);
    assert_eq!(count_of(&second.id), 0);

    let resp = call_app(
        &state,
        get("/api/v1/projects/docs-proj/artifacts", Some(BEARER)),
    )
    .await;
    assert_eq!(resp.status(), StatusCode::OK);
    let body = json_body(resp).await;
    let arr = body["artifacts"].as_array().expect("artifacts array");
    let api_count = |id: &str| {
        arr.iter()
            .find(|item| item["id"].as_str() == Some(id))
            .expect("api artifact")["public_shares_count"]
            .as_i64()
            .expect("count integer")
    };
    assert_eq!(api_count(&first.id), 2);
    assert_eq!(api_count(&second.id), 0);
}

#[tokio::test]
async fn preflight_eligibility_and_hygiene_findings() {
    let state = open_with("ps-preflight", |config| {
        config.node_name = Some("atlas-box".to_string());
    })
    .await;
    projects::create(&state.db, "internal-proj", "Internal")
        .await
        .expect("create ordinary project");
    projects::create_with_confidential(&state.db, "secret-proj", "Secret", true)
        .await
        .expect("create confidential project");

    let secret_token = format!("ghp_{}", "0".repeat(36));
    let home_sample = ["/home", "exampleuser", "notes.txt"].join("/");
    let leaky_content = format!(
        "path {home_sample}\n\
         host atlas-box.tail.ts.net\n\
         token {secret_token}\n\
         project internal-proj\n"
    );
    let leaky = publish_plain(&state, "internal-proj", "Leaky", leaky_content.as_bytes()).await;

    let draft_art = artifact_store::draft(
        &state.db,
        state.dir(),
        &Writer::human(),
        &leaky.id,
        b"unsealed draft",
        EnvelopeUpdate::Keep,
        artifact_store::LiveOptions::default(),
    )
    .await
    .expect("create draft");
    let live_ver = draft_art.live_version.expect("live version");

    let conf_plain = publish_plain(&state, "secret-proj", "Plain Secret", b"plain text").await;
    let conf_enc = publish_protected(&state, "secret-proj", "Enc Secret", b"ciphertext").await;

    let resp = call_app(
        &state,
        get(
            &format!("/api/v1/artifacts/{}/public-shares/preflight", leaky.id),
            Some(BEARER),
        ),
    )
    .await;
    assert_eq!(resp.status(), StatusCode::OK);
    let body = json_body(resp).await;
    assert_eq!(body["eligible"], true);
    assert_eq!(body["skipped"], false);
    assert_eq!(body["resolved_version"], 1);
    let findings = body["findings"].as_array().expect("findings");
    assert!(!findings.is_empty(), "expected hygiene findings");
    for finding in findings {
        let snippet = finding["snippet"].as_str().unwrap_or_default();
        assert!(
            !snippet.contains(&secret_token),
            "raw secret token must be redacted from snippet: {snippet}"
        );
    }

    let draft_resp = call_app(
        &state,
        get(
            &format!(
                "/api/v1/artifacts/{}/public-shares/preflight?version={live_ver}",
                leaky.id
            ),
            Some(BEARER),
        ),
    )
    .await;
    assert_eq!(draft_resp.status(), StatusCode::NOT_FOUND);

    let conf_plain_resp = call_app(
        &state,
        get(
            &format!(
                "/api/v1/artifacts/{}/public-shares/preflight",
                conf_plain.id
            ),
            Some(BEARER),
        ),
    )
    .await;
    assert_eq!(conf_plain_resp.status(), StatusCode::OK);
    let conf_plain_body = json_body(conf_plain_resp).await;
    assert_eq!(conf_plain_body["eligible"], false);
    assert_eq!(conf_plain_body["confidential"], true);
    assert!(conf_plain_body["blocked_reason"].as_str().is_some());

    let conf_enc_resp = call_app(
        &state,
        get(
            &format!("/api/v1/artifacts/{}/public-shares/preflight", conf_enc.id),
            Some(BEARER),
        ),
    )
    .await;
    assert_eq!(conf_enc_resp.status(), StatusCode::OK);
    let conf_enc_body = json_body(conf_enc_resp).await;
    assert_eq!(conf_enc_body["eligible"], true);
    assert_eq!(conf_enc_body["protected"], true);
    assert_eq!(conf_enc_body["skipped"], true);
    assert_eq!(conf_enc_body["skip_reason"], "encrypted");
}

#[tokio::test]
async fn concealed_stays_scoped_to_hub_share_tokens() {
    let state = open("ps-concealed").await;
    projects::create(&state.db, "lan-proj", "LAN")
        .await
        .expect("create project");
    let art = publish_plain(&state, "lan-proj", "LAN Report", b"# hello lan").await;
    insert_share_row(&state, "shr_0000000000000010", &art.id, None, false).await;

    let resp = call_app(&state, get(&format!("/artifacts/{}", art.id), None)).await;
    assert_eq!(
        resp.status(),
        StatusCode::OK,
        "Tendril public share must not conceal /artifacts/{{id}}"
    );
}

#[tokio::test]
async fn operator_guards_enforce_host_origin_and_allow_confirmed_phones() {
    let state = open("ps-guards").await;
    projects::create(&state.db, "guard-proj", "Guard Project")
        .await
        .expect("create project");
    let art = publish_plain(&state, "guard-proj", "Guard Art", b"hello").await;
    let now = agent_hub::store::now_rfc3339();
    state
        .db
        .connect()
        .expect("connect")
        .execute(
            "INSERT INTO devices(id, name, kind, state, check_string, paired_at, confirmed_at, wire)
             VALUES ('dev_0000000000000001', 'Pixel', 'android', 'active', NULL, ?1, ?1, 2),
                    ('dev_0000000000000002', 'Pending', 'android', 'pending', '1234', ?1, NULL, 2)",
            vec![DbValue::Text(now)],
        )
        .await
        .expect("insert phones");

    let mut evil_host = get("/api/v1/public-shares", Some(BEARER));
    evil_host
        .headers_mut()
        .insert(header::HOST, "attacker.example".parse().expect("host"));
    let resp = router(state.clone())
        .oneshot(evil_host)
        .await
        .expect("router");
    assert_eq!(resp.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        problem_body(resp).await["details"]["reason"],
        "host_not_allowed"
    );

    let mut no_origin = request("DELETE", "/api/v1/public-shares", Some(BEARER), None);
    no_origin
        .headers_mut()
        .insert(header::HOST, "127.0.0.1:8080".parse().expect("host"));
    let resp = router(state.clone())
        .oneshot(no_origin)
        .await
        .expect("router");
    assert_eq!(resp.status(), StatusCode::FORBIDDEN);

    let mut cross_site = request("DELETE", "/api/v1/public-shares", Some(BEARER), None);
    cross_site
        .headers_mut()
        .insert(header::HOST, "127.0.0.1:8080".parse().expect("host"));
    cross_site
        .headers_mut()
        .insert("sec-fetch-site", "cross-site".parse().expect("site"));
    let resp = router(state.clone())
        .oneshot(cross_site)
        .await
        .expect("router");
    assert_eq!(resp.status(), StatusCode::FORBIDDEN);

    // Confirmed phone calls over Tendril carry `Host: hub` and no bearer/origin.
    let phone_call = |device_id: &str, method: &str, path: &str| {
        let mut req = request(method, path, None, None);
        req.headers_mut()
            .insert(header::HOST, "hub".parse().expect("host"));
        req.extensions_mut().insert(PhoneCaller {
            device_id: device_id.to_string(),
        });
        req
    };

    for (method, path) in [
        ("GET", "/api/v1/public-shares".to_string()),
        ("GET", format!("/api/v1/artifacts/{}/public-shares", art.id)),
        (
            "GET",
            format!("/api/v1/artifacts/{}/public-shares/preflight", art.id),
        ),
        ("DELETE", "/api/v1/public-shares".to_string()),
    ] {
        let resp = phone_router(state.clone())
            .oneshot(phone_call("dev_0000000000000001", method, &path))
            .await
            .expect("phone router");
        assert_eq!(
            resp.status(),
            StatusCode::OK,
            "confirmed phone should reach {method} {path}"
        );
    }

    // Pending and unknown phones are still refused before reaching any handler.
    for bad_id in ["dev_0000000000000002", "dev_missing"] {
        let resp = phone_router(state.clone())
            .oneshot(phone_call(bad_id, "GET", "/api/v1/public-shares"))
            .await
            .expect("phone router");
        assert_eq!(
            resp.status(),
            StatusCode::UNAUTHORIZED,
            "unconfirmed phone {bad_id} must be refused"
        );
    }
}

#[tokio::test]
async fn every_public_share_route_is_in_phones_guard_allowed() {
    let state = open("ps-route-guard").await;
    let mut paths = agent_hub::http::route_paths();
    paths.sort_unstable();
    paths.dedup();
    for entry in PUBLIC_SHARE_ROUTES {
        assert!(
            paths.contains(&entry.1),
            "route path {} missing from http::route_paths()",
            entry.1
        );
        assert!(
            ALLOWED.contains(entry),
            "{entry:?} must be listed in phones::guard::ALLOWED"
        );
        assert!(
            !REFUSED.contains(entry),
            "{entry:?} must not be listed in phones::guard::REFUSED"
        );
    }

    // Hub `/s/{token}` link routes must stay web-only.
    for hub_link_entry in [
        ("GET", "/api/v1/artifacts/{id}/share"),
        ("POST", "/api/v1/artifacts/{id}/share"),
        ("DELETE", "/api/v1/artifacts/{id}/share"),
    ] {
        assert!(
            REFUSED.contains(&hub_link_entry),
            "{hub_link_entry:?} must remain in phones::guard::REFUSED"
        );
        assert!(
            !ALLOWED.contains(&hub_link_entry),
            "{hub_link_entry:?} must not be listed in phones::guard::ALLOWED"
        );
    }

    for (method, path) in PUBLIC_SHARE_ROUTES {
        let concrete = path
            .split('/')
            .map(|seg| if seg.starts_with('{') { "x" } else { seg })
            .collect::<Vec<_>>()
            .join("/");
        let resp = call_app(&state, request(method, &concrete, None, None)).await;
        assert_ne!(
            resp.status(),
            StatusCode::METHOD_NOT_ALLOWED,
            "{method} {path} should be routed"
        );
    }
}

#[tokio::test]
async fn cascade_http_and_mcp_artifact_delete_revoke_shares() {
    let state = open("ps-cascade-art-del").await;
    projects::create(&state.db, "del-proj", "Delete Project")
        .await
        .expect("create project");
    let http_art = publish_plain(&state, "del-proj", "HTTP Del", b"http body").await;
    let mcp_art = publish_plain(&state, "del-proj", "MCP Del", b"mcp body").await;
    insert_share_row(&state, "shr_0000000000000021", &http_art.id, None, false).await;
    insert_share_row(&state, "shr_0000000000000022", &mcp_art.id, None, false).await;

    let del_resp = call_app(
        &state,
        request(
            "DELETE",
            &format!("/api/v1/artifacts/{}", http_art.id),
            Some(BEARER),
            None,
        ),
    )
    .await;
    assert_eq!(del_resp.status(), StatusCode::OK);
    assert!(
        public_shares::list_for_artifact(&state.db, &http_art.id)
            .await
            .expect("list")
            .is_empty()
    );

    let mut mcp = McpClient::connect(mcp_router((*state).clone())).await;
    mcp.call_ok("artifact_delete", json!({ "artifact_id": mcp_art.id }))
        .await;
    assert!(
        public_shares::list_for_artifact(&state.db, &mcp_art.id)
            .await
            .expect("list")
            .is_empty()
    );
}

#[tokio::test]
async fn cascade_http_and_mcp_squash_revokes_only_pinned_below_target() {
    let state = open("ps-cascade-squash").await;
    projects::create(&state.db, "sq-proj", "Squash Project")
        .await
        .expect("create project");

    let http_art = publish_plain(&state, "sq-proj", "HTTP Squash", b"v1").await;
    artifact_store::update(
        &state.db,
        state.dir(),
        &Writer::human(),
        &http_art.id,
        b"v2",
        EnvelopeUpdate::Keep,
        UpdateOptions::default(),
        None,
    )
    .await
    .expect("update http v2");
    insert_share_row(&state, "shr_0000000000000031", &http_art.id, None, false).await;
    insert_share_row(&state, "shr_0000000000000032", &http_art.id, Some(1), false).await;
    insert_share_row(&state, "shr_0000000000000033", &http_art.id, Some(2), false).await;

    let sq_resp = call_app(
        &state,
        post(
            &format!("/api/v1/artifacts/{}/squash", http_art.id),
            Some(BEARER),
            Some(json!({ "version": 2 })),
        ),
    )
    .await;
    assert_eq!(sq_resp.status(), StatusCode::OK);
    let rows = public_shares::list_for_artifact(&state.db, &http_art.id)
        .await
        .expect("list http");
    let revoked_of = |sid: &str| {
        rows.iter()
            .find(|r| r.share_id == sid)
            .expect("share row")
            .revoked_at
            .is_some()
    };
    assert!(!revoked_of("shr_0000000000000031"));
    assert!(revoked_of("shr_0000000000000032"));
    assert!(!revoked_of("shr_0000000000000033"));

    let mcp_art = publish_plain(&state, "sq-proj", "MCP Squash", b"v1").await;
    artifact_store::update(
        &state.db,
        state.dir(),
        &Writer::human(),
        &mcp_art.id,
        b"v2",
        EnvelopeUpdate::Keep,
        UpdateOptions::default(),
        None,
    )
    .await
    .expect("update mcp v2");
    insert_share_row(&state, "shr_0000000000000034", &mcp_art.id, None, false).await;
    insert_share_row(&state, "shr_0000000000000035", &mcp_art.id, Some(1), false).await;

    let mut mcp = McpClient::connect(mcp_router((*state).clone())).await;
    mcp.call_ok(
        "artifact_squash",
        json!({ "artifact_id": mcp_art.id, "version": 2 }),
    )
    .await;
    let mcp_rows = public_shares::list_for_artifact(&state.db, &mcp_art.id)
        .await
        .expect("list mcp");
    let mcp_revoked_of = |sid: &str| {
        mcp_rows
            .iter()
            .find(|r| r.share_id == sid)
            .expect("share row")
            .revoked_at
            .is_some()
    };
    assert!(!mcp_revoked_of("shr_0000000000000034"));
    assert!(mcp_revoked_of("shr_0000000000000035"));
}

#[tokio::test]
async fn cascade_project_confidential_and_delete_and_recover() {
    let state = open("ps-cascade-proj").await;
    projects::create(&state.db, "proj-patch", "Patch")
        .await
        .expect("create patch proj");
    let plain_a = publish_plain(&state, "proj-patch", "Plain", b"plain").await;
    let enc_a = publish_protected(&state, "proj-patch", "Enc", b"cipher").await;
    insert_share_row(&state, "shr_0000000000000041", &plain_a.id, None, false).await;
    insert_share_row(&state, "shr_0000000000000042", &enc_a.id, None, true).await;

    let patch_resp = call_app(
        &state,
        request(
            "PATCH",
            "/api/v1/projects/proj-patch",
            Some(BEARER),
            Some(json!({ "confidential": true })),
        ),
    )
    .await;
    assert_eq!(patch_resp.status(), StatusCode::OK);
    let active = public_shares::list_active_ids(&state.db)
        .await
        .expect("active ids");
    assert!(!active.contains(&"shr_0000000000000041".to_string()));
    assert!(active.contains(&"shr_0000000000000042".to_string()));

    projects::create(&state.db, "proj-direct", "Direct")
        .await
        .expect("create direct proj");
    let plain_b = publish_plain(&state, "proj-direct", "Plain B", b"plain").await;
    let enc_b = publish_protected(&state, "proj-direct", "Enc B", b"cipher").await;
    insert_share_row(&state, "shr_0000000000000043", &plain_b.id, None, false).await;
    insert_share_row(&state, "shr_0000000000000044", &enc_b.id, None, true).await;
    let revoked_direct =
        projects::set_confidential_returning_revoked_shares(&state.db, "proj-direct", true)
            .await
            .expect("set confidential");
    assert_eq!(revoked_direct, vec!["shr_0000000000000043".to_string()]);

    let del_proj_resp = call_app(
        &state,
        request("DELETE", "/api/v1/projects/proj-patch", Some(BEARER), None),
    )
    .await;
    assert_eq!(del_proj_resp.status(), StatusCode::NO_CONTENT);
    assert!(
        public_shares::list_for_artifact(&state.db, &enc_a.id)
            .await
            .expect("list deleted project")
            .is_empty()
    );

    projects::create(&state.db, "proj-recover", "Recover")
        .await
        .expect("create recover proj");
    let rec_art = publish_plain(&state, "proj-recover", "Recover Art", b"body").await;
    insert_share_row(&state, "shr_0000000000000045", &rec_art.id, None, false).await;
    state
        .db
        .connect()
        .expect("connect")
        .execute(
            "UPDATE projects SET status = 'deleting' WHERE id = 'proj-recover'",
            (),
        )
        .await
        .expect("mark deleting");
    let (recovered, revoked_rec) =
        projects::recover_returning_revoked_shares(&state.db, state.dir())
            .await
            .expect("recover");
    assert_eq!(recovered, 1);
    assert_eq!(revoked_rec, vec!["shr_0000000000000045".to_string()]);
}

#[cfg(all(feature = "shares", unix))]
mod tendril_e2e {
    use super::*;
    use std::collections::BTreeSet;
    use std::sync::Arc;
    use std::time::Duration;

    use agent_hub::config::{ShareP2p, Shares};
    use agent_hub::shares::Slot;
    use agent_hub::shares::protocol::{TAG_CHUNK, TAG_CONTROL, TAG_DONE, encode_control};
    use common::temp::TempDir;
    use sha2::{Digest, Sha256};
    use tendril_core::identity::EndpointIdentity;
    use tendril_core::roster::Roster;
    use tendril_core::session::SessionCloseCode;
    use tendril_runtime::{
        ConnectShareOptions, EmbeddedRelay, InboundRouter, IssueShareOptions, RosterAccess,
        SessionEvent, ShareGuestQuota, ShareHostSupervisor, ShareRelayConfig, StateStore,
        V2SessionDriver, connect_share,
    };

    const WAIT: Duration = Duration::from_secs(15);

    struct ShareHub {
        test: TestState,
        state: AppState,
        relay: EmbeddedRelay,
        shares_dir: std::path::PathBuf,
        _tendril_dir: TempDir,
    }

    impl ShareHub {
        async fn new(tag: &str) -> Self {
            let relay = EmbeddedRelay::bind_local("127.0.0.1")
                .await
                .expect("start embedded relay");
            let test = open(tag).await;
            let tendril_dir = TempDir::new(&format!("{tag}-tendril"));
            let shares_dir = tendril_dir.path().join("tendril-shares");
            let mut state = (*test).clone();
            let slot = Arc::new(Slot::new(Ok(Shares {
                enabled: true,
                p2p: ShareP2p::Off,
                relay: Some(relay.ws_url()),
                relay_auth_file: None,
                viewer_url: "https://hub.example/open".to_string(),
                display_name: "agent-hub".to_string(),
                state_dir: shares_dir.clone(),
            })));
            slot.use_relay_override(relay.ws_url());
            state.shares = slot;
            Self {
                test,
                state,
                relay,
                shares_dir,
                _tendril_dir: tendril_dir,
            }
        }

        async fn stop(self) {
            self.state.shares.shutdown().await;
            self.relay.shutdown().await.expect("shutdown relay");
        }
    }

    fn sha256_hex(bytes: &[u8]) -> String {
        Sha256::digest(bytes)
            .iter()
            .map(|byte| format!("{byte:02x}"))
            .collect()
    }

    fn fetch_frame(if_none_match: Option<&str>) -> Vec<u8> {
        encode_control(&json!({
            "v": 1,
            "op": "fetch",
            "if_none_match_sha256": if_none_match,
        }))
    }

    async fn try_next_event(
        driver: &mut V2SessionDriver,
        roster: &mut Roster,
    ) -> Result<SessionEvent, String> {
        match tokio::time::timeout(WAIT, driver.next_event_now(roster)).await {
            Err(_) => Err("session event timed out".to_string()),
            Ok(Err(err)) => Err(format!("session error: {err}")),
            Ok(Ok(None)) => Err("session stream closed".to_string()),
            Ok(Ok(Some(event))) => Ok(event),
        }
    }

    async fn fetch_artifact(
        visitor: &EndpointIdentity,
        uri: &str,
        if_none_match: Option<&str>,
    ) -> Result<(Value, Vec<u8>, Option<u16>), String> {
        let mut guest = connect_share(visitor, uri, ConnectShareOptions::default())
            .await
            .map_err(|err| err.to_string())?;
        let mut roster = Roster::new();
        guest
            .send_data(&fetch_frame(if_none_match))
            .await
            .map_err(|err| err.to_string())?;

        let first = match try_next_event(&mut guest, &mut roster).await? {
            SessionEvent::AppData(frame) => frame,
            SessionEvent::Closed { code, reason } => {
                return Err(format!("closed {code}: {reason}"));
            }
            other => return Err(format!("unexpected first event: {other:?}")),
        };
        assert_eq!(first[0], TAG_CONTROL);
        let control: Value = serde_json::from_slice(&first[1..]).expect("control json");
        let op = control["op"].as_str().unwrap_or_default().to_string();
        if op == "not_modified" {
            let _ = guest.send_close(SessionCloseCode::NORMAL, "done").await;
            return Ok((control, Vec::new(), None));
        }
        if op == "error" {
            let close = match try_next_event(&mut guest, &mut roster).await {
                Ok(SessionEvent::Closed { code, .. }) => Some(code),
                _ => None,
            };
            return Ok((control, Vec::new(), close));
        }
        assert_eq!(op, "meta");
        let expected_chunks = control["chunks"].as_u64().expect("chunks") as usize;
        let expected_len = control["size_bytes"].as_u64().expect("size_bytes") as usize;
        let mut data = Vec::with_capacity(expected_len);
        let mut seq = 0u32;
        loop {
            match try_next_event(&mut guest, &mut roster).await? {
                SessionEvent::AppData(frame) => match frame[0] {
                    TAG_CHUNK => {
                        let got_seq = u32::from_be_bytes([frame[1], frame[2], frame[3], frame[4]]);
                        assert_eq!(got_seq, seq, "chunk sequence order");
                        seq += 1;
                        data.extend_from_slice(&frame[5..]);
                    }
                    TAG_DONE => {
                        assert_eq!(seq as usize, expected_chunks);
                        assert_eq!(data.len(), expected_len);
                        assert_eq!(
                            sha256_hex(&data),
                            control["sha256"].as_str().expect("sha256")
                        );
                        break;
                    }
                    other => panic!("unexpected frame tag {other}"),
                },
                SessionEvent::Closed { code, reason } => {
                    return Err(format!("closed mid-transfer {code}: {reason}"));
                }
                _ => {}
            }
        }
        let _ = guest.send_close(SessionCloseCode::NORMAL, "done").await;
        Ok((control, data, None))
    }

    async fn create_share_http(
        state: &AppState,
        artifact_id: &str,
        body: Option<Value>,
    ) -> axum::response::Response {
        call_app(
            state,
            post(
                &format!("/api/v1/artifacts/{artifact_id}/public-shares"),
                Some(BEARER),
                body,
            ),
        )
        .await
    }

    #[tokio::test]
    async fn active_share_cap_64_returns_conflict() {
        let hub = ShareHub::new("ps-cap-64").await;
        projects::create(&hub.state.db, "cap-proj", "Cap")
            .await
            .expect("create project");
        let art = publish_plain(&hub.test, "cap-proj", "Cap Art", b"cap").await;

        for i in 0..agent_hub::shares::MAX_ACTIVE_SHARES {
            let resp = create_share_http(
                &hub.state,
                &art.id,
                Some(json!({ "label": format!("share-{i}") })),
            )
            .await;
            assert_eq!(resp.status(), StatusCode::CREATED, "share {i}");
        }

        let overflow = create_share_http(&hub.state, &art.id, Some(json!({}))).await;
        assert_eq!(overflow.status(), StatusCode::CONFLICT);
        assert!(
            problem_body(overflow).await["detail"]
                .as_str()
                .is_some_and(|detail| detail.contains("64"))
        );

        let list = call_app(&hub.state, get("/api/v1/public-shares", Some(BEARER))).await;
        assert_eq!(list.status(), StatusCode::OK);
        let body = json_body(list).await;
        assert_eq!(body["active_total"], 64);
        assert_eq!(body["max_active"], 64);
        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_any_fetch_verifies_sha256_and_strips_metadata() {
        let hub = ShareHub::new("ps-e2e-any").await;
        projects::create(&hub.state.db, "secret-project-name", "Project")
            .await
            .expect("create project");
        let payload = b"# Public Report\n\nVerified end to end.\n";
        let art = publish_plain(&hub.test, "secret-project-name", "Public Report", payload).await;

        let created = create_share_http(&hub.state, &art.id, Some(json!({}))).await;
        assert_eq!(created.status(), StatusCode::CREATED);
        let issued = json_body(created).await;
        let tendril_uri = issued["tendril_uri"].as_str().expect("tendril_uri");

        let visitor = EndpointIdentity::generate().expect("visitor identity");
        let (meta, bytes, close) = fetch_artifact(&visitor, tendril_uri, None)
            .await
            .expect("fetch ok");
        assert!(close.is_none());
        assert_eq!(bytes, payload);
        assert_eq!(meta["live_tracking"], true);
        assert_eq!(meta["version"], 1);
        assert_eq!(meta["sha256"], sha256_hex(payload));

        let keys: BTreeSet<&str> = meta
            .as_object()
            .expect("meta object")
            .keys()
            .map(String::as_str)
            .collect();
        for forbidden in [
            "project_id",
            "session_id",
            "actor",
            "member",
            "agent",
            "path",
            "host",
            "comments",
            "versions",
        ] {
            assert!(!keys.contains(forbidden), "meta leaked {forbidden}: {meta}");
        }
        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_claim_allows_same_device_reconnects_rejects_second_and_kick_blocks() {
        let hub = ShareHub::new("ps-e2e-claim").await;
        projects::create(&hub.state.db, "claim-proj", "Claim")
            .await
            .expect("create project");
        let payload = b"claim gated document";
        let art = publish_plain(&hub.test, "claim-proj", "Claim Doc", payload).await;

        let created = create_share_http(
            &hub.state,
            &art.id,
            Some(json!({ "audience": "claim", "max_devices": 1 })),
        )
        .await;
        assert_eq!(created.status(), StatusCode::CREATED);
        let issued = json_body(created).await;
        let share_id = issued["share_id"].as_str().expect("share_id");
        let tendril_uri = issued["tendril_uri"].as_str().expect("tendril_uri");

        let visitor1 = EndpointIdentity::generate().expect("visitor1");
        let visitor2 = EndpointIdentity::generate().expect("visitor2");

        // First claim succeeds.
        let (_, bytes1, _) = fetch_artifact(&visitor1, tendril_uri, None)
            .await
            .expect("first claim fetch");
        assert_eq!(bytes1, payload);

        // Second consecutive reconnect with the same claimed device must also
        // succeed (proves roster stamp reload after accept_with_store).
        let (_, bytes2, _) = fetch_artifact(&visitor1, tendril_uri, None)
            .await
            .expect("second reconnect with same claimed device");
        assert_eq!(bytes2, payload);

        let list = call_app(
            &hub.state,
            get(
                &format!("/api/v1/artifacts/{}/public-shares", art.id),
                Some(BEARER),
            ),
        )
        .await;
        assert_eq!(list.status(), StatusCode::OK);
        let list_body = json_body(list).await;
        let claimed = list_body["shares"][0]["claimed_devices"]
            .as_array()
            .expect("claimed_devices");
        assert_eq!(claimed.len(), 1);
        let device_id = claimed[0]["device_id"].as_str().expect("device_id");

        // Distinct second device is rejected by max_devices = 1. In Wire v2
        // `connect_share` returns after msg2/msg3 before the host rejects msg3,
        // so drive the session through fetch and assert zero bytes are served.
        let second_dev = fetch_artifact(&visitor2, tendril_uri, None).await;
        assert!(
            second_dev.is_err(),
            "second distinct device must be rejected when max_devices = 1, got {second_dev:?}"
        );

        // Kick claimed device and verify subsequent reconnect fails.
        let kick = call_app(
            &hub.state,
            request(
                "DELETE",
                &format!(
                    "/api/v1/artifacts/{}/public-shares/{share_id}/devices/{device_id}",
                    art.id
                ),
                Some(BEARER),
                None,
            ),
        )
        .await;
        assert_eq!(kick.status(), StatusCode::NO_CONTENT);

        let after_kick = fetch_artifact(&visitor1, tendril_uri, None).await;
        assert!(
            match after_kick {
                Err(_) => true,
                Ok((ctrl, _, close)) => {
                    ctrl["op"] == "error" && close == Some(SessionCloseCode::POLICY_VIOLATION)
                }
            },
            "kicked device must be refused"
        );
        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_latest_updates_on_seal_and_if_none_match_returns_not_modified() {
        let hub = ShareHub::new("ps-e2e-latest").await;
        projects::create(&hub.state.db, "lat-proj", "Latest")
            .await
            .expect("create project");
        let v1 = b"version-one-content";
        let art = publish_plain(&hub.test, "lat-proj", "Live Track", v1).await;
        artifact_store::draft(
            &hub.state.db,
            hub.test.dir(),
            &Writer::human(),
            &art.id,
            b"unsealed-draft-must-not-leak",
            EnvelopeUpdate::Keep,
            artifact_store::LiveOptions::default(),
        )
        .await
        .expect("draft");

        let created = create_share_http(&hub.state, &art.id, Some(json!({}))).await;
        assert_eq!(created.status(), StatusCode::CREATED);
        let tendril_uri = json_body(created).await["tendril_uri"]
            .as_str()
            .expect("tendril_uri")
            .to_string();

        let visitor = EndpointIdentity::generate().expect("visitor");
        let (meta1, bytes1, _) = fetch_artifact(&visitor, &tendril_uri, None)
            .await
            .expect("fetch v1");
        assert_eq!(meta1["version"], 1);
        assert_eq!(meta1["live_tracking"], true);
        assert_eq!(bytes1, v1);
        let v1_sha = sha256_hex(v1);

        let (not_mod, empty, _) = fetch_artifact(&visitor, &tendril_uri, Some(&v1_sha))
            .await
            .expect("fetch not modified");
        assert_eq!(not_mod["op"], "not_modified");
        assert_eq!(not_mod["version"], 1);
        assert_eq!(not_mod["sha256"], v1_sha);
        assert!(empty.is_empty());

        let v2 = b"version-two-sealed";
        artifact_store::update(
            &hub.state.db,
            hub.test.dir(),
            &Writer::human(),
            &art.id,
            v2,
            EnvelopeUpdate::Keep,
            UpdateOptions::default(),
            None,
        )
        .await
        .expect("seal v2");

        let (meta2, bytes2, _) = fetch_artifact(&visitor, &tendril_uri, Some(&v1_sha))
            .await
            .expect("fetch v2");
        assert_eq!(meta2["version"], 2);
        assert_eq!(bytes2, v2);
        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_pinned_share_stays_on_v1_after_v2_is_sealed() {
        let hub = ShareHub::new("ps-e2e-pin").await;
        projects::create(&hub.state.db, "pin-proj", "Pin")
            .await
            .expect("create project");
        let v1 = b"pinned-v1";
        let art = publish_plain(&hub.test, "pin-proj", "Pinned Doc", v1).await;
        let created =
            create_share_http(&hub.state, &art.id, Some(json!({ "pin_version": 1 }))).await;
        assert_eq!(created.status(), StatusCode::CREATED);
        let tendril_uri = json_body(created).await["tendril_uri"]
            .as_str()
            .expect("tendril_uri")
            .to_string();

        artifact_store::update(
            &hub.state.db,
            hub.test.dir(),
            &Writer::human(),
            &art.id,
            b"newer-v2",
            EnvelopeUpdate::Keep,
            UpdateOptions::default(),
            None,
        )
        .await
        .expect("update v2");

        let visitor = EndpointIdentity::generate().expect("visitor");
        let (meta, bytes, _) = fetch_artifact(&visitor, &tendril_uri, None)
            .await
            .expect("fetch pinned v1");
        assert_eq!(meta["version"], 1);
        assert_eq!(meta["live_tracking"], false);
        assert_eq!(bytes, v1);
        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_protection_downgrade_refuses_with_policy_blocked_and_zero_bytes() {
        let hub = ShareHub::new("ps-e2e-downgrade").await;
        projects::create(&hub.state.db, "enc-proj", "Encrypted")
            .await
            .expect("create project");
        let art = publish_protected(&hub.test, "enc-proj", "Protected Doc", b"cipher-v1").await;

        let created = create_share_http(&hub.state, &art.id, Some(json!({}))).await;
        assert_eq!(created.status(), StatusCode::CREATED);
        let issued = json_body(created).await;
        assert_eq!(issued["require_protected"], true);
        let tendril_uri = issued["tendril_uri"].as_str().expect("tendril_uri");

        artifact_store::update(
            &hub.state.db,
            hub.test.dir(),
            &Writer::human(),
            &art.id,
            b"accidental-plaintext-v2",
            EnvelopeUpdate::Clear,
            UpdateOptions::default(),
            None,
        )
        .await
        .expect("clear envelope in v2");

        let visitor = EndpointIdentity::generate().expect("visitor");
        let (control, data, close) = fetch_artifact(&visitor, tendril_uri, None)
            .await
            .expect("error frame returned");
        assert_eq!(control["op"], "error");
        assert_eq!(control["code"], "policy_blocked");
        assert!(data.is_empty());
        assert_eq!(close, Some(SessionCloseCode::POLICY_VIOLATION));
        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_withdraw_and_cascades_close_or_refuse_guest() {
        let hub = ShareHub::new("ps-e2e-withdraw").await;
        projects::create(&hub.state.db, "wd-proj", "Withdraw")
            .await
            .expect("create project");
        let art_a = publish_plain(&hub.test, "wd-proj", "Art A", b"alpha").await;
        let art_b = publish_plain(&hub.test, "wd-proj", "Art B", b"bravo-v1").await;

        let s_del =
            json_body(create_share_http(&hub.state, &art_a.id, Some(json!({}))).await).await;
        let s_del_id = s_del["share_id"].as_str().expect("s_del id");
        let s_del_uri = s_del["tendril_uri"].as_str().expect("s_del uri");

        let s_art_del =
            json_body(create_share_http(&hub.state, &art_a.id, Some(json!({}))).await).await;
        let s_art_del_uri = s_art_del["tendril_uri"].as_str().expect("s_art_del uri");

        let s_pin = json_body(
            create_share_http(&hub.state, &art_b.id, Some(json!({ "pin_version": 1 }))).await,
        )
        .await;
        let s_pin_uri = s_pin["tendril_uri"].as_str().expect("s_pin uri");

        let s_conf =
            json_body(create_share_http(&hub.state, &art_b.id, Some(json!({}))).await).await;
        let s_conf_uri = s_conf["tendril_uri"].as_str().expect("s_conf uri");

        let visitor = EndpointIdentity::generate().expect("visitor");
        let assert_refused = |res: Result<(Value, Vec<u8>, Option<u16>), String>, label: &str| {
            let refused = match res {
                Err(_) => true,
                Ok((ctrl, bytes, close)) => {
                    ctrl["op"] == "error"
                        && ctrl["code"] == "share_revoked"
                        && bytes.is_empty()
                        && close == Some(SessionCloseCode::POLICY_VIOLATION)
                }
            };
            assert!(refused, "{label} must be refused");
        };

        let del = call_app(
            &hub.state,
            request(
                "DELETE",
                &format!("/api/v1/artifacts/{}/public-shares/{s_del_id}", art_a.id),
                Some(BEARER),
                None,
            ),
        )
        .await;
        assert_eq!(del.status(), StatusCode::NO_CONTENT);
        assert_refused(
            fetch_artifact(&visitor, s_del_uri, None).await,
            "direct revoke",
        );

        let del_art = call_app(
            &hub.state,
            request(
                "DELETE",
                &format!("/api/v1/artifacts/{}", art_a.id),
                Some(BEARER),
                None,
            ),
        )
        .await;
        assert_eq!(del_art.status(), StatusCode::OK);
        assert_refused(
            fetch_artifact(&visitor, s_art_del_uri, None).await,
            "http artifact delete",
        );

        artifact_store::update(
            &hub.state.db,
            hub.test.dir(),
            &Writer::human(),
            &art_b.id,
            b"bravo-v2",
            EnvelopeUpdate::Keep,
            UpdateOptions::default(),
            None,
        )
        .await
        .expect("update b v2");
        let sq = call_app(
            &hub.state,
            post(
                &format!("/api/v1/artifacts/{}/squash", art_b.id),
                Some(BEARER),
                Some(json!({ "version": 2 })),
            ),
        )
        .await;
        assert_eq!(sq.status(), StatusCode::OK);
        assert_refused(
            fetch_artifact(&visitor, s_pin_uri, None).await,
            "squash pinned",
        );

        let patch = call_app(
            &hub.state,
            request(
                "PATCH",
                "/api/v1/projects/wd-proj",
                Some(BEARER),
                Some(json!({ "confidential": true })),
            ),
        )
        .await;
        assert_eq!(patch.status(), StatusCode::OK);
        assert_refused(
            fetch_artifact(&visitor, s_conf_uri, None).await,
            "project confidential",
        );

        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_bidirectional_startup_reconciliation() {
        let hub = ShareHub::new("ps-e2e-reconcile").await;
        projects::create(&hub.state.db, "rec-proj", "Reconcile")
            .await
            .expect("create project");
        let art = publish_plain(&hub.test, "rec-proj", "Reconcile Art", b"body").await;

        // DB row absent from Tendril roster.
        insert_share_row(&hub.test, "shr_0000000000000099", &art.id, None, false).await;

        // Seed an orphan Tendril share absent from hub.db.
        std::fs::create_dir_all(&hub.shares_dir).expect("create shares dir");
        let store = Arc::new(StateStore::open_or_create(&hub.shares_dir).expect("open store"));
        let identity = store.load_or_generate_identity(None).expect("identity");
        let access = RosterAccess::from_store(Arc::clone(&store))
            .expect("access")
            .with_local_signer(
                identity.host_id(),
                identity.signing_key().public_key().clone(),
            );
        let router = Arc::new(InboundRouter::new());
        router.set_pair_enabled(false);
        router.set_v2_pair_enabled(false);
        let supervisor = ShareHostSupervisor::with_roster_access(
            identity,
            access,
            Arc::clone(&router),
            ShareGuestQuota::with_max_total(16),
        )
        .with_relay(ShareRelayConfig::new(hub.relay.ws_url()));
        let orphan = supervisor
            .issue_share_uri(
                IssueShareOptions::new(vec!["artifact.read:/orphan/latest".to_string()]),
                Vec::new(),
            )
            .await
            .expect("issue orphan");
        let orphan_sid = orphan.share_id;
        assert!(
            store
                .load_roster()
                .expect("pre-reconcile roster")
                .shares()
                .get(&orphan_sid)
                .is_some(),
            "seeded orphan share must be persisted before reconciliation"
        );
        supervisor.shutdown().await;
        router.close();
        drop(supervisor);
        drop(router);
        drop(store);

        hub.state
            .shares
            .start_if_active(&hub.state.db, &hub.state.data_dir)
            .await
            .expect("start_if_active runs reconciliation");

        let rows = public_shares::list_for_artifact(&hub.state.db, &art.id)
            .await
            .expect("list rows");
        let missing = rows
            .iter()
            .find(|r| r.share_id == "shr_0000000000000099")
            .expect("db row");
        assert!(
            missing.revoked_at.is_some(),
            "active DB row missing from Tendril roster must be marked revoked"
        );
        // Shut down the share host while `hub` (and its TempDir) stays alive so
        // reopening the store reads the reconciled roster rather than a fresh dir.
        hub.state.shares.shutdown().await;
        let post_store = StateStore::open_or_create(&hub.shares_dir).expect("reopen store");
        assert!(
            post_store.roster_stamp().expect("roster stamp").is_some(),
            "reconciled Tendril roster must still exist on disk"
        );
        let post_roster = post_store
            .load_roster()
            .expect("load post-reconcile roster");
        assert!(
            post_roster.shares().get(&orphan_sid).is_none(),
            "orphan Tendril share missing from hub.db must be withdrawn from the persisted roster"
        );
        drop(post_store);
        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_rest_ttl_revoke_all_and_kick_scoping() {
        let hub = ShareHub::new("ps-e2e-rest").await;
        projects::create(&hub.state.db, "rest-proj", "REST")
            .await
            .expect("create project");
        let art_a = publish_plain(&hub.test, "rest-proj", "Art A", b"alpha").await;
        let art_b = publish_plain(&hub.test, "rest-proj", "Art B", b"bravo").await;

        let omitted_resp = create_share_http(&hub.state, &art_a.id, Some(json!({}))).await;
        assert_eq!(omitted_resp.status(), StatusCode::CREATED);
        let omitted = json_body(omitted_resp).await;
        assert!(
            omitted["expires_at"].as_str().is_some(),
            "omitted ttl_secs must default to 7d expiry: {omitted}"
        );
        let share_a_id = omitted["share_id"].as_str().expect("share_a_id");

        let never_resp =
            create_share_http(&hub.state, &art_b.id, Some(json!({ "ttl_secs": null }))).await;
        assert_eq!(never_resp.status(), StatusCode::CREATED);
        let never = json_body(never_resp).await;
        assert!(
            never["expires_at"].is_null(),
            "explicit ttl_secs: null must produce no expiry: {never}"
        );

        let wrong_art_kick = call_app(
            &hub.state,
            request(
                "DELETE",
                &format!(
                    "/api/v1/artifacts/{}/public-shares/{share_a_id}/devices/dev_0000000000000001",
                    art_b.id
                ),
                Some(BEARER),
                None,
            ),
        )
        .await;
        assert_eq!(wrong_art_kick.status(), StatusCode::NOT_FOUND);

        let revoke_all = call_app(
            &hub.state,
            request("DELETE", "/api/v1/public-shares", Some(BEARER), None),
        )
        .await;
        assert_eq!(revoke_all.status(), StatusCode::OK);
        assert_eq!(json_body(revoke_all).await["revoked"], 2);
        assert!(
            public_shares::list_active_ids(&hub.state.db)
                .await
                .expect("active ids")
                .is_empty()
        );

        let revoked_kick = call_app(
            &hub.state,
            request(
                "DELETE",
                &format!(
                    "/api/v1/artifacts/{}/public-shares/{share_a_id}/devices/dev_0000000000000001",
                    art_a.id
                ),
                Some(BEARER),
                None,
            ),
        )
        .await;
        assert_eq!(revoked_kick.status(), StatusCode::NOT_FOUND);
        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_inbound_protocol_guards_reject_oversized_and_second_frame() {
        let hub = ShareHub::new("ps-e2e-proto").await;
        projects::create(&hub.state.db, "proto-proj", "Proto")
            .await
            .expect("create project");
        let payload = vec![b'x'; 150_000];
        let art = publish_plain(&hub.test, "proto-proj", "Large Doc", &payload).await;
        let created = create_share_http(&hub.state, &art.id, Some(json!({}))).await;
        assert_eq!(created.status(), StatusCode::CREATED);
        let tendril_uri = json_body(created).await["tendril_uri"]
            .as_str()
            .expect("tendril_uri")
            .to_string();

        let visitor = EndpointIdentity::generate().expect("visitor");

        // Oversized control frame (> 512 B payload).
        let mut guest_big = connect_share(&visitor, &tendril_uri, ConnectShareOptions::default())
            .await
            .expect("connect big");
        let mut roster_big = Roster::new();
        let mut oversized = vec![TAG_CONTROL];
        oversized.extend(std::iter::repeat_n(b' ', 513));
        guest_big
            .send_data(&oversized)
            .await
            .expect("send oversized");
        match try_next_event(&mut guest_big, &mut roster_big)
            .await
            .expect("expected close event for oversized frame")
        {
            SessionEvent::Closed { code, .. } => {
                assert_eq!(code, SessionCloseCode::PROTOCOL_ERROR);
            }
            other => panic!("expected PROTOCOL_ERROR close for oversized frame, got {other:?}"),
        }

        // Second inbound frame after initial fetch.
        let mut guest_two = connect_share(&visitor, &tendril_uri, ConnectShareOptions::default())
            .await
            .expect("connect two");
        let mut roster_two = Roster::new();
        let req = fetch_frame(None);
        guest_two.send_data(&req).await.expect("send first fetch");
        guest_two.send_data(&req).await.expect("send second fetch");
        let mut saw_protocol_error = false;
        for _ in 0..32 {
            match try_next_event(&mut guest_two, &mut roster_two)
                .await
                .expect("expected event on second-frame session")
            {
                SessionEvent::Closed { code, .. } => {
                    assert_eq!(code, SessionCloseCode::PROTOCOL_ERROR);
                    saw_protocol_error = true;
                    break;
                }
                SessionEvent::AppData(_) => continue,
                _ => continue,
            }
        }
        assert!(
            saw_protocol_error,
            "expected PROTOCOL_ERROR close on second frame"
        );
        hub.stop().await;
    }

    #[tokio::test]
    async fn confirmed_phone_can_preflight_create_list_kick_and_revoke_public_shares() {
        let hub = ShareHub::new("ps-e2e-phone").await;
        projects::create(&hub.state.db, "phone-proj", "Phone Project")
            .await
            .expect("create project");
        let art = publish_plain(&hub.test, "phone-proj", "Phone Doc", b"shared from phone").await;
        let now = agent_hub::store::now_rfc3339();
        hub.state
            .db
            .connect()
            .expect("connect")
            .execute(
                "INSERT INTO devices(id, name, kind, state, check_string, paired_at, confirmed_at, wire)
                 VALUES ('dev_0000000000000099', 'Pixel 9', 'android', 'active', NULL, ?1, ?1, 2)",
                vec![DbValue::Text(now)],
            )
            .await
            .expect("insert active phone");

        let phone_req = |method: &str, path: &str, body: Option<Value>| {
            let mut req = request(method, path, None, body);
            req.headers_mut()
                .insert(header::HOST, "hub".parse().expect("host"));
            req.extensions_mut().insert(PhoneCaller {
                device_id: "dev_0000000000000099".to_string(),
            });
            req
        };

        let preflight_resp = phone_router(hub.state.clone())
            .oneshot(phone_req(
                "GET",
                &format!("/api/v1/artifacts/{}/public-shares/preflight", art.id),
                None,
            ))
            .await
            .expect("preflight");
        assert_eq!(preflight_resp.status(), StatusCode::OK);
        let preflight = json_body(preflight_resp).await;
        assert_eq!(preflight["eligible"], true);

        let create_resp = phone_router(hub.state.clone())
            .oneshot(phone_req(
                "POST",
                &format!("/api/v1/artifacts/{}/public-shares", art.id),
                Some(json!({ "audience": "claim", "max_devices": 2, "label": "from phone" })),
            ))
            .await
            .expect("create");
        assert_eq!(create_resp.status(), StatusCode::CREATED);
        let created = json_body(create_resp).await;
        let share_id = created["share_id"].as_str().expect("share_id").to_string();
        let tendril_uri = created["tendril_uri"]
            .as_str()
            .expect("tendril_uri")
            .to_string();
        assert!(created["url"].as_str().is_some());
        assert!(created["qr"]["size"].as_u64().is_some());

        let visitor = EndpointIdentity::generate().expect("visitor");
        let (meta, data, close) = fetch_artifact(&visitor, &tendril_uri, None)
            .await
            .expect("fetch via visitor");
        assert!(close.is_none());
        assert_eq!(meta["op"], "meta");
        assert_eq!(data, b"shared from phone");

        let list_resp = phone_router(hub.state.clone())
            .oneshot(phone_req("GET", "/api/v1/public-shares", None))
            .await
            .expect("list all");
        assert_eq!(list_resp.status(), StatusCode::OK);
        let listed = json_body(list_resp).await;
        let shares = listed["shares"].as_array().expect("shares");
        let row = shares
            .iter()
            .find(|s| s["share_id"] == share_id)
            .expect("created share present");
        let devices = row["claimed_devices"].as_array().expect("claimed_devices");
        assert_eq!(devices.len(), 1);
        let claimed_id = devices[0]["device_id"].as_str().expect("device_id");

        let kick_resp = phone_router(hub.state.clone())
            .oneshot(phone_req(
                "DELETE",
                &format!(
                    "/api/v1/artifacts/{}/public-shares/{share_id}/devices/{claimed_id}",
                    art.id
                ),
                None,
            ))
            .await
            .expect("kick");
        assert_eq!(kick_resp.status(), StatusCode::NO_CONTENT);

        let revoke_resp = phone_router(hub.state.clone())
            .oneshot(phone_req(
                "DELETE",
                &format!("/api/v1/artifacts/{}/public-shares/{share_id}", art.id),
                None,
            ))
            .await
            .expect("revoke");
        assert_eq!(revoke_resp.status(), StatusCode::NO_CONTENT);

        // Hub `/s/{token}` link minting remains refused on phones.
        let hub_link_resp = phone_router(hub.state.clone())
            .oneshot(phone_req(
                "POST",
                &format!("/api/v1/artifacts/{}/share", art.id),
                None,
            ))
            .await
            .expect("hub link");
        assert_eq!(hub_link_resp.status(), StatusCode::FORBIDDEN);
        assert_eq!(
            problem_body(hub_link_resp).await["details"]["reason"],
            "operator_only"
        );

        hub.stop().await;
    }

    #[tokio::test]
    async fn e2e_slow_reader_drains_beyond_brief_close_wait() {
        let hub = ShareHub::new("ps-e2e-slow-drain").await;
        projects::create(&hub.state.db, "slow-proj", "Slow")
            .await
            .expect("create project");
        let payload: Vec<u8> = (0..(256 * 1024)).map(|i| (i % 251) as u8).collect();
        let expected_sha = sha256_hex(&payload);
        let art = publish_plain(&hub.test, "slow-proj", "Slow Drain Doc", &payload).await;

        let created = create_share_http(&hub.state, &art.id, Some(json!({}))).await;
        assert_eq!(created.status(), StatusCode::CREATED);
        let tendril_uri = json_body(created).await["tendril_uri"]
            .as_str()
            .expect("tendril_uri")
            .to_string();

        let visitor = EndpointIdentity::generate().expect("visitor");
        let mut guest = connect_share(&visitor, &tendril_uri, ConnectShareOptions::default())
            .await
            .expect("connect share");
        let mut roster = Roster::new();
        guest
            .send_data(&fetch_frame(None))
            .await
            .expect("send fetch");

        let first = match try_next_event(&mut guest, &mut roster)
            .await
            .expect("meta event")
        {
            SessionEvent::AppData(frame) => frame,
            other => panic!("expected meta AppData frame, got {other:?}"),
        };
        assert_eq!(first[0], TAG_CONTROL);
        let meta: Value = serde_json::from_slice(&first[1..]).expect("meta json");
        assert_eq!(meta["op"], "meta");
        let expected_chunks = meta["chunks"].as_u64().expect("chunks") as usize;
        let expected_len = meta["size_bytes"].as_u64().expect("size_bytes") as usize;
        assert_eq!(expected_len, payload.len());
        assert_eq!(meta["sha256"].as_str(), Some(expected_sha.as_str()));

        let mut data = Vec::with_capacity(expected_len);
        let mut seq = 0u32;
        loop {
            match try_next_event(&mut guest, &mut roster)
                .await
                .expect("transfer event")
            {
                SessionEvent::AppData(frame) => match frame[0] {
                    TAG_CHUNK => {
                        let got_seq = u32::from_be_bytes([frame[1], frame[2], frame[3], frame[4]]);
                        assert_eq!(got_seq, seq, "chunk sequence order");
                        seq += 1;
                        data.extend_from_slice(&frame[5..]);
                    }
                    TAG_DONE => {
                        assert_eq!(seq as usize, expected_chunks);
                        assert_eq!(data.len(), expected_len);
                        assert_eq!(data, payload);
                        assert_eq!(sha256_hex(&data), expected_sha);
                        break;
                    }
                    other => panic!("unexpected frame tag {other}"),
                },
                SessionEvent::Closed { code, reason } => {
                    panic!("closed mid-transfer {code}: {reason}");
                }
                _ => {}
            }
        }

        // Wait past the 5 s brief close wait without sending CLOSE(1000).
        tokio::time::sleep(Duration::from_secs(6)).await;
        let premature = tokio::time::timeout(
            Duration::from_millis(250),
            guest.next_event_now(&mut roster),
        )
        .await;
        assert!(
            premature.is_err(),
            "host must not close the session after brief wait following TAG_DONE, got {premature:?}"
        );

        guest
            .send_close(SessionCloseCode::NORMAL, "done")
            .await
            .expect("send clean close");
        hub.stop().await;
    }
}
