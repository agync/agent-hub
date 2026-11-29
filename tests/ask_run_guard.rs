//! The guard on an ask family: agents may post at most two messages in a row
//! across an ask, its thread and its linked asks, and an answer, a decision
//! or a follow-up resets the run.

use agent_hub::error::Error;
use agent_hub::limits::InboxCaps;
use agent_hub::store::events::{self, NewEvent};
use agent_hub::store::questions::{self, NewQuestion};
use agent_hub::store::{inbox, projects};

mod common;

const PROJECT: &str = "shop-api";

async fn store(tag: &str) -> common::store::TestDb {
    let db = common::store::fresh(tag).await;
    projects::create(&db, PROJECT, "Shop API")
        .await
        .expect("create project");
    db
}

async fn ask(
    db: &turso::Database,
    subject: &str,
    parent: Option<&str>,
) -> agent_hub::Result<String> {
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
            options: None,
            idempotency_key: None,
            session_id: None,
            deadline: None,
            parent_id: parent,
        },
    )
    .await
}

async fn reply_keyed(
    db: &turso::Database,
    ask_id: &str,
    summary: &str,
    key: Option<&str>,
) -> agent_hub::Result<String> {
    events::append(
        db,
        0,
        &common::seed::writer("release-bot"),
        key,
        NewEvent {
            project_id: PROJECT.to_string(),
            kind: "signal".to_string(),
            summary: summary.to_string(),
            payload: None,
            needs_action: false,
            thread_id: Some(ask_id.to_string()),
            session_id: None,
        },
    )
    .await
}

async fn reply(db: &turso::Database, ask_id: &str, summary: &str) -> agent_hub::Result<String> {
    reply_keyed(db, ask_id, summary, None).await
}

async fn answer(db: &turso::Database, ask_id: &str, body: &str) {
    questions::answer(db, 0, &common::seed::writer("human"), ask_id, body, None)
        .await
        .expect("answer");
}

async fn follow_up(db: &turso::Database, ask_id: &str, body: &str) {
    questions::follow_up(db, 0, &common::seed::writer("human"), ask_id, body, None)
        .await
        .expect("follow up");
}

fn refused_as_a_run(result: agent_hub::Result<String>, subject: &str) {
    match result {
        Err(Error::RateLimited(message)) => assert!(
            message.contains(&format!("2 agent messages in a row on \"{subject}\"")),
            "the refusal names the run and the ask: {message}"
        ),
        other => panic!("expected a rate_limited refusal, got {other:?}"),
    }
}

#[tokio::test]
async fn the_design_sequence_allows_two_then_refuses_until_the_owner_writes() {
    let db = store("run-sequence").await;
    let first = ask(&db, "Cut 1.4 today?", None).await.expect("ask");
    answer(&db, &first, "Cut it").await;
    follow_up(&db, &first, "wait for #88").await;

    let held = reply(&db, &first, "holding, #88 lands about 2h")
        .await
        .expect("one agent message after the owner's");
    let linked = ask(&db, "Cut without #89?", Some(&first))
        .await
        .expect("a second, the linked ask");

    refused_as_a_run(reply(&db, &first, "still holding").await, "Cut 1.4 today?");
    refused_as_a_run(reply(&db, &linked, "about that").await, "Cut 1.4 today?");
    refused_as_a_run(
        ask(&db, "And tag it?", Some(&linked)).await,
        "Cut 1.4 today?",
    );

    answer(&db, &linked, "yes").await;
    reply(&db, &first, "cutting now")
        .await
        .expect("the owner's answer on the linked ask resets the run");

    let reply_event = events::get(&db, &held).await.expect("get").expect("event");
    assert_eq!(reply_event.thread_id.as_deref(), Some(first.as_str()));
    assert!(
        inbox::get(&db, &held).await.expect("get").is_none(),
        "a reply gets no inbox row"
    );
}

#[tokio::test]
async fn the_ask_itself_is_the_first_message_of_the_run() {
    let db = store("run-open-ask").await;
    let first = ask(&db, "Cut 1.4 today?", None).await.expect("ask");

    reply(&db, &first, "context: #88 is in review")
        .await
        .expect("a second message");
    refused_as_a_run(reply(&db, &first, "ping").await, "Cut 1.4 today?");
}

#[tokio::test]
async fn a_follow_up_resets_the_run() {
    let db = store("run-follow-up").await;
    let first = ask(&db, "Cut 1.4 today?", None).await.expect("ask");
    answer(&db, &first, "Cut it").await;
    reply(&db, &first, "cutting").await.expect("one");
    reply(&db, &first, "cut").await.expect("two");
    refused_as_a_run(reply(&db, &first, "tagged").await, "Cut 1.4 today?");

    follow_up(&db, &first, "hold the tag").await;

    reply(&db, &first, "holding the tag")
        .await
        .expect("the follow-up reset the run");
}

#[tokio::test]
async fn a_replayed_write_is_returned_rather_than_refused() {
    let db = store("run-replay").await;
    let first = ask(&db, "Cut 1.4 today?", None).await.expect("ask");
    let second = reply_keyed(&db, &first, "context", Some("k1"))
        .await
        .expect("a second message");

    let replayed = reply_keyed(&db, &first, "context", Some("k1"))
        .await
        .expect("a retry of an accepted write is not a new message");
    assert_eq!(replayed, second);
}

#[tokio::test]
async fn another_family_and_a_plain_signal_are_not_counted() {
    let db = store("run-families").await;
    let first = ask(&db, "Cut 1.4 today?", None).await.expect("ask");
    reply(&db, &first, "context")
        .await
        .expect("two in this family");

    let other = ask(&db, "Rotate the key?", None)
        .await
        .expect("a new ask starts its own family");
    reply(&db, &other, "context")
        .await
        .expect("two in that family");
    for n in 0..3 {
        events::append(
            &db,
            0,
            &common::seed::writer("release-bot"),
            None,
            NewEvent {
                project_id: PROJECT.to_string(),
                kind: "signal".to_string(),
                summary: format!("built {n}"),
                payload: None,
                needs_action: false,
                thread_id: None,
                session_id: None,
            },
        )
        .await
        .expect("a signal outside any ask is not limited");
    }
}

#[tokio::test]
async fn an_answer_from_another_agent_does_not_reset_the_run() {
    let db = store("run-agent-answer").await;
    let first = ask(&db, "Cut 1.4 today?", None).await.expect("ask");
    questions::answer(
        &db,
        0,
        &common::seed::writer("other-bot"),
        &first,
        "Cut it",
        None,
    )
    .await
    .expect("another agent answers");

    refused_as_a_run(reply(&db, &first, "cutting").await, "Cut 1.4 today?");
}

#[tokio::test]
async fn a_decision_on_an_approval_inside_the_thread_resets_the_run() {
    let db = store("run-in-thread").await;
    let first = ask(&db, "Cut 1.4 today?", None).await.expect("ask");
    let inside = events::append(
        &db,
        0,
        &common::seed::writer("release-bot"),
        None,
        NewEvent {
            project_id: PROJECT.to_string(),
            kind: "approval".to_string(),
            summary: "Push the 1.4 tag".to_string(),
            payload: None,
            needs_action: true,
            thread_id: Some(first.clone()),
            session_id: None,
        },
    )
    .await
    .expect("an approval inside the thread is the second message");
    refused_as_a_run(reply(&db, &first, "ping").await, "Cut 1.4 today?");

    questions::decide(
        &db,
        0,
        &common::seed::writer("human"),
        &inside,
        true,
        None,
        None,
    )
    .await
    .expect("decide");

    reply(&db, &first, "tagging")
        .await
        .expect("the owner's decision reset the run");
}

#[tokio::test]
async fn a_deadline_the_hub_enforced_neither_counts_nor_resets() {
    let db = store("run-deadline").await;
    let now = time::OffsetDateTime::now_utc();
    let first = questions::post(
        &db,
        &InboxCaps::disabled(),
        0,
        NewQuestion {
            writer: &common::seed::writer("release-bot"),
            project_id: PROJECT,
            subject: "Cut 1.4 today?",
            body: None,
            context: None,
            options: None,
            idempotency_key: None,
            session_id: None,
            deadline: Some(inbox::Deadline {
                expires_at: now + time::Duration::minutes(5),
                on_expiry: inbox::OnExpiry::Close,
            }),
            parent_id: None,
        },
    )
    .await
    .expect("ask");
    assert_eq!(
        questions::expire_due(&db, now + time::Duration::hours(1))
            .await
            .expect("expire"),
        1
    );

    reply(&db, &first, "no answer, holding")
        .await
        .expect("the hub's closure took no place in the run");
    refused_as_a_run(reply(&db, &first, "still holding").await, "Cut 1.4 today?");
}
