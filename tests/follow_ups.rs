//! Follow-ups on an answered ask: what the store accepts and records, and the
//! owner's routes that post one and open an old item.

use agent_hub::error::Error;
use agent_hub::http::router;
use agent_hub::limits::InboxCaps;
use agent_hub::store::events::{self, FeedQuery, NewEvent};
use agent_hub::store::questions::{self, NewQuestion};
use agent_hub::store::{inbox, prune};
use axum::http::StatusCode;
use serde_json::{Value, json};
use tower::ServiceExt;

mod common;

use common::http::{json_body, problem_body, request};

async fn store(tag: &str) -> common::store::TestDb {
    let db = common::store::fresh(tag).await;
    agent_hub::store::projects::create(&db, "proj", "Project")
        .await
        .expect("create project");
    db
}

async fn ask(db: &turso::Database, subject: &str, session_id: Option<&str>) -> String {
    questions::post(
        db,
        &InboxCaps::disabled(),
        0,
        NewQuestion {
            writer: &common::seed::writer("agent-one"),
            project_id: "proj",
            subject,
            body: None,
            context: None,
            options: None,
            idempotency_key: None,
            session_id,
            deadline: None,
            parent_id: None,
        },
    )
    .await
    .expect("post question")
}

async fn answered(db: &turso::Database, subject: &str) -> String {
    let id = ask(db, subject, None).await;
    questions::answer(db, 0, &common::seed::writer("human"), &id, "8080", None)
        .await
        .expect("answer");
    id
}

async fn approval(db: &turso::Database, summary: &str, payload: Option<Value>) -> String {
    events::append(
        db,
        0,
        &common::seed::writer("agent-one"),
        None,
        NewEvent {
            project_id: "proj".to_string(),
            kind: "approval".to_string(),
            summary: summary.to_string(),
            payload,
            needs_action: true,
            thread_id: None,
            session_id: None,
        },
    )
    .await
    .expect("append approval")
}

async fn follow_up(db: &turso::Database, ask_id: &str, body: &str) -> agent_hub::Result<String> {
    questions::follow_up(db, 0, &common::seed::writer("human"), ask_id, body, None).await
}

async fn thread(db: &turso::Database, ask_id: &str) -> Vec<events::Event> {
    events::read_feed(
        db,
        "proj",
        &FeedQuery {
            limit: 500,
            ..Default::default()
        },
    )
    .await
    .expect("read feed")
    .events
    .into_iter()
    .filter(|event| event.thread_id.as_deref() == Some(ask_id) && event.id != ask_id)
    .collect()
}

#[tokio::test]
async fn a_follow_up_lands_on_the_answered_question_thread_and_waits_on_no_one() {
    let db = store("follow-up-lands").await;
    let id = answered(&db, "Which port should the dev server bind?").await;

    let follow = follow_up(&db, &id, "  Use 9090 instead.  ")
        .await
        .expect("follow up");

    let replies = thread(&db, &id).await;
    let event = replies
        .iter()
        .find(|event| event.id == follow)
        .expect("the follow-up is on the ask's thread");
    let answer = replies
        .iter()
        .find(|event| event.kind == "answer")
        .expect("the answer is on the thread");
    assert_eq!(event.kind, "follow_up");
    assert!(!event.needs_action, "a follow-up asks nothing of anyone");
    assert!(
        follow > answer.id,
        "a follow-up sorts after the answer it steers"
    );
    assert_eq!(
        event.summary,
        "follow-up on \"Which port should the dev server bind?\": Use 9090 instead."
    );
    let payload = event.payload.as_ref().expect("payload");
    assert_eq!(payload["body"], "Use 9090 instead.");
    assert_eq!(payload["answer_event_id"], answer.id.as_str());
    assert_eq!(
        payload["quote"],
        json!({"ask": "Which port should the dev server bind?", "answer": "8080"})
    );
    assert_eq!(
        event.inbox_status, None,
        "a follow-up never enters the inbox"
    );
    let item = inbox::get(&db, &id).await.expect("get").expect("item");
    assert_eq!(item.status, "resolved", "the ask stays resolved");
    assert_eq!(
        item.answer.expect("answer").body.as_deref(),
        Some("8080"),
        "the recorded answer is unchanged"
    );
}

#[tokio::test]
async fn an_ask_takes_many_follow_ups() {
    let db = store("follow-up-many").await;
    let id = answered(&db, "Cut 1.4 today?").await;
    let first = follow_up(&db, &id, "wait for #88").await.expect("first");
    let second = follow_up(&db, &id, "and #89").await.expect("second");
    assert!(second > first);
    let kinds: Vec<String> = thread(&db, &id)
        .await
        .into_iter()
        .map(|event| event.kind)
        .collect();
    assert_eq!(kinds.iter().filter(|kind| *kind == "follow_up").count(), 2);
}

#[tokio::test]
async fn a_decided_approval_takes_a_follow_up_that_quotes_the_decision() {
    let db = store("follow-up-approval").await;
    let id = approval(&db, "Run the migration on staging?", None).await;
    questions::decide(
        &db,
        0,
        &common::seed::writer("human"),
        &id,
        true,
        Some("staging only"),
        None,
    )
    .await
    .expect("decide");

    let follow = follow_up(&db, &id, "Take a snapshot first.")
        .await
        .expect("follow up");
    let event = events::get(&db, &follow)
        .await
        .expect("get")
        .expect("event");
    assert_eq!(
        event.payload.expect("payload")["quote"]["answer"],
        "Approved: staging only"
    );
    let item = inbox::get(&db, &id).await.expect("get").expect("item");
    assert_eq!(
        item.decision.expect("decision").decision,
        "approved",
        "the decision is never changed"
    );
}

#[tokio::test]
async fn an_open_ask_is_answered_not_followed_up() {
    let db = store("follow-up-open").await;
    let id = ask(&db, "Deploy tonight?", None).await;
    let err = follow_up(&db, &id, "no").await.expect_err("refused");
    assert!(matches!(err, Error::Conflict(_)), "{err}");
    assert!(thread(&db, &id).await.is_empty(), "nothing was written");
}

#[tokio::test]
async fn only_a_question_or_an_approval_takes_a_follow_up() {
    let db = store("follow-up-kind").await;
    let id = answered(&db, "Deploy tonight?").await;
    let follow = follow_up(&db, &id, "not tonight").await.expect("follow up");

    let err = follow_up(&db, &follow, "again").await.expect_err("refused");
    assert!(matches!(err, Error::InvalidArgument(_)), "{err}");
    let err = follow_up(&db, "01NOSUCHEVENT", "hello")
        .await
        .expect_err("refused");
    assert!(matches!(err, Error::NotFound(_)), "{err}");

    // A follow-up is not a question, so answering it is refused.
    let err = questions::answer(&db, 0, &common::seed::writer("human"), &follow, "x", None)
        .await
        .expect_err("refused");
    assert!(matches!(err, Error::InvalidArgument(_)), "{err}");
}

#[tokio::test]
async fn a_blank_or_overlong_follow_up_is_refused() {
    let db = store("follow-up-body").await;
    let id = answered(&db, "Deploy tonight?").await;
    let err = follow_up(&db, &id, "   ").await.expect_err("blank");
    assert!(matches!(err, Error::InvalidArgument(_)), "{err}");
    let long = "x".repeat(agent_hub::limits::DECISION_NOTE_CHARS_MAX + 1);
    let err = follow_up(&db, &id, &long).await.expect_err("too long");
    assert!(matches!(err, Error::PayloadTooLarge(_)), "{err}");
    let fits = "x".repeat(agent_hub::limits::DECISION_NOTE_CHARS_MAX);
    follow_up(&db, &id, &fits).await.expect("at the cap");
}

#[tokio::test]
async fn an_enrolment_approval_takes_no_follow_up() {
    let db = store("follow-up-enrolment").await;
    let id = approval(
        &db,
        "Let a machine join?",
        Some(json!({"action": "enrol_request"})),
    )
    .await;
    let err = follow_up(&db, &id, "hello").await.expect_err("refused");
    assert!(matches!(err, Error::InvalidArgument(_)), "{err}");
}

#[tokio::test]
async fn an_ended_session_takes_a_follow_up_and_a_pruned_one_refuses() {
    let db = store("follow-up-sessions").await;
    let ended = common::seed::start_session(&db, "proj", "ended", "agent-one")
        .await
        .expect("start");
    let pruned = common::seed::start_session(&db, "proj", "pruned", "agent-one")
        .await
        .expect("start");
    let in_ended = ask(&db, "Asked in the ended session", Some(&ended.id)).await;
    let in_pruned = ask(&db, "Asked in the pruned session", Some(&pruned.id)).await;
    for id in [&in_ended, &in_pruned] {
        questions::answer(&db, 0, &common::seed::writer("human"), id, "yes", None)
            .await
            .expect("answer");
    }
    for session in [&ended, &pruned] {
        common::seed::end_session(&db, &session.id, "agent-one", None)
            .await
            .expect("end");
    }
    prune::prune_session(&db, &pruned.id).await.expect("prune");

    follow_up(&db, &in_ended, "on resume, use 9090")
        .await
        .expect("an ended session gets it on resume");
    let err = follow_up(&db, &in_pruned, "too late")
        .await
        .expect_err("refused");
    assert!(matches!(err, Error::Conflict(_)), "{err}");
    assert!(err.to_string().contains("pruned"), "{err}");
}

#[tokio::test]
async fn the_event_ceiling_applies_to_a_follow_up() {
    let db = store("follow-up-ceiling").await;
    let id = answered(&db, "Deploy tonight?").await;
    let held = events::count_for_project(&db, "proj").await.expect("count");
    let err = questions::follow_up(&db, held, &common::seed::writer("human"), &id, "stop", None)
        .await
        .expect_err("refused at the ceiling");
    assert!(matches!(err, Error::Conflict(_)), "{err}");
    assert!(err.to_string().contains("ceiling"), "{err}");
}

#[tokio::test]
async fn a_follow_up_replays_on_its_idempotency_key() {
    let db = store("follow-up-idempotent").await;
    let id = answered(&db, "Deploy tonight?").await;
    let other = answered(&db, "Deploy tomorrow?").await;
    let human = common::seed::writer("human");
    let first = questions::follow_up(&db, 0, &human, &id, "wait", Some("k1"))
        .await
        .expect("first");
    let again = questions::follow_up(&db, 0, &human, &id, "wait", Some("k1"))
        .await
        .expect("replay");
    assert_eq!(first, again);
    assert_eq!(thread(&db, &id).await.len(), 2, "one answer, one follow-up");
    let err = questions::follow_up(&db, 0, &human, &other, "wait", Some("k1"))
        .await
        .expect_err("a key bound to another ask");
    assert!(matches!(err, Error::InvalidArgument(_)), "{err}");
}

#[tokio::test]
async fn a_peek_hands_nothing_over_and_a_settled_drain_records_delivery() {
    use agent_hub::store::notifications;
    let db = store("follow-up-delivery").await;
    let work = common::seed::start_session(&db, "proj", "work", "agent-one")
        .await
        .expect("start");
    let id = ask(&db, "Which port?", Some(&work.id)).await;
    questions::answer(&db, 0, &common::seed::writer("human"), &id, "8080", None)
        .await
        .expect("answer");
    follow_up(&db, &id, "9090").await.expect("follow up");
    let key = agent_hub::author::ParticipantKey {
        member: "agent-one".to_string(),
        agent: agent_hub::agent_name::CLI.to_string(),
    };
    let delivered_at = |item: inbox::InboxItem| {
        serde_json::to_value(item).expect("json")["follow_ups"][0]["delivered_at"].clone()
    };

    let peeked = notifications::peek(&db, &key, &work.id, None, 50, None)
        .await
        .expect("peek");
    assert_eq!(peeked.items.len(), 1);
    let item = inbox::get(&db, &id).await.expect("get").expect("item");
    assert_eq!(delivered_at(item), Value::Null, "a peek moves nothing");

    let page = notifications::attention(&db, &key, &work.id, 50, None)
        .await
        .expect("attention");
    assert!(
        notifications::settle(&db, &page.settle)
            .await
            .expect("settle")
    );
    let item = inbox::get(&db, &id).await.expect("get").expect("item");
    assert!(
        delivered_at(item).as_str().is_some(),
        "the drain handed it over"
    );
}

// The owner's routes.

async fn http_state(tag: &str) -> common::state::TestState {
    let state = common::state::open(tag).await;
    agent_hub::store::projects::create(&state.db, "proj", "Project")
        .await
        .expect("create project");
    state
}

async fn call(
    state: &common::state::TestState,
    method: &str,
    path: &str,
    body: Option<Value>,
) -> axum::response::Response {
    router((**state).clone())
        .oneshot(request(method, path, Some("Bearer token"), body))
        .await
        .expect("request")
}

#[tokio::test]
async fn the_owner_posts_a_follow_up_over_http() {
    let state = http_state("http-follow-up").await;
    let id = answered(&state.db, "Which port?").await;

    let response = call(
        &state,
        "POST",
        &format!("/api/v1/inbox/{id}/follow-up"),
        Some(json!({"body": "Use 9090 instead.", "idempotency_key": "f1"})),
    )
    .await;
    assert_eq!(response.status(), StatusCode::OK);
    let event_id = json_body(response).await["event_id"]
        .as_str()
        .expect("event id")
        .to_string();
    let event = events::get(&state.db, &event_id)
        .await
        .expect("get")
        .expect("event");
    assert_eq!(event.kind, "follow_up");
    assert_eq!(event.thread_id.as_deref(), Some(id.as_str()));
    assert_eq!(event.actor, "human");

    let replay = call(
        &state,
        "POST",
        &format!("/api/v1/inbox/{id}/follow-up"),
        Some(json!({"body": "Use 9090 instead.", "idempotency_key": "f1"})),
    )
    .await;
    assert_eq!(json_body(replay).await["event_id"], event_id.as_str());
}

#[tokio::test]
async fn the_follow_up_route_speaks_in_problems() {
    let state = http_state("http-follow-up-problems").await;
    let open = ask(&state.db, "Still open?", None).await;
    let answered = answered(&state.db, "Answered?").await;

    let cases = [
        (
            open.as_str(),
            Some(json!({"body": "x"})),
            StatusCode::CONFLICT,
        ),
        (
            "01NOSUCH",
            Some(json!({"body": "x"})),
            StatusCode::NOT_FOUND,
        ),
        (
            answered.as_str(),
            Some(json!({"nope": 1})),
            StatusCode::BAD_REQUEST,
        ),
        (
            answered.as_str(),
            Some(json!({"body": " "})),
            StatusCode::BAD_REQUEST,
        ),
    ];
    for (id, body, status) in cases {
        let response = call(
            &state,
            "POST",
            &format!("/api/v1/inbox/{id}/follow-up"),
            body,
        )
        .await;
        assert_eq!(response.status(), status, "{id}");
        assert!(problem_body(response).await["code"].is_string());
    }

    let response = router((*state).clone())
        .oneshot(request(
            "POST",
            &format!("/api/v1/inbox/{answered}/follow-up"),
            None,
            Some(json!({"body": "x"})),
        ))
        .await
        .expect("request");
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn an_answered_item_opens_by_id_however_old() {
    let state = http_state("http-inbox-item").await;
    let old = answered(&state.db, "The oldest answered ask").await;
    for n in 0..3 {
        answered(&state.db, &format!("newer {n}")).await;
    }

    // A listing capped below the history no longer holds the old item.
    let listed =
        json_body(call(&state, "GET", "/api/v1/inbox?status=resolved&limit=2", None).await).await;
    assert!(
        !listed["items"]
            .as_array()
            .expect("items")
            .iter()
            .any(|item| item["event_id"] == old.as_str())
    );

    let response = call(&state, "GET", &format!("/api/v1/inbox/{old}"), None).await;
    assert_eq!(response.status(), StatusCode::OK);
    let item = json_body(response).await;
    assert_eq!(item["event_id"], old.as_str());
    assert_eq!(item["status"], "resolved");
    assert_eq!(item["answer"]["body"], "8080");

    let follow = follow_up(&state.db, &old, "x").await.expect("follow up");
    let response = call(&state, "GET", &format!("/api/v1/inbox/{follow}"), None).await;
    assert_eq!(
        response.status(),
        StatusCode::NOT_FOUND,
        "a follow-up has no inbox entry"
    );
}

#[test]
fn a_phone_may_follow_up_and_open_an_item() {
    use agent_hub::phones::guard::phone_may;
    use axum::http::Method;
    assert!(phone_may(
        &Method::POST,
        "/api/v1/inbox/{event_id}/follow-up"
    ));
    assert!(phone_may(&Method::GET, "/api/v1/inbox/{event_id}"));
}
