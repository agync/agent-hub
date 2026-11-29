//! A follow-up reaches the agent on the ask it already knows: the trailer, a
//! wait, an inbox read and the brief bring the same id back once more, an
//! ended session receives it when it resumes, and the owner sees when it was
//! handed over.

use agent_hub::mcp::http_router;
use agent_hub::store::{identity, inbox, projects, questions};
use axum::Router;
use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use serde_json::{Value, json};
use tower::ServiceExt;

mod common;

use common::http::text_body as text;
use common::stdio::PROTOCOL_VERSION;

/// One MCP connection to an in-process hub.
struct Mcp {
    app: Router,
    bearer: String,
    session: Option<String>,
    next: u64,
}

impl Mcp {
    fn builder(&self) -> axum::http::request::Builder {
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
        builder
    }

    async fn send(&self, body: Value) -> axum::response::Response {
        self.app
            .clone()
            .oneshot(
                self.builder()
                    .body(Body::from(body.to_string()))
                    .expect("build request"),
            )
            .await
            .expect("request")
    }

    async fn connect(app: &Router, bearer: &str, client_name: &str) -> Self {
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
                    "clientInfo": {"name": client_name, "version": "0.0.0"},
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

    /// Call a tool that must succeed and return its structured result.
    async fn ok(&mut self, name: &str, arguments: Value) -> Value {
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
        let message = body
            .lines()
            .filter_map(|line| line.strip_prefix("data:"))
            .filter_map(|data| serde_json::from_str::<Value>(data.trim()).ok())
            .find(|message| message["id"] == id)
            .or_else(|| serde_json::from_str::<Value>(&body).ok())
            .unwrap_or_else(|| panic!("no answer to {name}: {body}"));
        message
            .pointer("/result/structuredContent")
            .cloned()
            .unwrap_or_else(|| panic!("{name} did not succeed: {message}"))
    }
}

const PROJECT: &str = "shop-api";
const ASK: &str = "Which port should the dev server bind?";
const STEER: &str = "Use 9090 instead. 8080 is taken by the hub on this box.";

fn session() -> Value {
    json!({"project_id": PROJECT, "name": "feat-payments"})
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
    identity::create_member(&state.db, "laptop", "laptop")
        .await
        .expect("create member");
    let token = identity::issue_member_token(&state.db, "laptop")
        .await
        .expect("issue a token")
        .0
        .token;
    let app = http_router((*state).clone());
    let agent = Mcp::connect(&app, &token, "claude-code").await;
    Hub { state, agent }
}

impl Hub {
    async fn ask(&mut self, subject: &str) -> String {
        self.agent
            .ok(
                "question_post",
                json!({"project_id": PROJECT, "subject": subject, "session": session()}),
            )
            .await["question_id"]
            .as_str()
            .expect("question id")
            .to_string()
    }

    async fn answer(&self, id: &str, body: &str) -> String {
        questions::answer(
            &self.state.db,
            0,
            &common::seed::writer("human"),
            id,
            body,
            None,
        )
        .await
        .expect("answer")
    }

    async fn follow_up(&self, id: &str, body: &str) -> String {
        questions::follow_up(
            &self.state.db,
            0,
            &common::seed::writer("human"),
            id,
            body,
            None,
        )
        .await
        .expect("follow up")
    }

    async fn drain(&mut self) -> Vec<Value> {
        self.agent
            .ok(
                "notify_wait",
                json!({"wait_seconds": 0, "session": session()}),
            )
            .await["notifications"]["pending"]
            .as_array()
            .cloned()
            .unwrap_or_default()
    }

    /// The ask as the owner sees it.
    async fn item(&self, id: &str) -> Value {
        serde_json::to_value(
            inbox::get(&self.state.db, id)
                .await
                .expect("get")
                .expect("item"),
        )
        .expect("item as json")
    }
}

#[tokio::test]
async fn a_follow_up_comes_back_on_the_ask_once_with_the_owner_words_in_the_title() {
    let mut hub = hub("follow-up-trailer").await;
    let id = hub.ask(ASK).await;
    hub.answer(&id, "8080 (recommended)").await;
    let first = hub.drain().await;
    assert_eq!(first.len(), 1);
    assert_eq!(first[0]["kind"], "question_answered");

    let follow = hub.follow_up(&id, STEER).await;
    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["source"], "attention");
    assert_eq!(pending[0]["kind"], "follow_up");
    assert_eq!(pending[0]["id"], id.as_str(), "the ask's own id");
    assert_eq!(pending[0]["project_id"], PROJECT);
    assert_eq!(pending[0]["direct"], true);
    assert_eq!(
        pending[0]["title"],
        format!("follow-up on \"{ASK}\": {STEER}")
    );
    let item = hub.item(&id).await;
    assert_eq!(pending[0]["at"], item["follow_ups"][0]["at"]);
    assert_eq!(item["follow_ups"][0]["event_id"], follow.as_str());

    assert!(hub.drain().await.is_empty(), "delivered once");
}

#[tokio::test]
async fn an_answer_and_a_follow_up_not_yet_seen_arrive_as_one_line() {
    let mut hub = hub("follow-up-one-line").await;
    let id = hub.ask(ASK).await;
    hub.answer(&id, "8080").await;
    hub.follow_up(&id, "wait").await;
    hub.follow_up(&id, STEER).await;
    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["kind"], "follow_up");
    assert_eq!(
        pending[0]["title"],
        format!("follow-up on \"{ASK}\": {STEER}"),
        "the newest wins"
    );
}

#[tokio::test]
async fn a_follow_up_on_a_decision_says_how_it_was_decided() {
    let mut hub = hub("follow-up-decision").await;
    let id = hub
        .agent
        .ok(
            "signal_append",
            json!({
                "project_id": PROJECT,
                "kind": "approval",
                "summary": "Run the migration on staging?",
                "session": session(),
            }),
        )
        .await["event_id"]
        .as_str()
        .expect("event id")
        .to_string();
    questions::decide(
        &hub.state.db,
        0,
        &common::seed::writer("human"),
        &id,
        true,
        None,
        None,
    )
    .await
    .expect("decide");
    hub.drain().await;
    hub.follow_up(&id, "Staging only. Take a snapshot first.")
        .await;
    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["kind"], "follow_up");
    assert_eq!(
        pending[0]["title"],
        "follow-up on approved \"Run the migration on staging?\": Staging only. Take a snapshot first."
    );
}

#[tokio::test]
async fn the_item_lists_follow_ups_oldest_first_and_says_when_each_was_handed_over() {
    let mut hub = hub("follow-up-delivered").await;
    let id = hub.ask(ASK).await;
    hub.answer(&id, "8080").await;
    let older = hub.follow_up(&id, "wait").await;
    let newer = hub.follow_up(&id, STEER).await;

    let item = hub.item(&id).await;
    let follow_ups = item["follow_ups"].as_array().expect("follow_ups");
    assert_eq!(follow_ups.len(), 2);
    assert_eq!(follow_ups[0]["event_id"], older.as_str());
    assert_eq!(follow_ups[1]["event_id"], newer.as_str());
    assert_eq!(follow_ups[1]["body"], STEER);
    assert_eq!(follow_ups[1]["actor"], "human");
    assert!(
        follow_ups.iter().all(|f| f.get("delivered_at").is_none()),
        "nothing is delivered before the agent is given it: {item}"
    );
    assert_eq!(item["answer"]["body"], "8080", "the answer stays");

    hub.drain().await;
    let item = hub.item(&id).await;
    for follow_up in item["follow_ups"].as_array().expect("follow_ups") {
        assert!(
            follow_up["delivered_at"].as_str().is_some(),
            "delivered once the cursor passed it: {item}"
        );
    }
}

#[tokio::test]
async fn inbox_read_and_inbox_wait_return_the_ask_again_after_a_follow_up() {
    let mut hub = hub("follow-up-cursor").await;
    let id = hub.ask(ASK).await;
    let answer = hub.answer(&id, "8080").await;

    let read = hub
        .agent
        .ok("inbox_read", json!({"status": "resolved", "since": answer}))
        .await;
    assert!(read["items"].as_array().expect("items").is_empty());

    let follow = hub.follow_up(&id, STEER).await;
    let read = hub
        .agent
        .ok("inbox_read", json!({"status": "resolved", "since": answer}))
        .await;
    let items = read["items"].as_array().expect("items");
    assert_eq!(items.len(), 1, "{read}");
    assert_eq!(items[0]["event_id"], id.as_str());
    assert_eq!(items[0]["follow_ups"][0]["body"], STEER);
    assert_eq!(read["next_since"], follow.as_str());

    let waited = hub
        .agent
        .ok("inbox_wait", json!({"since": answer, "wait_seconds": 0}))
        .await;
    assert_eq!(waited["items"][0]["event_id"], id.as_str(), "{waited}");
    assert_eq!(waited["next_since"], follow.as_str());
    let again = hub
        .agent
        .ok("inbox_wait", json!({"since": follow, "wait_seconds": 0}))
        .await;
    assert!(again["items"].as_array().expect("items").is_empty());
}

#[tokio::test]
async fn an_ended_session_receives_the_follow_up_when_it_resumes() {
    let mut hub = hub("follow-up-resume").await;
    let id = hub.ask(ASK).await;
    hub.answer(&id, "8080").await;
    hub.drain().await;
    hub.agent
        .ok("session_end", json!({"session": session()}))
        .await;

    hub.follow_up(&id, STEER).await;
    let item = hub.item(&id).await;
    assert!(item["follow_ups"][0].get("delivered_at").is_none());

    let started = hub
        .agent
        .ok(
            "session_start",
            json!({"project_id": PROJECT, "session_name": "feat-payments"}),
        )
        .await;
    let pending = started["notifications"]["pending"]
        .as_array()
        .cloned()
        .unwrap_or_default();
    assert_eq!(pending.len(), 1, "{started}");
    assert_eq!(pending[0]["kind"], "follow_up");
    assert_eq!(pending[0]["id"], id.as_str());
    let item = hub.item(&id).await;
    assert!(item["follow_ups"][0]["delivered_at"].as_str().is_some());
}

#[tokio::test]
async fn the_brief_lists_a_follow_up_beside_the_answer() {
    let mut hub = hub("follow-up-brief").await;
    let id = hub.ask(ASK).await;
    hub.answer(&id, "8080").await;
    let follow = hub.follow_up(&id, STEER).await;

    let brief = hub
        .agent
        .ok("session_brief", json!({"project_id": PROJECT}))
        .await;
    let answers = brief["answers"]["items"].as_array().expect("answers");
    let newest = &answers[0];
    assert_eq!(newest["id"], id.as_str(), "{brief}");
    assert_eq!(newest["answer_id"], follow.as_str());
    assert_eq!(newest["outcome"], "followed_up");
    assert_eq!(newest["text"], STEER);
    assert_eq!(answers[1]["outcome"], "answered");
}

#[tokio::test]
async fn an_agent_may_subscribe_to_follow_ups() {
    let mut hub = hub("follow-up-subscribe").await;
    let made = hub
        .agent
        .ok(
            "notify_subscribe",
            json!({"kinds": "follow_up", "project_id": PROJECT}),
        )
        .await;
    assert!(made["subscription_id"].as_str().is_some(), "{made}");
}

#[tokio::test]
async fn a_long_ask_is_cut_in_the_line_so_the_owner_words_survive() {
    let mut hub = hub("follow-up-long-ask").await;
    let long = format!(
        "{} which port?",
        "Given everything in the release notes, ".repeat(3)
    );
    let id = hub.ask(&long).await;
    hub.answer(&id, "8080").await;
    hub.drain().await;
    hub.follow_up(&id, STEER).await;
    let pending = hub.drain().await;
    let title = pending[0]["title"].as_str().expect("title");
    assert!(!title.contains(&long), "{title}");
    assert!(title.ends_with(&format!("...\": {STEER}")), "{title}");
    let quoted = title
        .strip_prefix("follow-up on \"")
        .and_then(|rest| rest.split("\": ").next())
        .expect("quoted ask");
    assert_eq!(quoted.chars().count(), 60, "{title}");
}

#[tokio::test]
async fn a_follow_up_on_an_expired_question_says_it_expired() {
    let mut hub = hub("follow-up-expired").await;
    let id = hub
        .agent
        .ok(
            "question_post",
            json!({
                "project_id": PROJECT,
                "subject": ASK,
                "expires_in_seconds": 60,
                "session": session(),
            }),
        )
        .await["question_id"]
        .as_str()
        .expect("question id")
        .to_string();
    questions::expire_due(
        &hub.state.db,
        time::OffsetDateTime::now_utc() + time::Duration::seconds(120),
    )
    .await
    .expect("expire");
    hub.drain().await;
    hub.follow_up(&id, "Ask again tomorrow.").await;
    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["expired"], true);
    assert_eq!(
        pending[0]["title"],
        format!("follow-up on expired \"{ASK}\": Ask again tomorrow.")
    );
}
