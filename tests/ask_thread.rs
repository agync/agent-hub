//! The thread of an ask as the owner reads it: the ask, its answer or
//! decision, follow-ups, agent replies and linked asks with their own answers,
//! in commit order.

use agent_hub::http::router;
use agent_hub::limits::InboxCaps;
use agent_hub::store::events::{self, NewEvent};
use agent_hub::store::projects;
use agent_hub::store::questions::{self, NewQuestion};
use axum::http::StatusCode;
use serde_json::{Value, json};
use tower::ServiceExt;

mod common;

use common::http::{json_body, problem_body, request};

const PROJECT: &str = "shop-api";

async fn state(tag: &str) -> common::state::TestState {
    let state = common::state::open(tag).await;
    projects::create(&state.db, PROJECT, "Shop API")
        .await
        .expect("create project");
    state
}

async fn ask(db: &turso::Database, subject: &str, parent: Option<&str>) -> String {
    questions::post(
        db,
        &InboxCaps::disabled(),
        0,
        NewQuestion {
            writer: &common::seed::writer("release-bot"),
            project_id: PROJECT,
            subject,
            body: None,
            context: None,
            options: Some(&["yes".to_string(), "no".to_string()]),
            idempotency_key: None,
            session_id: None,
            deadline: None,
            parent_id: parent,
        },
    )
    .await
    .expect("ask")
}

async fn append(db: &turso::Database, kind: &str, summary: &str, thread: Option<&str>) -> String {
    events::append(
        db,
        0,
        &common::seed::writer("release-bot"),
        None,
        NewEvent {
            project_id: PROJECT.to_string(),
            kind: kind.to_string(),
            summary: summary.to_string(),
            payload: None,
            needs_action: false,
            thread_id: thread.map(str::to_string),
            session_id: None,
        },
    )
    .await
    .expect("append")
}

async fn get(
    state: &common::state::TestState,
    path: &str,
    bearer: bool,
) -> axum::response::Response {
    router((**state).clone())
        .oneshot(request("GET", path, bearer.then_some("Bearer token"), None))
        .await
        .expect("request")
}

/// The design's example: answer, follow-up, a reply, a linked ask and its
/// answer.
async fn family(state: &common::state::TestState) -> (String, String) {
    let db = &state.db;
    let first = ask(db, "Cut 1.4 today?", None).await;
    questions::answer(
        db,
        0,
        &common::seed::writer("human"),
        &first,
        "Cut it",
        None,
    )
    .await
    .expect("answer");
    questions::follow_up(
        db,
        0,
        &common::seed::writer("human"),
        &first,
        "wait for #88",
        None,
    )
    .await
    .expect("follow up");
    append(db, "signal", "holding, #88 lands about 2h", Some(&first)).await;
    let linked = ask(db, "Cut without #89?", Some(&first)).await;
    questions::answer(db, 0, &common::seed::writer("human"), &linked, "yes", None)
        .await
        .expect("answer the linked ask");
    (first, linked)
}

fn rows(thread: &Value) -> Vec<(String, String, String)> {
    thread["entries"]
        .as_array()
        .expect("entries")
        .iter()
        .map(|entry| {
            (
                entry["role"].as_str().expect("role").to_string(),
                entry["ask_id"].as_str().expect("ask id").to_string(),
                entry["summary"].as_str().expect("summary").to_string(),
            )
        })
        .collect()
}

#[tokio::test]
async fn the_thread_holds_the_whole_family_in_commit_order() {
    let state = state("thread-family").await;
    let (first, linked) = family(&state).await;
    // Outside the family: another ask and a plain signal.
    ask(&state.db, "Rotate the key?", None).await;
    append(&state.db, "signal", "built", None).await;

    let response = get(&state, &format!("/api/v1/inbox/{first}/thread"), true).await;
    assert_eq!(response.status(), StatusCode::OK);
    let thread = json_body(response).await;

    assert_eq!(thread["event_id"], first.as_str());
    assert_eq!(thread["project_id"], PROJECT);
    assert_eq!(
        rows(&thread),
        vec![
            ("ask".into(), first.clone(), "Cut 1.4 today?".into()),
            ("answer".into(), first.clone(), "re: Cut 1.4 today?".into()),
            (
                "follow_up".into(),
                first.clone(),
                "follow-up on \"Cut 1.4 today?\": wait for #88".into()
            ),
            (
                "reply".into(),
                first.clone(),
                "holding, #88 lands about 2h".into()
            ),
            (
                "linked_ask".into(),
                linked.clone(),
                "Cut without #89?".into()
            ),
            (
                "answer".into(),
                linked.clone(),
                "re: Cut without #89?".into()
            ),
        ]
    );
    let entries = thread["entries"].as_array().expect("entries");
    let ids: Vec<&str> = entries
        .iter()
        .map(|entry| entry["event_id"].as_str().expect("id"))
        .collect();
    let mut sorted = ids.clone();
    sorted.sort();
    assert_eq!(ids, sorted, "entries are in event id order");
    for entry in entries {
        assert!(entry["actor"].is_string(), "who: {entry}");
        assert!(entry["author"].is_object(), "who: {entry}");
        assert!(entry["created_at"].is_string(), "when: {entry}");
    }
    assert_eq!(entries[0]["status"], "resolved");
    assert_eq!(entries[1]["body"], "Cut it");
    assert_eq!(entries[1]["actor"], "human");
    assert_eq!(entries[2]["body"], "wait for #88");
    assert_eq!(entries[3]["actor"], "release-bot");
    assert_eq!(entries[4]["status"], "resolved");
    assert_eq!(entries[4]["parent_id"], first.as_str());
    assert_eq!(entries[5]["body"], "yes");

    let from_linked =
        json_body(get(&state, &format!("/api/v1/inbox/{linked}/thread"), true).await).await;
    assert_eq!(
        from_linked, thread,
        "a linked ask's thread is its whole family"
    );
}

#[tokio::test]
async fn a_decision_reads_as_a_decision() {
    let state = state("thread-decision").await;
    let approval = events::append(
        &state.db,
        0,
        &common::seed::writer("release-bot"),
        None,
        NewEvent {
            project_id: PROJECT.to_string(),
            kind: "approval".to_string(),
            summary: "Push the tag".to_string(),
            payload: None,
            needs_action: true,
            thread_id: None,
            session_id: None,
        },
    )
    .await
    .expect("approval");
    questions::decide(
        &state.db,
        0,
        &common::seed::writer("human"),
        &approval,
        true,
        Some("staging only"),
        None,
    )
    .await
    .expect("decide");

    let thread =
        json_body(get(&state, &format!("/api/v1/inbox/{approval}/thread"), true).await).await;
    let entries = thread["entries"].as_array().expect("entries");
    assert_eq!(entries.len(), 2);
    assert_eq!(entries[1]["role"], "decision");
    assert_eq!(entries[1]["decision"], "approved");
    assert_eq!(entries[1]["body"], "Approved: staging only");
}

#[tokio::test]
async fn an_approval_inside_the_thread_reads_as_a_linked_ask_with_its_decision() {
    let state = state("thread-in-thread").await;
    let first = ask(&state.db, "Cut 1.4 today?", None).await;
    let inside = events::append(
        &state.db,
        0,
        &common::seed::writer("release-bot"),
        None,
        NewEvent {
            project_id: PROJECT.to_string(),
            kind: "approval".to_string(),
            summary: "Push the tag".to_string(),
            payload: None,
            needs_action: true,
            thread_id: Some(first.clone()),
            session_id: None,
        },
    )
    .await
    .expect("approval");
    questions::decide(
        &state.db,
        0,
        &common::seed::writer("human"),
        &inside,
        true,
        None,
        None,
    )
    .await
    .expect("decide");

    let thread = json_body(get(&state, &format!("/api/v1/inbox/{first}/thread"), true).await).await;
    assert_eq!(
        rows(&thread),
        vec![
            ("ask".into(), first.clone(), "Cut 1.4 today?".into()),
            ("linked_ask".into(), inside.clone(), "Push the tag".into()),
            ("decision".into(), inside.clone(), "re: Push the tag".into()),
        ]
    );
    assert_eq!(thread["entries"][1]["status"], "resolved");
}

#[tokio::test]
async fn the_thread_route_speaks_in_problems() {
    let state = state("thread-problems").await;
    let (first, _) = family(&state).await;
    let signal = append(&state.db, "signal", "built", None).await;

    let unknown = get(&state, "/api/v1/inbox/01NOSUCH/thread", true).await;
    assert_eq!(unknown.status(), StatusCode::NOT_FOUND);
    assert!(problem_body(unknown).await["code"].is_string());

    let not_an_ask = get(&state, &format!("/api/v1/inbox/{signal}/thread"), true).await;
    assert_eq!(not_an_ask.status(), StatusCode::NOT_FOUND);
    assert!(problem_body(not_an_ask).await["code"].is_string());

    let anonymous = get(&state, &format!("/api/v1/inbox/{first}/thread"), false).await;
    assert_eq!(anonymous.status(), StatusCode::UNAUTHORIZED);
}

#[test]
fn a_phone_may_read_a_thread() {
    use agent_hub::phones::guard::phone_may;
    use axum::http::Method;
    assert!(phone_may(&Method::GET, "/api/v1/inbox/{event_id}/thread"));
}

#[tokio::test]
async fn an_entry_carries_the_owner_and_payload_it_was_written_with() {
    let state = state("thread-json").await;
    let first = ask(&state.db, "Cut 1.4 today?", None).await;
    let thread = json_body(get(&state, &format!("/api/v1/inbox/{first}/thread"), true).await).await;
    let entry = &thread["entries"][0];
    assert_eq!(entry["status"], "action", "an open ask says it waits");
    assert_eq!(entry["payload"]["options"], json!(["yes", "no"]));
    assert!(entry.get("parent_id").is_none());
}
