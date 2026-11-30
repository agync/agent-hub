//! Nudges on an open ask: what the store records and derives from the thread,
//! the agent's reply to one, and the owner's route that sends one.

use agent_hub::error::Error;
use agent_hub::http::router;
use agent_hub::limits::InboxCaps;
use agent_hub::store::events::{self, NewEvent};
use agent_hub::store::inbox::{self, Deadline};
use agent_hub::store::prune;
use agent_hub::store::questions::{self, NewQuestion};
use axum::http::StatusCode;
use serde_json::{Value, json};
use time::{Duration, OffsetDateTime};
use tower::ServiceExt;

mod common;

use common::http::{json_body, problem_body, request};

const SUBJECT: &str = "Provider profiles 015: model Go's Use balance fallback?";

async fn store(tag: &str) -> common::store::TestDb {
    let db = common::store::fresh(tag).await;
    agent_hub::store::projects::create(&db, "proj", "Project")
        .await
        .expect("create project");
    db
}

async fn ask_with(
    db: &turso::Database,
    subject: &str,
    session_id: Option<&str>,
    deadline: Option<Deadline>,
) -> String {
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
            deadline,
            parent_id: None,
        },
    )
    .await
    .expect("post question")
}

async fn ask(db: &turso::Database, subject: &str) -> String {
    ask_with(db, subject, None, None).await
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

async fn nudge(
    db: &turso::Database,
    ask_id: &str,
    kind: &str,
    note: Option<&str>,
) -> agent_hub::Result<String> {
    questions::nudge(
        db,
        0,
        &common::seed::writer("human"),
        ask_id,
        kind,
        note,
        None,
    )
    .await
}

async fn respond(
    db: &turso::Database,
    ask_id: &str,
    response: &str,
    body: Option<&str>,
) -> agent_hub::Result<questions::Responded> {
    questions::respond(
        db,
        0,
        &common::seed::writer("agent-one"),
        ask_id,
        response,
        body,
        None,
    )
    .await
}

async fn item(db: &turso::Database, id: &str) -> inbox::InboxItem {
    inbox::get(db, id).await.expect("get").expect("item")
}

fn code(err: &Error) -> &'static str {
    match err {
        Error::InvalidArgument(_) => "invalid",
        Error::Conflict(_) => "conflict",
        Error::NotFound(_) => "not_found",
        Error::RateLimited(_) => "rate_limited",
        Error::PayloadTooLarge(_) => "too_large",
        _ => "other",
    }
}

#[tokio::test]
async fn an_open_ask_waits_on_the_human_and_an_old_row_reads_as_no_nudge() {
    let db = store("nudge-baseline").await;
    let id = ask(&db, SUBJECT).await;

    let open = item(&db, &id).await;
    assert_eq!(open.waiting_on, Some("human"));
    assert!(open.nudge.is_none());
    let json = serde_json::to_value(&open).expect("serialise");
    assert!(json.get("nudge").is_none(), "no nudge key on an old row");
    assert_eq!(json["waiting_on"], "human");

    let finished = events::append(
        &db,
        0,
        &common::seed::writer("agent-one"),
        None,
        NewEvent {
            project_id: "proj".to_string(),
            kind: "finished".to_string(),
            summary: "done".to_string(),
            payload: None,
            needs_action: false,
            thread_id: None,
            session_id: None,
        },
    )
    .await
    .expect("finished");
    let finished = item(&db, &finished).await;
    assert!(
        finished.waiting_on.is_none() && finished.nudge.is_none(),
        "only an ask has a waiting side"
    );
}

#[tokio::test]
async fn a_nudge_lands_on_the_thread_and_hands_the_wait_to_the_agent() {
    let db = store("nudge-lands").await;
    let id = ask(&db, SUBJECT).await;

    let nudge_id = nudge(&db, &id, "context", Some("  What does 95% mean here?  "))
        .await
        .expect("nudge");

    let event = events::get(&db, &nudge_id)
        .await
        .expect("get")
        .expect("event");
    assert_eq!(event.kind, "nudge");
    assert_eq!(event.thread_id.as_deref(), Some(id.as_str()));
    assert!(!event.needs_action, "a nudge asks nothing of the human");
    assert_eq!(event.inbox_status, None, "a nudge never enters the inbox");
    assert_eq!(event.actor, "human");
    assert_eq!(
        event.summary,
        format!(
            "more context wanted on \"{}\": What does 95% mean here?",
            questions::quoted_ask(SUBJECT)
        )
    );
    let payload = event.payload.expect("payload");
    assert_eq!(payload["ask"], "context");
    assert_eq!(payload["note"], "What does 95% mean here?");

    let after = item(&db, &id).await;
    assert_eq!(after.status, "action", "the ask stays open");
    assert_eq!(after.waiting_on, Some("agent"));
    let nudge = after.nudge.expect("nudge");
    assert_eq!(nudge.event_id, nudge_id);
    assert_eq!(nudge.ask, "context");
    assert_eq!(nudge.note.as_deref(), Some("What does 95% mean here?"));
    assert_eq!(nudge.actor, "human");
    assert!(nudge.delivered_at.is_none());
    assert!(nudge.reply.is_none());
}

#[tokio::test]
async fn a_relevance_nudge_takes_no_note_and_a_blank_note_is_none() {
    let db = store("nudge-relevance").await;
    let id = ask(&db, SUBJECT).await;

    let event_id = nudge(&db, &id, "relevance", Some("   "))
        .await
        .expect("nudge");
    let event = events::get(&db, &event_id)
        .await
        .expect("get")
        .expect("event");
    assert_eq!(
        event.summary,
        format!("still relevant? \"{}\"", questions::quoted_ask(SUBJECT))
    );
    let payload = event.payload.expect("payload");
    assert_eq!(payload["ask"], "relevance");
    assert!(payload.get("note").is_none(), "a blank note is no note");
    let nudge = item(&db, &id).await.nudge.expect("nudge");
    assert_eq!(nudge.ask, "relevance");
    assert!(nudge.note.is_none());
}

#[tokio::test]
async fn an_approval_takes_a_nudge_too() {
    let db = store("nudge-approval").await;
    let id = approval(&db, "Deploy the migration?", None).await;
    nudge(&db, &id, "context", None).await.expect("nudge");
    let after = item(&db, &id).await;
    assert_eq!(after.waiting_on, Some("agent"));
}

#[tokio::test]
async fn only_one_nudge_is_open_per_ask_until_the_agent_replies() {
    let db = store("nudge-one-open").await;
    let id = ask(&db, SUBJECT).await;
    nudge(&db, &id, "context", None).await.expect("first");

    let err = nudge(&db, &id, "relevance", None)
        .await
        .expect_err("a second nudge while one waits");
    assert_eq!(code(&err), "conflict", "{err}");
    assert!(err.to_string().contains("no reply"), "{err}");

    respond(&db, &id, "relevant", None).await.expect("respond");
    nudge(&db, &id, "relevance", None)
        .await
        .expect("a reply frees the ask for another");
    let after = item(&db, &id).await;
    assert_eq!(after.waiting_on, Some("agent"));
    assert_eq!(
        after.nudge.expect("newest nudge").ask,
        "relevance",
        "the newest nudge is the one shown"
    );
}

#[tokio::test]
async fn an_agent_reply_hands_the_ask_back_to_the_human() {
    let db = store("nudge-reply").await;
    let id = ask(&db, SUBJECT).await;
    let nudge_id = nudge(&db, &id, "context", Some("What does 95% mean?"))
        .await
        .expect("nudge");

    let replied = respond(
        &db,
        &id,
        "context",
        Some("  95% is the share under quota.  "),
    )
    .await
    .expect("respond");
    assert!(!replied.resolved);

    let reply = events::get(&db, &replied.event_id)
        .await
        .expect("get")
        .expect("event");
    assert_eq!(reply.kind, "signal");
    assert_eq!(reply.thread_id.as_deref(), Some(id.as_str()));
    assert!(!reply.needs_action);
    let payload = reply.payload.expect("payload");
    assert_eq!(payload["respond"], "context");
    assert_eq!(payload["body"], "95% is the share under quota.");
    assert_eq!(payload["nudge_id"], nudge_id.as_str());

    let after = item(&db, &id).await;
    assert_eq!(after.status, "action");
    assert_eq!(after.waiting_on, Some("human"));
    let nudge = after.nudge.expect("nudge");
    assert_eq!(nudge.event_id, nudge_id, "the nudge stays on the row");
    let answered = nudge.reply.expect("reply");
    assert_eq!(answered.respond, "context");
    assert_eq!(
        answered.body.as_deref(),
        Some("95% is the share under quota.")
    );
    assert_eq!(answered.event_id, replied.event_id);
}

#[tokio::test]
async fn a_reply_to_a_nudge_is_a_thread_reply_that_carries_what_it_said() {
    let db = store("nudge-thread").await;
    let id = ask(&db, SUBJECT).await;
    let nudge_id = nudge(&db, &id, "relevance", None).await.expect("nudge");
    let replied = respond(&db, &id, "relevant", Some("still blocks the release"))
        .await
        .expect("respond");

    let thread = inbox::thread(&db, &id)
        .await
        .expect("thread")
        .expect("some");
    let roles: Vec<(&str, &str)> = thread
        .entries
        .iter()
        .map(|entry| (entry.event_id.as_str(), entry.role))
        .collect();
    assert_eq!(
        roles,
        vec![
            (id.as_str(), "ask"),
            (nudge_id.as_str(), "nudge"),
            (replied.event_id.as_str(), "reply"),
        ]
    );
    let nudge_row = &thread.entries[1];
    assert_eq!(nudge_row.ask_id, id);
    assert_eq!(nudge_row.actor, "human");
    assert_eq!(
        nudge_row.payload.as_ref().expect("payload")["ask"],
        "relevance"
    );
    assert!(nudge_row.respond.is_none());
    let reply_row = &thread.entries[2];
    assert_eq!(reply_row.respond.as_deref(), Some("relevant"));
    assert_eq!(reply_row.body.as_deref(), Some("still blocks the release"));
    let json = serde_json::to_value(&thread.entries[0]).expect("serialise");
    assert!(
        json.get("respond").is_none(),
        "no respond key on an ask row"
    );
}

#[tokio::test]
async fn the_human_may_answer_while_the_agent_is_asked() {
    let db = store("nudge-answer-while-waiting").await;
    let id = ask(&db, SUBJECT).await;
    nudge(&db, &id, "context", None).await.expect("nudge");

    questions::answer(&db, 0, &common::seed::writer("human"), &id, "yes", None)
        .await
        .expect("an answer while the nudge waits");

    let after = item(&db, &id).await;
    assert_eq!(after.status, "resolved");
    assert!(after.waiting_on.is_none(), "a resolved ask waits on no one");
    assert!(after.nudge.is_some(), "the nudge stays on record");
    let err = respond(&db, &id, "context", Some("too late"))
        .await
        .expect_err("a reply after the answer");
    assert_eq!(code(&err), "conflict", "{err}");
    assert!(err.to_string().contains("already answered"), "{err}");
}

#[tokio::test]
async fn a_withdraw_resolves_the_ask_quietly_with_its_reason() {
    let db = store("nudge-withdraw").await;
    let id = ask(&db, SUBJECT).await;
    nudge(&db, &id, "relevance", None).await.expect("nudge");

    let withdrawn = respond(&db, &id, "withdraw", Some("fixed upstream"))
        .await
        .expect("withdraw");
    assert!(withdrawn.resolved);

    let after = item(&db, &id).await;
    assert_eq!(after.status, "resolved");
    assert!(after.waiting_on.is_none());
    let answer = after.answer.clone().expect("answer");
    assert!(answer.withdrawn);
    assert!(!answer.expired);
    assert_eq!(answer.body, None, "a withdraw is not an answer's words");
    assert_eq!(answer.reason.as_deref(), Some("fixed upstream"));
    assert_eq!(answer.event_id, withdrawn.event_id);
    assert_eq!(answer.actor, "agent-one");

    let json = serde_json::to_value(&after.answer).expect("serialise");
    assert_eq!(json["withdrawn"], true);
    assert!(json.get("expired").is_none());
}

#[tokio::test]
async fn a_withdraw_needs_no_nudge_and_resolves_an_approval() {
    let db = store("nudge-withdraw-approval").await;
    let id = approval(&db, "Deploy the migration?", None).await;

    respond(&db, &id, "withdraw", Some("not needed any more"))
        .await
        .expect("an unprompted withdraw");

    let after = item(&db, &id).await;
    assert_eq!(after.status, "resolved");
    assert!(after.decision.is_none(), "a withdraw decides nothing");
    let answer = after.answer.expect("answer");
    assert!(answer.withdrawn);
    assert_eq!(answer.reason.as_deref(), Some("not needed any more"));
}

#[tokio::test]
async fn an_unprompted_reply_is_allowed_and_names_no_nudge() {
    let db = store("nudge-unprompted").await;
    let id = ask(&db, SUBJECT).await;

    let replied = respond(&db, &id, "context", Some("the bench finished at 95%"))
        .await
        .expect("respond");
    let event = events::get(&db, &replied.event_id)
        .await
        .expect("get")
        .expect("event");
    assert!(event.payload.expect("payload")["nudge_id"].is_null());
    let after = item(&db, &id).await;
    assert_eq!(after.waiting_on, Some("human"));
    assert!(after.nudge.is_none(), "no nudge was asked for");
}

#[tokio::test]
async fn a_reply_needs_its_words_where_the_response_calls_for_them() {
    let db = store("nudge-reply-validation").await;
    let id = ask(&db, SUBJECT).await;

    for (response, body) in [
        ("context", None),
        ("context", Some("  ")),
        ("withdraw", None),
        ("withdraw", Some("")),
        ("maybe", Some("x")),
        ("", Some("x")),
    ] {
        let err = respond(&db, &id, response, body)
            .await
            .expect_err("refused");
        assert_eq!(code(&err), "invalid", "{response:?} {body:?}: {err}");
    }
    let long = "x".repeat(2001);
    let err = respond(&db, &id, "context", Some(&long))
        .await
        .expect_err("too long");
    assert_eq!(code(&err), "too_large", "{err}");
    respond(&db, &id, "relevant", None)
        .await
        .expect("relevant takes no body");
}

#[tokio::test]
async fn a_reply_counts_toward_the_agent_run_and_a_nudge_resets_it() {
    let db = store("nudge-run").await;
    let id = ask(&db, SUBJECT).await;

    respond(&db, &id, "context", Some("one"))
        .await
        .expect("first");
    let err = respond(&db, &id, "context", Some("two"))
        .await
        .expect_err("two agent messages in a row");
    assert_eq!(code(&err), "rate_limited", "{err}");

    nudge(&db, &id, "context", None).await.expect("nudge");
    respond(&db, &id, "context", Some("two"))
        .await
        .expect("the human's nudge ends the run");
}

#[tokio::test]
async fn a_nudge_is_refused_where_nothing_could_act_on_it() {
    let db = store("nudge-refusals").await;
    let open = ask(&db, "Still open?").await;
    let answered = ask(&db, "Answered?").await;
    questions::answer(
        &db,
        0,
        &common::seed::writer("human"),
        &answered,
        "yes",
        None,
    )
    .await
    .expect("answer");
    let enrolment = approval(
        &db,
        "Let a machine join?",
        Some(json!({"action": "enrol_request"})),
    )
    .await;
    let finished = events::append(
        &db,
        0,
        &common::seed::writer("agent-one"),
        None,
        NewEvent {
            project_id: "proj".to_string(),
            kind: "finished".to_string(),
            summary: "done".to_string(),
            payload: None,
            needs_action: false,
            thread_id: None,
            session_id: None,
        },
    )
    .await
    .expect("finished");

    let cases = [
        (open.as_str(), "urgent", None, "invalid"),
        (open.as_str(), "", None, "invalid"),
        (open.as_str(), "context", Some("x".repeat(2001)), "invalid"),
        (enrolment.as_str(), "context", None, "invalid"),
        (finished.as_str(), "context", None, "invalid"),
        ("01NOSUCH", "context", None, "not_found"),
        (answered.as_str(), "context", None, "conflict"),
    ];
    for (id, kind, note, expected) in cases {
        let err = nudge(&db, id, kind, note.as_deref())
            .await
            .expect_err("refused");
        assert_eq!(code(&err), expected, "{id} {kind:?}: {err}");
    }
    nudge(&db, &open, "context", Some(&"x".repeat(2000)))
        .await
        .expect("a note at the limit is taken");
}

#[tokio::test]
async fn an_ended_session_takes_a_nudge_and_a_pruned_one_refuses() {
    let db = store("nudge-sessions").await;
    let ended = common::seed::start_session(&db, "proj", "ended", "agent-one")
        .await
        .expect("start");
    let pruned = common::seed::start_session(&db, "proj", "pruned", "agent-one")
        .await
        .expect("start");
    let in_ended = ask_with(&db, "Asked in the ended session", Some(&ended.id), None).await;
    let in_pruned = ask_with(&db, "Asked in the pruned session", Some(&pruned.id), None).await;
    for session in [&ended, &pruned] {
        common::seed::end_session(&db, &session.id, "agent-one", None)
            .await
            .expect("end");
    }
    prune::prune_session(&db, &pruned.id).await.expect("prune");

    nudge(&db, &in_ended, "context", None)
        .await
        .expect("an ended session gets it on resume");
    let err = nudge(&db, &in_pruned, "context", None)
        .await
        .expect_err("refused");
    assert_eq!(code(&err), "conflict", "{err}");
    assert!(err.to_string().contains("pruned"), "{err}");
}

#[tokio::test]
async fn a_nudge_past_the_deadline_is_refused_and_one_before_it_is_not() {
    let db = store("nudge-deadline").await;
    let now = OffsetDateTime::now_utc();
    let past = Deadline::from_request("question", Some(60), None, now - Duration::hours(2))
        .expect("range")
        .expect("deadline");
    let future = Deadline::from_request("question", Some(3600), None, now)
        .expect("range")
        .expect("deadline");
    let closed = ask_with(&db, "Closing", None, Some(past)).await;
    let running = ask_with(&db, "Running", None, Some(future)).await;

    let err = nudge(&db, &closed, "context", None)
        .await
        .expect_err("past its deadline");
    assert_eq!(code(&err), "conflict", "{err}");
    assert!(err.to_string().contains("deadline"), "{err}");

    nudge(&db, &running, "context", None).await.expect("nudge");
    let kept = item(&db, &running).await;
    assert!(
        kept.expires_at.is_some(),
        "the nudge does not pause the deadline"
    );
    assert_eq!(kept.status, "action");
}

#[tokio::test]
async fn the_event_ceiling_applies_to_a_nudge() {
    let db = store("nudge-ceiling").await;
    let id = ask(&db, SUBJECT).await;
    let held = events::count_for_project(&db, "proj").await.expect("count");
    let err = questions::nudge(
        &db,
        held,
        &common::seed::writer("human"),
        &id,
        "context",
        None,
        None,
    )
    .await
    .expect_err("refused at the ceiling");
    assert_eq!(code(&err), "conflict", "{err}");
    assert!(err.to_string().contains("ceiling"), "{err}");
}

#[tokio::test]
async fn a_nudge_and_a_reply_replay_on_their_idempotency_keys() {
    let db = store("nudge-idempotent").await;
    let id = ask(&db, SUBJECT).await;
    let other = ask(&db, "Another ask").await;
    let human = common::seed::writer("human");

    let first = questions::nudge(&db, 0, &human, &id, "context", None, Some("k1"))
        .await
        .expect("nudge");
    let again = questions::nudge(&db, 0, &human, &id, "context", None, Some("k1"))
        .await
        .expect("a replay is not a second nudge");
    assert_eq!(first, again);
    let err = questions::nudge(&db, 0, &human, &other, "context", None, Some("k1"))
        .await
        .expect_err("the key belongs to another ask");
    assert_eq!(code(&err), "invalid", "{err}");

    let agent = common::seed::writer("agent-one");
    let reply = questions::respond(&db, 0, &agent, &id, "context", Some("added"), Some("r1"))
        .await
        .expect("respond");
    let replay = questions::respond(&db, 0, &agent, &id, "context", Some("added"), Some("r1"))
        .await
        .expect("a replay is not a second reply");
    assert_eq!(reply.event_id, replay.event_id);
    assert!(!replay.resolved);
}

#[tokio::test]
async fn a_withdrawn_ask_takes_no_answer_and_a_withdraw_is_never_rate_limited() {
    let db = store("nudge-withdraw-final").await;
    let id = ask(&db, SUBJECT).await;
    respond(&db, &id, "context", Some("one"))
        .await
        .expect("first");

    respond(&db, &id, "withdraw", Some("not needed"))
        .await
        .expect("a withdraw ends the ask even after two agent messages");
    let err = questions::answer(&db, 0, &common::seed::writer("human"), &id, "yes", None)
        .await
        .expect_err("answer after a withdraw");
    assert_eq!(code(&err), "conflict", "{err}");
    let err = nudge(&db, &id, "context", None)
        .await
        .expect_err("nudge after a withdraw");
    assert_eq!(code(&err), "conflict", "{err}");
    let err = respond(&db, &id, "withdraw", Some("again"))
        .await
        .expect_err("a second withdraw");
    assert_eq!(code(&err), "conflict", "{err}");
}

#[tokio::test]
async fn a_reply_is_refused_on_an_enrolment_a_closing_ask_and_a_non_ask() {
    let db = store("nudge-reply-refusals").await;
    let enrolment = approval(
        &db,
        "Let a machine join?",
        Some(json!({"action": "enrol_request"})),
    )
    .await;
    let past = Deadline::from_request(
        "question",
        Some(60),
        None,
        OffsetDateTime::now_utc() - Duration::hours(2),
    )
    .expect("range")
    .expect("deadline");
    let closed = ask_with(&db, "Past its deadline", None, Some(past)).await;
    let finished = events::append(
        &db,
        0,
        &common::seed::writer("agent-one"),
        None,
        NewEvent {
            project_id: "proj".to_string(),
            kind: "finished".to_string(),
            summary: "done".to_string(),
            payload: None,
            needs_action: false,
            thread_id: None,
            session_id: None,
        },
    )
    .await
    .expect("finished");

    for (id, expected) in [
        (enrolment.as_str(), "invalid"),
        (closed.as_str(), "conflict"),
        (finished.as_str(), "invalid"),
        ("01NOSUCH", "not_found"),
    ] {
        let err = respond(&db, id, "relevant", None)
            .await
            .expect_err("refused");
        assert_eq!(code(&err), expected, "{id}: {err}");
    }
}

#[tokio::test]
async fn a_replayed_reply_reports_what_it_did_not_what_was_asked_again() {
    let db = store("nudge-replay-resolved").await;
    let id = ask(&db, SUBJECT).await;
    let agent = common::seed::writer("agent-one");
    let first = questions::respond(&db, 0, &agent, &id, "context", Some("added"), Some("k"))
        .await
        .expect("respond");
    let replay = questions::respond(&db, 0, &agent, &id, "withdraw", Some("x"), Some("k"))
        .await
        .expect("replay");
    assert_eq!(first.event_id, replay.event_id);
    assert!(!replay.resolved, "the stored reply resolved nothing");
}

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
async fn the_owner_nudges_over_http_and_every_read_shows_it() {
    let state = http_state("http-nudge").await;
    let id = ask(&state.db, SUBJECT).await;
    let path = format!("/api/v1/inbox/{id}/nudge");

    let response = call(
        &state,
        "POST",
        &path,
        Some(json!({"ask": "context", "note": "What does 95% mean?", "idempotency_key": "n1"})),
    )
    .await;
    assert_eq!(response.status(), StatusCode::CREATED);
    let event_id = json_body(response).await["event_id"]
        .as_str()
        .expect("event id")
        .to_string();
    let event = events::get(&state.db, &event_id)
        .await
        .expect("get")
        .expect("event");
    assert_eq!(event.kind, "nudge");
    assert_eq!(event.actor, "human");

    let replay = call(
        &state,
        "POST",
        &path,
        Some(json!({"ask": "context", "note": "What does 95% mean?", "idempotency_key": "n1"})),
    )
    .await;
    assert_eq!(replay.status(), StatusCode::CREATED);
    assert_eq!(json_body(replay).await["event_id"], event_id.as_str());

    let got = json_body(call(&state, "GET", &format!("/api/v1/inbox/{id}"), None).await).await;
    assert_eq!(got["waiting_on"], "agent");
    assert_eq!(got["nudge"]["event_id"], event_id.as_str());
    assert_eq!(got["nudge"]["ask"], "context");
    assert_eq!(got["nudge"]["note"], "What does 95% mean?");
    assert!(got["nudge"]["reply"].is_null());

    let listed = json_body(call(&state, "GET", "/api/v1/inbox?status=action", None).await).await;
    assert_eq!(listed["items"][0]["waiting_on"], "agent");

    let thread =
        json_body(call(&state, "GET", &format!("/api/v1/inbox/{id}/thread"), None).await).await;
    let roles: Vec<&str> = thread["entries"]
        .as_array()
        .expect("entries")
        .iter()
        .map(|entry| entry["role"].as_str().expect("role"))
        .collect();
    assert_eq!(roles, ["ask", "nudge"]);

    let home = json_body(call(&state, "GET", "/api/v1/home", None).await).await;
    let waiting = &home["waiting_items"][0];
    assert_eq!(waiting["event_id"], id.as_str());
    assert_eq!(waiting["waiting_on"], "agent");
    assert_eq!(waiting["nudge"]["ask"], "context");

    respond(
        &state.db,
        &id,
        "context",
        Some("95% is the share under quota"),
    )
    .await
    .expect("respond");
    let got = json_body(call(&state, "GET", &format!("/api/v1/inbox/{id}"), None).await).await;
    assert_eq!(got["waiting_on"], "human");
    assert_eq!(got["nudge"]["reply"]["respond"], "context");
    assert_eq!(
        got["nudge"]["reply"]["body"],
        "95% is the share under quota"
    );
    let thread =
        json_body(call(&state, "GET", &format!("/api/v1/inbox/{id}/thread"), None).await).await;
    assert_eq!(thread["entries"][2]["role"], "reply");
    assert_eq!(thread["entries"][2]["respond"], "context");
}

#[tokio::test]
async fn the_nudge_route_speaks_in_problems() {
    let state = http_state("http-nudge-problems").await;
    let open = ask(&state.db, "Still open?").await;
    let waiting = ask(&state.db, "Already nudged?").await;
    nudge(&state.db, &waiting, "context", None)
        .await
        .expect("nudge");
    let answered = ask(&state.db, "Answered?").await;
    questions::answer(
        &state.db,
        0,
        &common::seed::writer("human"),
        &answered,
        "y",
        None,
    )
    .await
    .expect("answer");
    let enrolment = approval(
        &state.db,
        "Let a machine join?",
        Some(json!({"action": "enrol_request"})),
    )
    .await;
    let session = common::seed::start_session(&state.db, "proj", "gone", "agent-one")
        .await
        .expect("start");
    let in_pruned = ask_with(
        &state.db,
        "Asked in a pruned session",
        Some(&session.id),
        None,
    )
    .await;
    common::seed::end_session(&state.db, &session.id, "agent-one", None)
        .await
        .expect("end");
    prune::prune_session(&state.db, &session.id)
        .await
        .expect("prune");
    let past = Deadline::from_request(
        "question",
        Some(60),
        None,
        OffsetDateTime::now_utc() - Duration::hours(2),
    )
    .expect("range")
    .expect("deadline");
    let closed = ask_with(&state.db, "Past its deadline", None, Some(past)).await;

    let finished = events::append(
        &state.db,
        0,
        &common::seed::writer("agent-one"),
        None,
        NewEvent {
            project_id: "proj".to_string(),
            kind: "finished".to_string(),
            summary: "done".to_string(),
            payload: None,
            needs_action: false,
            thread_id: None,
            session_id: None,
        },
    )
    .await
    .expect("finished");

    let long = "x".repeat(2001);
    let cases: Vec<(&str, Option<Value>, StatusCode)> = vec![
        (
            &finished,
            Some(json!({"ask": "context"})),
            StatusCode::BAD_REQUEST,
        ),
        (
            &open,
            Some(json!({"ask": "urgent"})),
            StatusCode::BAD_REQUEST,
        ),
        (&open, Some(json!({"ask": ""})), StatusCode::BAD_REQUEST),
        (&open, Some(json!({"note": "x"})), StatusCode::BAD_REQUEST),
        (
            &open,
            Some(json!({"ask": "context", "note": long})),
            StatusCode::BAD_REQUEST,
        ),
        (
            &enrolment,
            Some(json!({"ask": "context"})),
            StatusCode::BAD_REQUEST,
        ),
        (
            "01NOSUCH",
            Some(json!({"ask": "context"})),
            StatusCode::NOT_FOUND,
        ),
        (
            &answered,
            Some(json!({"ask": "context"})),
            StatusCode::CONFLICT,
        ),
        (
            &waiting,
            Some(json!({"ask": "relevance"})),
            StatusCode::CONFLICT,
        ),
        (
            &in_pruned,
            Some(json!({"ask": "context"})),
            StatusCode::CONFLICT,
        ),
        (
            &closed,
            Some(json!({"ask": "context"})),
            StatusCode::CONFLICT,
        ),
    ];
    for (id, body, status) in cases {
        let response = call(&state, "POST", &format!("/api/v1/inbox/{id}/nudge"), body).await;
        assert_eq!(response.status(), status, "{id}");
        assert!(problem_body(response).await["code"].is_string());
    }
    let after = item(&state.db, &open).await;
    assert!(after.nudge.is_none(), "a refused nudge leaves nothing");

    let response = router((*state).clone())
        .oneshot(request(
            "POST",
            &format!("/api/v1/inbox/{open}/nudge"),
            None,
            Some(json!({"ask": "context"})),
        ))
        .await
        .expect("request");
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
}

#[test]
fn a_phone_may_nudge() {
    use agent_hub::phones::guard::phone_may;
    use axum::http::Method;
    assert!(phone_may(&Method::POST, "/api/v1/inbox/{event_id}/nudge"));
}
