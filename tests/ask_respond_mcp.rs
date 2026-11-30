//! An agent answers a nudge in place with `ask_respond`, hears of one on its
//! trailer and its waits, and finds a pending one again when it resumes.

use std::time::{Duration, Instant};

use agent_hub::mcp::http_router;
use agent_hub::store::{identity, inbox, projects, questions};
use axum::Router;
use axum::body::Body;
use axum::http::{Request, StatusCode, header};
use serde_json::{Value, json};
use tower::ServiceExt;

mod common;

use common::http::{request, text_body as text};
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

    /// The JSON-RPC message that answers one tool call.
    async fn raw(&mut self, name: &str, arguments: Value) -> Value {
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

    /// Call a tool that must succeed and return its structured result.
    async fn ok(&mut self, name: &str, arguments: Value) -> Value {
        let message = self.raw(name, arguments).await;
        assert_ne!(
            message.pointer("/result/isError"),
            Some(&json!(true)),
            "{name} failed: {message}"
        );
        message
            .pointer("/result/structuredContent")
            .cloned()
            .unwrap_or_else(|| panic!("{name} did not succeed: {message}"))
    }

    /// Call a tool that must be refused and return the hub's error object.
    async fn refused(&mut self, name: &str, arguments: Value) -> Value {
        let message = self.raw(name, arguments).await;
        message
            .pointer("/error/data/error")
            .cloned()
            .unwrap_or_else(|| panic!("{name} was not refused: {message}"))
    }
}

const PROJECT: &str = "shop-api";
const ASK: &str = "Provider profiles 015: model Go's Use balance fallback?";

fn session() -> Value {
    json!({"project_id": PROJECT, "name": "feat-payments"})
}

struct Hub {
    state: common::state::TestState,
    app: Router,
    token: String,
    agent: Mcp,
}

async fn member(state: &common::state::TestState, id: &str) -> String {
    identity::create_member(&state.db, id, id)
        .await
        .expect("create member");
    identity::issue_member_token(&state.db, id)
        .await
        .expect("issue a token")
        .0
        .token
}

async fn hub(tag: &str) -> Hub {
    let state = common::state::open(tag).await;
    projects::create(&state.db, PROJECT, "Shop API")
        .await
        .expect("create project");
    let token = member(&state, "laptop").await;
    let app = http_router((*state).clone()).merge(agent_hub::http::router((*state).clone()));
    let agent = Mcp::connect(&app, &token, "claude-code").await;
    Hub {
        state,
        app,
        token,
        agent,
    }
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

    async fn approval(&mut self, summary: &str) -> String {
        self.agent
            .ok(
                "signal_append",
                json!({
                    "project_id": PROJECT,
                    "kind": "approval",
                    "summary": summary,
                    "session": session(),
                }),
            )
            .await["event_id"]
            .as_str()
            .expect("event id")
            .to_string()
    }

    async fn nudge(&self, id: &str, kind: &str, note: Option<&str>) -> String {
        questions::nudge(
            &self.state.db,
            0,
            &common::seed::writer("human"),
            id,
            kind,
            note,
            None,
        )
        .await
        .expect("nudge")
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
async fn a_context_reply_adds_to_the_ask_in_place_and_hands_it_back_to_the_human() {
    let mut hub = hub("respond-context").await;
    let id = hub.ask(ASK).await;
    let nudge = hub
        .nudge(&id, "context", Some("What does 95% mean here?"))
        .await;

    let sent = hub
        .agent
        .ok(
            "ask_respond",
            json!({
                "ask_id": id,
                "response": "context",
                "body": "95% is the share of calls the bench finished under the quota.",
                "session": session(),
            }),
        )
        .await;
    assert_eq!(sent["status"], "open", "{sent}");
    assert!(sent["event_id"].as_str().is_some(), "{sent}");
    assert!(
        sent["url"].as_str().is_some_and(|url| url.ends_with(&id)),
        "the url is the ask's: {sent}"
    );

    let item = hub.item(&id).await;
    assert_eq!(item["status"], "action", "the ask stays open");
    assert_eq!(item["waiting_on"], "human");
    assert_eq!(item["nudge"]["event_id"], nudge.as_str());
    assert_eq!(item["nudge"]["reply"]["respond"], "context");
    assert_eq!(
        item["nudge"]["reply"]["body"],
        "95% is the share of calls the bench finished under the quota."
    );
    assert_eq!(item["nudge"]["reply"]["event_id"], sent["event_id"]);
}

#[tokio::test]
async fn a_relevant_reply_needs_no_body() {
    let mut hub = hub("respond-relevant").await;
    let id = hub.ask(ASK).await;
    hub.nudge(&id, "relevance", None).await;

    let sent = hub
        .agent
        .ok(
            "ask_respond",
            json!({"ask_id": id, "response": "relevant", "session": session()}),
        )
        .await;
    assert_eq!(sent["status"], "open");

    let item = hub.item(&id).await;
    assert_eq!(item["waiting_on"], "human");
    assert_eq!(item["nudge"]["reply"]["respond"], "relevant");
    assert!(item["nudge"]["reply"]["body"].is_null());
}

#[tokio::test]
async fn a_withdraw_resolves_the_ask_with_its_reason() {
    let mut hub = hub("respond-withdraw").await;
    let id = hub.ask(ASK).await;
    hub.nudge(&id, "relevance", None).await;

    let sent = hub
        .agent
        .ok(
            "ask_respond",
            json!({
                "ask_id": id,
                "response": "withdraw",
                "body": "decided in the review, no longer needed",
                "session": session(),
            }),
        )
        .await;
    assert_eq!(sent["status"], "resolved", "{sent}");

    let item = hub.item(&id).await;
    assert_eq!(item["status"], "resolved");
    assert_eq!(item["answer"]["withdrawn"], true);
    assert_eq!(
        item["answer"]["reason"],
        "decided in the review, no longer needed"
    );
    assert!(item["answer"]["body"].is_null());
    assert!(item.get("waiting_on").is_none(), "{item}");
}

#[tokio::test]
async fn an_agent_may_reply_or_withdraw_with_no_nudge_to_answer() {
    let mut hub = hub("respond-unprompted").await;
    let asked = hub.ask(ASK).await;
    hub.agent
        .ok(
            "ask_respond",
            json!({
                "ask_id": asked,
                "response": "context",
                "body": "The bench finished 95% of calls.",
                "session": session(),
            }),
        )
        .await;
    let item = hub.item(&asked).await;
    assert_eq!(item["status"], "action");
    assert!(item.get("nudge").is_none(), "nothing was nudged: {item}");

    let other = hub.ask("Bump the Turso engine pin?").await;
    let withdrawn = hub
        .agent
        .ok(
            "ask_respond",
            json!({
                "ask_id": other,
                "response": "withdraw",
                "body": "done in a later change",
                "session": session(),
            }),
        )
        .await;
    assert_eq!(withdrawn["status"], "resolved");
}

#[tokio::test]
async fn an_approval_is_replied_to_and_withdrawn_like_a_question() {
    let mut hub = hub("respond-approval").await;
    let id = hub.approval("Run the migration on staging?").await;
    hub.nudge(&id, "context", None).await;
    hub.agent
        .ok(
            "ask_respond",
            json!({
                "ask_id": id,
                "response": "context",
                "body": "It adds one nullable column.",
                "session": session(),
            }),
        )
        .await;
    assert_eq!(hub.item(&id).await["waiting_on"], "human");

    hub.agent
        .ok(
            "ask_respond",
            json!({
                "ask_id": id,
                "response": "withdraw",
                "body": "migrated by hand",
                "session": session(),
            }),
        )
        .await;
    let item = hub.item(&id).await;
    assert_eq!(item["status"], "resolved");
    assert_eq!(item["answer"]["withdrawn"], true);
    assert!(item.get("decision").is_none(), "no decision: {item}");
}

#[tokio::test]
async fn a_reply_without_its_words_or_on_a_closed_ask_is_refused() {
    let mut hub = hub("respond-refusals").await;
    let id = hub.ask(ASK).await;

    for response in ["context", "withdraw"] {
        let refused = hub
            .agent
            .refused(
                "ask_respond",
                json!({"ask_id": id, "response": response, "session": session()}),
            )
            .await;
        assert_eq!(refused["code"], "invalid_argument", "{response}: {refused}");
    }
    let blank = hub
        .agent
        .refused(
            "ask_respond",
            json!({"ask_id": id, "response": "context", "body": "   ", "session": session()}),
        )
        .await;
    assert_eq!(blank["code"], "invalid_argument");

    let unknown = hub
        .agent
        .refused(
            "ask_respond",
            json!({"ask_id": id, "response": "later", "session": session()}),
        )
        .await;
    assert_eq!(unknown["code"], "invalid_argument");

    let missing = hub
        .agent
        .refused(
            "ask_respond",
            json!({"ask_id": "01NOSUCHASK", "response": "relevant", "session": session()}),
        )
        .await;
    assert_eq!(
        missing["code"], "forbidden",
        "an id the caller cannot see is not told apart from one it may not touch"
    );

    hub.answer(&id, "Use the balance fallback").await;
    let late = hub
        .agent
        .refused(
            "ask_respond",
            json!({"ask_id": id, "response": "relevant", "session": session()}),
        )
        .await;
    assert_eq!(late["code"], "conflict", "{late}");
    assert!(
        late["message"]
            .as_str()
            .is_some_and(|message| message.contains("already answered")),
        "it tells the agent the answer exists: {late}"
    );
}

#[tokio::test]
async fn a_reply_counts_toward_the_run_and_the_owners_nudge_resets_it() {
    let mut hub = hub("respond-run").await;
    let id = hub.ask(ASK).await;
    hub.agent
        .ok(
            "ask_respond",
            json!({"ask_id": id, "response": "relevant", "session": session()}),
        )
        .await;
    let third = hub
        .agent
        .refused(
            "ask_respond",
            json!({"ask_id": id, "response": "relevant", "session": session()}),
        )
        .await;
    assert_eq!(third["code"], "rate_limited", "{third}");

    hub.nudge(&id, "relevance", None).await;
    hub.agent
        .ok(
            "ask_respond",
            json!({"ask_id": id, "response": "relevant", "session": session()}),
        )
        .await;
}

#[tokio::test]
async fn a_retried_reply_returns_the_first_one() {
    let mut hub = hub("respond-idempotent").await;
    let id = hub.ask(ASK).await;
    hub.nudge(&id, "context", None).await;
    let args = json!({
        "ask_id": id,
        "response": "context",
        "body": "Context for the retry.",
        "idempotency_key": "reply-1",
        "session": session(),
    });
    let first = hub.agent.ok("ask_respond", args.clone()).await;
    let again = hub.agent.ok("ask_respond", args).await;
    assert_eq!(first["event_id"], again["event_id"], "{first} {again}");
}

#[tokio::test]
async fn the_trailer_tells_the_agent_of_a_nudge_once_and_the_owner_sees_when() {
    let mut hub = hub("nudge-trailer").await;
    let id = hub.ask(ASK).await;
    assert!(hub.drain().await.is_empty());

    let nudge = hub
        .nudge(&id, "context", Some("What does 95% mean here?"))
        .await;
    let item = hub.item(&id).await;
    assert!(item["nudge"].get("delivered_at").is_none() || item["nudge"]["delivered_at"].is_null());

    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["source"], "attention");
    assert_eq!(pending[0]["kind"], "ask_nudged");
    assert_eq!(pending[0]["id"], id.as_str(), "the ask's own id");
    assert_eq!(pending[0]["project_id"], PROJECT);
    assert_eq!(pending[0]["nudge"], "context");
    assert_eq!(pending[0]["direct"], true);
    assert_eq!(
        pending[0]["title"],
        format!("more context wanted on \"{ASK}\": What does 95% mean here?",)
    );
    let item = hub.item(&id).await;
    assert_eq!(pending[0]["at"], item["nudge"]["at"]);
    assert_eq!(item["nudge"]["event_id"], nudge.as_str());
    assert!(
        item["nudge"]["delivered_at"].as_str().is_some(),
        "handed over: {item}"
    );

    assert!(hub.drain().await.is_empty(), "delivered once");
}

#[tokio::test]
async fn a_relevance_nudge_reads_as_a_question_and_a_second_nudge_is_told_again() {
    let mut hub = hub("nudge-trailer-again").await;
    let id = hub.ask(ASK).await;
    hub.nudge(&id, "relevance", None).await;
    let first = hub.drain().await;
    assert_eq!(first.len(), 1);
    assert_eq!(first[0]["nudge"], "relevance");
    assert_eq!(first[0]["title"], format!("still relevant? \"{ASK}\""));

    hub.agent
        .ok(
            "ask_respond",
            json!({"ask_id": id, "response": "relevant", "session": session()}),
        )
        .await;
    hub.nudge(&id, "context", None).await;
    let second = hub.drain().await;
    assert_eq!(second.len(), 1, "{second:?}");
    assert_eq!(second[0]["nudge"], "context");
    assert_eq!(
        second[0]["title"],
        format!("more context wanted on \"{ASK}\"")
    );
}

#[tokio::test]
async fn a_nudge_the_agent_already_answered_is_not_told_and_an_answer_still_is() {
    let mut hub = hub("nudge-answered-first").await;
    let id = hub.ask(ASK).await;
    hub.nudge(&id, "relevance", None).await;
    hub.agent
        .ok(
            "ask_respond",
            json!({"ask_id": id, "response": "relevant", "session": session()}),
        )
        .await;
    assert!(
        hub.drain().await.is_empty(),
        "the reply came before the trailer"
    );

    hub.answer(&id, "Keep it").await;
    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["kind"], "question_answered");
}

#[tokio::test]
async fn a_nudge_and_an_answer_not_yet_seen_arrive_as_the_answer() {
    let mut hub = hub("nudge-then-answer").await;
    let id = hub.ask(ASK).await;
    hub.nudge(&id, "relevance", None).await;
    hub.answer(&id, "Keep it").await;
    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["kind"], "question_answered");
}

#[tokio::test]
async fn an_approval_nudge_is_told_like_a_question_nudge() {
    let mut hub = hub("nudge-approval").await;
    let id = hub.approval("Run the migration on staging?").await;
    hub.nudge(&id, "relevance", None).await;
    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["kind"], "ask_nudged");
    assert_eq!(pending[0]["id"], id.as_str());
    assert_eq!(
        pending[0]["title"],
        "still relevant? \"Run the migration on staging?\""
    );
}

#[tokio::test]
async fn inbox_read_and_a_poll_of_inbox_wait_return_the_nudged_ask() {
    let mut hub = hub("nudge-cursor").await;
    let id = hub.ask(ASK).await;
    let quiet = hub
        .agent
        .ok("inbox_wait", json!({"since": id, "wait_seconds": 0}))
        .await;
    assert!(quiet["items"].as_array().expect("items").is_empty());

    let nudge = hub.nudge(&id, "context", Some("Show the numbers")).await;
    let waited = hub
        .agent
        .ok("inbox_wait", json!({"since": id, "wait_seconds": 0}))
        .await;
    let items = waited["items"].as_array().expect("items");
    assert_eq!(items.len(), 1, "{waited}");
    assert_eq!(items[0]["event_id"], id.as_str());
    assert_eq!(items[0]["waiting_on"], "agent");
    assert_eq!(items[0]["nudge"]["note"], "Show the numbers");
    assert_eq!(waited["next_since"], nudge.as_str());

    let again = hub
        .agent
        .ok("inbox_wait", json!({"since": nudge, "wait_seconds": 0}))
        .await;
    assert!(again["items"].as_array().expect("items").is_empty());

    let read = hub.agent.ok("inbox_read", json!({"since": id})).await;
    assert_eq!(read["items"][0]["nudge"]["ask"], "context", "{read}");
    assert_eq!(read["items"][0]["waiting_on"], "agent");
}

#[tokio::test]
async fn a_wait_wakes_when_the_human_nudges() {
    let mut hub = hub("nudge-wake").await;
    let id = hub.ask(ASK).await;
    let mut waiter = Mcp::connect(&hub.app, &hub.token, "claude-code").await;

    let app = hub.app.clone();
    let ask = id.clone();
    let nudge = async move {
        tokio::time::sleep(Duration::from_millis(300)).await;
        let response = app
            .oneshot(request(
                "POST",
                &format!("/api/v1/inbox/{ask}/nudge"),
                Some(&format!("Bearer {}", common::state::ADMIN_TOKEN)),
                Some(json!({"ask": "relevance"})),
            ))
            .await
            .expect("response");
        assert_eq!(response.status(), StatusCode::CREATED);
    };
    let started = Instant::now();
    let (waited, ()) = tokio::join!(
        waiter.ok(
            "inbox_wait",
            json!({"since": id, "wait_seconds": 20, "project_id": PROJECT}),
        ),
        nudge
    );
    assert!(
        started.elapsed() < Duration::from_secs(15),
        "the nudge, not the deadline, ended the wait"
    );
    let items = waited["items"].as_array().expect("items");
    assert_eq!(items.len(), 1, "{waited}");
    assert_eq!(items[0]["event_id"], id.as_str());
    assert_eq!(items[0]["waiting_on"], "agent");
}

#[tokio::test]
async fn the_brief_and_the_resume_view_give_a_pending_nudge_to_the_asking_agent() {
    let mut hub = hub("nudge-brief-resume").await;
    let id = hub.ask(ASK).await;
    hub.agent
        .ok(
            "session_start",
            json!({"project_id": PROJECT, "session_name": "feat-payments"}),
        )
        .await;
    let nudge = hub
        .nudge(&id, "context", Some("What does 95% mean here?"))
        .await;

    let brief = hub
        .agent
        .ok("session_brief", json!({"project_id": PROJECT}))
        .await;
    let answers = brief["answers"]["items"].as_array().expect("answers");
    assert_eq!(answers.len(), 1, "{brief}");
    assert_eq!(answers[0]["id"], id.as_str());
    assert_eq!(answers[0]["answer_id"], nudge.as_str());
    assert_eq!(answers[0]["outcome"], "nudged");
    assert_eq!(answers[0]["text"], "What does 95% mean here?");

    let resumed = hub
        .agent
        .ok("session_resume", json!({"session": session()}))
        .await;
    let nudges = resumed["nudges"].as_array().expect("nudges");
    assert_eq!(nudges.len(), 1, "{resumed}");
    assert_eq!(nudges[0]["id"], id.as_str());
    assert_eq!(nudges[0]["kind"], "question");
    assert_eq!(nudges[0]["ask"], "context");
    assert_eq!(nudges[0]["note"], "What does 95% mean here?");
    assert_eq!(nudges[0]["nudge_id"], nudge.as_str());
    assert!(nudges[0]["url"].as_str().is_some_and(|u| u.ends_with(&id)));

    hub.agent
        .ok(
            "ask_respond",
            json!({"ask_id": id, "response": "relevant", "session": session()}),
        )
        .await;
    let resumed = hub
        .agent
        .ok("session_resume", json!({"session": session()}))
        .await;
    assert!(
        resumed
            .get("nudges")
            .is_none_or(|n| n.as_array().is_some_and(Vec::is_empty)),
        "an answered nudge is not pending: {resumed}"
    );
    let brief = hub
        .agent
        .ok("session_brief", json!({"project_id": PROJECT}))
        .await;
    assert!(
        brief["answers"]["items"]
            .as_array()
            .expect("answers")
            .is_empty(),
        "{brief}"
    );
    assert_eq!(
        brief["answers"]["more"], 0,
        "an answered nudge is not counted as left out: {brief}"
    );
}

#[tokio::test]
async fn an_ended_session_is_given_the_nudge_when_it_resumes() {
    let mut hub = hub("nudge-ended").await;
    let id = hub.ask(ASK).await;
    hub.drain().await;
    hub.agent
        .ok("session_end", json!({"session": session()}))
        .await;
    hub.nudge(&id, "relevance", None).await;

    let resumed = hub
        .agent
        .ok("session_resume", json!({"session": session()}))
        .await;
    assert_eq!(resumed["nudges"][0]["id"], id.as_str(), "{resumed}");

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
    assert_eq!(pending[0]["kind"], "ask_nudged");
    assert!(
        hub.item(&id).await["nudge"]["delivered_at"]
            .as_str()
            .is_some()
    );
}

/// A second participant of the same session, under another agent name.
async fn partner(hub: &Hub) -> Mcp {
    let mut other = Mcp::connect(&hub.app, &hub.token, "opencode").await;
    other
        .ok(
            "feed_read",
            json!({"project_id": PROJECT, "session": session()}),
        )
        .await;
    other
}

#[tokio::test]
async fn a_withdrawn_question_reads_as_withdrawn_with_its_reason() {
    let mut hub = hub("withdrawn-question").await;
    let id = hub.ask(ASK).await;
    let mut other = partner(&hub).await;
    hub.drain().await;

    other
        .ok(
            "ask_respond",
            json!({
                "ask_id": id,
                "response": "withdraw",
                "body": "decided in the review",
                "session": session(),
            }),
        )
        .await;

    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["kind"], "question_withdrawn");
    assert_eq!(pending[0]["id"], id.as_str());
    assert_eq!(pending[0]["withdrawn"], true);
    assert_eq!(
        pending[0]["title"],
        format!("withdrawn: {ASK}: decided in the review")
    );

    let brief = hub
        .agent
        .ok("session_brief", json!({"project_id": PROJECT}))
        .await;
    let entry = &brief["answers"]["items"][0];
    assert_eq!(entry["outcome"], "withdrawn", "{brief}");
    assert_eq!(entry["text"], "decided in the review");
}

#[tokio::test]
async fn a_withdrawn_approval_reads_as_withdrawn_and_not_as_a_decision() {
    let mut hub = hub("withdrawn-approval").await;
    let id = hub.approval("Run the migration on staging?").await;
    let mut other = partner(&hub).await;
    hub.drain().await;
    other
        .ok(
            "ask_respond",
            json!({
                "ask_id": id,
                "response": "withdraw",
                "body": "migrated by hand",
                "session": session(),
            }),
        )
        .await;
    let pending = hub.drain().await;
    assert_eq!(pending.len(), 1, "{pending:?}");
    assert_eq!(pending[0]["kind"], "approval_withdrawn");
    assert_eq!(
        pending[0]["title"],
        "withdrawn: Run the migration on staging?: migrated by hand"
    );
    let brief = hub
        .agent
        .ok("session_brief", json!({"project_id": PROJECT}))
        .await;
    assert_eq!(brief["answers"]["items"][0]["outcome"], "withdrawn");
}

#[tokio::test]
async fn an_agent_is_not_told_of_its_own_withdraw() {
    let mut hub = hub("withdrawn-self").await;
    let id = hub.ask(ASK).await;
    hub.agent
        .ok(
            "ask_respond",
            json!({
                "ask_id": id,
                "response": "withdraw",
                "body": "not needed",
                "session": session(),
            }),
        )
        .await;
    assert!(hub.drain().await.is_empty());
}
