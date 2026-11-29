//! Linked asks: a question or an approval that names the earlier ask it
//! follows from, stored one level deep and shown on the inbox item.

use agent_hub::limits::InboxCaps;
use agent_hub::mcp::http_router;
use agent_hub::store::events::{self, NewEvent};
use agent_hub::store::questions::{self, NewQuestion};
use agent_hub::store::{identity, inbox, projects};
use axum::Router;
use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use serde_json::{Value, json};
use tower::ServiceExt;

mod common;

use common::http::text_body as text;
use common::stdio::PROTOCOL_VERSION;

const PROJECT: &str = "shop-api";

/// One MCP connection to an in-process hub.
struct Mcp {
    app: Router,
    bearer: String,
    session: Option<String>,
    next: u64,
}

impl Mcp {
    async fn send(&self, body: Value) -> axum::response::Response {
        let mut builder = Request::builder()
            .uri("/mcp")
            .method("POST")
            .header(header::HOST, "127.0.0.1")
            .header(header::CONTENT_TYPE, "application/json")
            .header(header::ACCEPT, "application/json, text/event-stream")
            .header(header::AUTHORIZATION, format!("Bearer {}", self.bearer));
        if let Some(session) = &self.session {
            builder = builder.header("mcp-session-id", session);
        }
        self.app
            .clone()
            .oneshot(
                builder
                    .body(Body::from(body.to_string()))
                    .expect("build request"),
            )
            .await
            .expect("request")
    }

    async fn connect(app: &Router, bearer: &str) -> Self {
        let mut mcp = Self {
            app: app.clone(),
            bearer: bearer.to_string(),
            session: None,
            next: 0,
        };
        let response = mcp
            .send(json!({
                "jsonrpc": "2.0",
                "id": 0,
                "method": "initialize",
                "params": {
                    "protocolVersion": PROTOCOL_VERSION,
                    "capabilities": {},
                    "clientInfo": {"name": "claude-code", "version": "0.0.0"},
                },
            }))
            .await;
        assert_eq!(response.status(), StatusCode::OK, "the session opens");
        mcp.session = response
            .headers()
            .get("mcp-session-id")
            .and_then(|value| value.to_str().ok())
            .map(str::to_string);
        let _ = text(response).await;
        mcp.send(json!({"jsonrpc": "2.0", "method": "notifications/initialized"}))
            .await;
        mcp
    }

    /// Call a tool and return its JSON-RPC message.
    async fn call(&mut self, name: &str, arguments: Value) -> Value {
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
        let body = text(response).await;
        body.lines()
            .filter_map(|line| line.strip_prefix("data:"))
            .filter_map(|data| serde_json::from_str::<Value>(data.trim()).ok())
            .find(|message| message["id"] == id)
            .or_else(|| serde_json::from_str::<Value>(&body).ok())
            .unwrap_or_else(|| panic!("no answer to {name}: {body}"))
    }

    async fn ok(&mut self, name: &str, arguments: Value) -> Value {
        let message = self.call(name, arguments).await;
        message
            .pointer("/result/structuredContent")
            .cloned()
            .unwrap_or_else(|| panic!("{name} did not succeed: {message}"))
    }

    /// The error code a refused call carries.
    async fn refused(&mut self, name: &str, arguments: Value) -> String {
        let message = self.call(name, arguments).await;
        message
            .pointer("/error/data/error/code")
            .and_then(Value::as_str)
            .unwrap_or_else(|| panic!("{name} was not refused: {message}"))
            .to_string()
    }
}

struct Hub {
    state: common::state::TestState,
    agent: Mcp,
}

async fn hub(tag: &str) -> Hub {
    let state = common::state::open(tag).await;
    projects::create(&state.db, PROJECT, "Shop API")
        .await
        .expect("create project");
    projects::create(&state.db, "other", "Other")
        .await
        .expect("create project");
    identity::create_member(&state.db, "laptop", "laptop")
        .await
        .expect("create member");
    let token = identity::issue_member_token(&state.db, "laptop")
        .await
        .expect("issue a token")
        .0
        .token;
    let app = http_router((*state).clone());
    let agent = Mcp::connect(&app, &token).await;
    Hub { state, agent }
}

impl Hub {
    async fn ask(&mut self, subject: &str, parent: Option<&str>) -> String {
        let mut arguments = json!({"project_id": PROJECT, "subject": subject});
        if let Some(parent) = parent {
            arguments["parent_id"] = json!(parent);
        }
        self.agent.ok("question_post", arguments).await["question_id"]
            .as_str()
            .expect("question id")
            .to_string()
    }

    async fn answer(&self, id: &str, body: &str) {
        questions::answer(
            &self.state.db,
            0,
            &common::seed::writer("human"),
            id,
            body,
            None,
        )
        .await
        .expect("answer");
    }

    async fn item(&self, id: &str) -> Value {
        serde_json::to_value(
            inbox::get(&self.state.db, id)
                .await
                .expect("get")
                .expect("item"),
        )
        .expect("item json")
    }
}

#[tokio::test]
async fn a_linked_question_names_the_ask_it_follows_from() {
    let mut hub = hub("linked-question").await;
    let first = hub.ask("Cut 1.4 today?", None).await;
    hub.answer(&first, "Cut it").await;

    let linked = hub.ask("Cut without #89?", Some(&first)).await;

    let item = hub.item(&linked).await;
    assert_eq!(item["status"], "action", "a linked ask waits on the owner");
    assert_eq!(
        item["parent"],
        json!({"event_id": first, "summary": "Cut 1.4 today?"})
    );
    let event = events::get(&hub.state.db, &linked)
        .await
        .expect("get")
        .expect("event");
    assert_eq!(
        event.thread_id.as_deref(),
        Some(linked.as_str()),
        "a linked ask still roots its own thread"
    );
    assert!(
        hub.item(&first).await.get("parent").is_none(),
        "the first ask names no parent"
    );

    let read = hub
        .agent
        .ok(
            "inbox_read",
            json!({"project_id": PROJECT, "status": "action"}),
        )
        .await;
    let listed = read["items"]
        .as_array()
        .expect("items")
        .iter()
        .find(|item| item["event_id"] == linked.as_str())
        .cloned()
        .expect("the linked ask is listed");
    assert_eq!(listed["parent"]["event_id"], first.as_str());
}

#[tokio::test]
async fn a_link_to_a_linked_ask_is_stored_against_the_first_ask() {
    let mut hub = hub("linked-one-level").await;
    let first = hub.ask("Cut 1.4 today?", None).await;
    hub.answer(&first, "Cut it").await;
    let second = hub.ask("Cut without #89?", Some(&first)).await;
    hub.answer(&second, "yes").await;

    let third = hub.ask("Tag it now?", Some(&second)).await;

    assert_eq!(hub.item(&third).await["parent"]["event_id"], first.as_str());
}

#[tokio::test]
async fn a_link_to_an_approval_inside_a_thread_is_stored_against_that_thread() {
    let mut hub = hub("linked-in-thread").await;
    let first = hub.ask("Cut 1.4 today?", None).await;
    let inside = hub
        .agent
        .ok(
            "signal_append",
            json!({
                "project_id": PROJECT,
                "kind": "approval",
                "summary": "Push the 1.4 tag",
                "thread_id": first,
            }),
        )
        .await["event_id"]
        .as_str()
        .expect("event id")
        .to_string();
    hub.answer(&first, "Cut it").await;

    let linked = hub.ask("Tag it now?", Some(&inside)).await;

    assert_eq!(
        hub.item(&linked).await["parent"]["event_id"],
        first.as_str()
    );
}

#[tokio::test]
async fn an_approval_takes_parent_id_through_signal_append() {
    let mut hub = hub("linked-approval").await;
    let first = hub.ask("Cut 1.4 today?", None).await;
    hub.answer(&first, "Cut it").await;

    let approval = hub
        .agent
        .ok(
            "signal_append",
            json!({
                "project_id": PROJECT,
                "kind": "approval",
                "summary": "Push the 1.4 tag",
                "parent_id": first,
            }),
        )
        .await["event_id"]
        .as_str()
        .expect("event id")
        .to_string();

    let item = hub.item(&approval).await;
    assert_eq!(item["kind"], "approval");
    assert_eq!(item["parent"]["event_id"], first.as_str());
}

#[tokio::test]
async fn parent_id_must_name_a_question_or_an_approval_in_the_project() {
    let mut hub = hub("linked-refusals").await;
    let first = hub.ask("Cut 1.4 today?", None).await;
    let signal = hub
        .agent
        .ok(
            "signal_append",
            json!({"project_id": PROJECT, "kind": "signal", "summary": "built"}),
        )
        .await["event_id"]
        .as_str()
        .expect("event id")
        .to_string();
    let elsewhere = hub
        .agent
        .ok(
            "question_post",
            json!({"project_id": "other", "subject": "Elsewhere?"}),
        )
        .await["question_id"]
        .as_str()
        .expect("question id")
        .to_string();

    let ask = |parent: &str| json!({"project_id": PROJECT, "subject": "x", "parent_id": parent});
    assert_eq!(
        hub.agent.refused("question_post", ask("01NOSUCH")).await,
        "not_found"
    );
    assert_eq!(
        hub.agent.refused("question_post", ask(&elsewhere)).await,
        "not_found",
        "a parent in another project is not this project's"
    );
    assert_eq!(
        hub.agent.refused("question_post", ask(&signal)).await,
        "invalid_argument"
    );
    for kind in ["signal", "finished", "idea"] {
        assert_eq!(
            hub.agent
                .refused(
                    "signal_append",
                    json!({
                        "project_id": PROJECT,
                        "kind": kind,
                        "summary": "x",
                        "parent_id": first,
                    }),
                )
                .await,
            "invalid_argument",
            "a {kind} names thread_id, not parent_id"
        );
    }
    assert_eq!(
        hub.agent
            .refused(
                "signal_append",
                json!({
                    "project_id": PROJECT,
                    "kind": "approval",
                    "summary": "x",
                    "parent_id": first,
                    "thread_id": first,
                }),
            )
            .await,
        "invalid_argument",
        "an ask names parent_id or thread_id, not both"
    );
}

#[tokio::test]
async fn the_open_ask_caps_apply_to_a_linked_ask() {
    let db = common::store::fresh("linked-caps").await;
    projects::create(&db, PROJECT, "Shop API")
        .await
        .expect("create project");
    let writer = common::seed::writer("agent-one");
    let question = |subject: &'static str, parent: Option<&'static str>| NewQuestion {
        writer: &writer,
        project_id: PROJECT,
        subject,
        body: None,
        context: None,
        options: None,
        idempotency_key: None,
        session_id: None,
        deadline: None,
        parent_id: parent,
    };
    let caps = InboxCaps {
        per_actor: 1,
        per_project: 0,
    };
    let first = questions::post(&db, &caps, 0, question("Cut 1.4 today?", None))
        .await
        .expect("first ask");
    let first: &'static str = Box::leak(first.into_boxed_str());

    let refused = questions::post(&db, &caps, 0, question("Cut without #89?", Some(first)))
        .await
        .expect_err("the agent already holds its one open ask");
    assert!(
        matches!(refused, agent_hub::error::Error::RateLimited(_)),
        "{refused:?}"
    );
}

#[tokio::test]
async fn a_parent_no_longer_held_reads_without_a_summary() {
    let db = common::store::fresh("linked-gone").await;
    projects::create(&db, PROJECT, "Shop API")
        .await
        .expect("create project");
    let first = events::append(
        &db,
        0,
        &common::seed::writer("agent-one"),
        None,
        NewEvent {
            project_id: PROJECT.to_string(),
            kind: "question".to_string(),
            summary: "Cut 1.4 today?".to_string(),
            payload: None,
            needs_action: true,
            thread_id: None,
            session_id: None,
        },
    )
    .await
    .expect("ask");
    let linked = questions::post(
        &db,
        &InboxCaps::disabled(),
        0,
        NewQuestion {
            writer: &common::seed::writer("agent-one"),
            project_id: PROJECT,
            subject: "Cut without #89?",
            body: None,
            context: None,
            options: None,
            idempotency_key: None,
            session_id: None,
            deadline: None,
            parent_id: Some(&first),
        },
    )
    .await
    .expect("linked ask");
    let conn = db.connect().expect("connect");
    conn.execute(
        "DELETE FROM events WHERE id = ?1",
        vec![turso::Value::Text(first.clone())],
    )
    .await
    .expect("drop the parent");

    let item = inbox::get(&db, &linked).await.expect("get").expect("item");
    let parent = item.parent.expect("the link is kept");
    assert_eq!(parent.event_id, first);
    assert_eq!(parent.summary, None);
}

#[tokio::test]
async fn a_third_agent_message_on_an_ask_is_refused_as_rate_limited() {
    let mut hub = hub("linked-run").await;
    let first = hub.ask("Cut 1.4 today?", None).await;
    hub.answer(&first, "Cut it").await;
    let reply = |summary: &str| {
        json!({
            "project_id": PROJECT,
            "kind": "signal",
            "summary": summary,
            "thread_id": first,
        })
    };
    hub.agent
        .ok("signal_append", reply("holding, #88 lands about 2h"))
        .await;
    hub.ask("Cut without #89?", Some(&first)).await;

    assert_eq!(
        hub.agent
            .refused("signal_append", reply("still holding"))
            .await,
        "rate_limited"
    );
}
