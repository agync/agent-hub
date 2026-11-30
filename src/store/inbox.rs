//! The human's inbox: a thin projection over the events that need attention.
//!
//! Finished work lands as `unread`; anything flagged as needing action lands
//! as `action`. An answer resolves the question it replies to.

use serde::Serialize;
use turso::{Connection, Database, Row, Value};

use crate::error::{Error, Result};

/// Inbox statuses.
pub const STATUSES: &[&str] = &["unread", "read", "action", "waiting", "resolved", "cleared"];

/// One inbox entry, joined with its event.
#[derive(Debug, Clone, Serialize)]
pub struct InboxItem {
    pub event_id: String,
    pub project_id: String,
    /// The name the projects list shows, absent when no project row carries
    /// the id. A screen that lists items says where each is from by this.
    pub project_display_name: Option<String>,
    pub kind: String,
    pub actor: String,
    pub summary: String,
    pub payload: Option<serde_json::Value>,
    pub status: String,
    pub created_at: String,
    pub updated_at: String,
    /// How an approval was decided, once it has been.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub decision: Option<Decision>,
    /// How a question was answered, once it has been.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub answer: Option<Answer>,
    /// Later messages from the human on a resolved ask, oldest first. They
    /// correct or narrow the answer or decision; the newest wins where they
    /// disagree.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub follow_ups: Vec<FollowUp>,
    /// The newest nudge the human sent on this ask, with the agent's reply to
    /// it once there is one. Derived from the ask's thread; absent when the
    /// human never nudged.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub nudge: Option<Nudge>,
    /// Who an open ask waits on: `agent` while its newest nudge has no reply,
    /// otherwise `human`. Absent on a resolved ask and on anything that is
    /// not an ask.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub waiting_on: Option<&'static str>,
    /// The earlier ask this one follows from, when it is a linked ask.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub parent: Option<Parent>,
    /// When the asking agent said the item resolves itself, if it set a
    /// deadline. An RFC 3339 UTC stamp in whole seconds.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub expires_at: Option<String>,
    /// What the hub does at the deadline if the item is still open: `approve`
    /// or `decline` for an approval, `close` for a question.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub on_expiry: Option<String>,
    /// The session the item was asked during, when one was in scope, so a
    /// reader can see which run is waiting on the answer.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub session_id: Option<String>,
    /// Who asked it.
    pub author: crate::author::AuthorView,
    /// `hub` for the hub's own act, null for a call.
    pub origin: Option<String>,
}

/// The outcome of an approval, as its inbox entry shows it.
#[derive(Debug, Clone, Serialize)]
pub struct Decision {
    /// `approved` or `declined`.
    pub decision: String,
    /// What the human said with it, when they said anything.
    pub note: Option<String>,
    /// Who decided.
    pub actor: String,
    /// The answer event on the approval's thread that records the decision.
    pub event_id: String,
    pub decided_at: String,
    /// True when no one decided and the deadline did: the hub recorded the
    /// outcome the asking agent named, and `actor` is the hub.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub expired: bool,
    /// Who decided.
    pub author: crate::author::AuthorView,
    /// `hub` when the deadline decided, null for a call.
    pub origin: Option<String>,
}

/// How a question was answered, as its inbox entry shows it.
#[derive(Debug, Clone, Serialize)]
pub struct Answer {
    /// What was written in reply. Null when the question closed at its
    /// deadline with no answer.
    pub body: Option<String>,
    /// Who answered.
    pub actor: String,
    /// The answer event on the question's thread that records the answer.
    pub event_id: String,
    pub answered_at: String,
    /// True when the question closed at its deadline unanswered. The hub
    /// recorded the closure, so `actor` is the hub and `body` is null.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub expired: bool,
    /// True when the asking agent withdrew the ask instead of the human
    /// answering it. `actor` is the agent, `body` is null and `reason` says
    /// why. An approval it withdrew carries this and no decision.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub withdrawn: bool,
    /// Why the agent withdrew the ask, when it did.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    /// Who answered.
    pub author: crate::author::AuthorView,
    /// `hub` when the deadline closed it, null for a call.
    pub origin: Option<String>,
}

/// A follow-up on a resolved ask, as its inbox entry shows it.
#[derive(Debug, Clone, Serialize)]
pub struct FollowUp {
    /// What the human wrote.
    pub body: String,
    /// Who wrote it.
    pub actor: String,
    /// The `follow_up` event on the ask's thread.
    pub event_id: String,
    pub at: String,
    /// When an agent's attention cursor first passed it: the follow-up was
    /// handed to the agent. Best effort; it does not say the agent read or
    /// obeyed it.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub delivered_at: Option<String>,
    /// Who wrote it.
    pub author: crate::author::AuthorView,
}

/// A nudge on an open ask, as its inbox entry shows it: the human asked the
/// agent whether the ask still matters, or for more context, and left the ask
/// open.
#[derive(Debug, Clone, Serialize)]
pub struct Nudge {
    /// The `nudge` event on the ask's thread.
    pub event_id: String,
    /// `relevance` or `context`.
    pub ask: String,
    /// What the human added, when they added anything.
    pub note: Option<String>,
    pub at: String,
    /// Who sent it.
    pub actor: String,
    /// When an agent's attention cursor first passed it. Best effort; it does
    /// not say the agent read or obeyed it.
    pub delivered_at: Option<String>,
    /// The agent's reply, once it has one.
    pub reply: Option<NudgeReply>,
}

/// An agent's reply to a nudge.
#[derive(Debug, Clone, Serialize)]
pub struct NudgeReply {
    /// `context` or `relevant`.
    pub respond: String,
    pub body: Option<String>,
    pub at: String,
    /// The reply's own event on the ask's thread.
    pub event_id: String,
}

/// The `respond` of an agent's reply to a nudge, read from an event of the
/// ask's thread. A withdraw is not one: it is an answer and resolves the ask.
fn respond_of(kind: &str, payload: Option<&serde_json::Value>) -> Option<String> {
    if kind != "signal" {
        return None;
    }
    let respond = payload?.get("respond")?.as_str()?;
    matches!(respond, "context" | "relevant").then(|| respond.to_string())
}

/// The id of the nudge on an ask that no reply has answered yet, read inside
/// the caller's transaction so the check and the write it guards cannot race.
pub(crate) async fn open_nudge_in_tx(conn: &Connection, ask_id: &str) -> Result<Option<String>> {
    let mut rows = conn
        .query(
            "SELECT id, kind, payload FROM events
             WHERE thread_id = ?1 AND kind IN ('nudge', 'signal') ORDER BY id ASC",
            vec![Value::Text(ask_id.to_string())],
        )
        .await
        .map_err(engine)?;
    let mut open = None;
    while let Some(row) = rows.next().await.map_err(engine)? {
        let kind = required_text(&row, 1)?;
        if kind == "nudge" {
            open = Some(required_text(&row, 0)?);
            continue;
        }
        let payload: Option<serde_json::Value> = match text_at(&row, 2)? {
            Some(json) => serde_json::from_str(&json).ok(),
            None => None,
        };
        if respond_of(&kind, payload.as_ref()).is_some() {
            open = None;
        }
    }
    Ok(open)
}

/// The ask a linked ask follows from, as its inbox entry shows it.
#[derive(Debug, Clone, Serialize)]
pub struct Parent {
    pub event_id: String,
    /// The parent's one line. Null when the parent is no longer held.
    pub summary: Option<String>,
}

/// An ask's whole family as the owner reads it, in commit order.
#[derive(Debug, Clone, Serialize)]
pub struct Thread {
    /// The first ask of the family.
    pub event_id: String,
    pub project_id: String,
    pub entries: Vec<ThreadEntry>,
}

/// One message of an ask family.
#[derive(Debug, Clone, Serialize)]
pub struct ThreadEntry {
    pub event_id: String,
    pub kind: String,
    /// `ask`, `linked_ask`, `answer`, `decision`, `follow_up`, `nudge` or
    /// `reply`.
    pub role: &'static str,
    /// The ask of the family this entry belongs to: an ask's own id, or the
    /// ask whose thread the entry sits on.
    pub ask_id: String,
    /// The first ask, on a linked ask.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub parent_id: Option<String>,
    pub summary: String,
    /// The words: an answer's or a follow-up's body, a decision's line, a
    /// nudge's note.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub body: Option<String>,
    /// `context` or `relevant`, on an agent's reply to a nudge.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub respond: Option<String>,
    /// `approved` or `declined`, on a decision.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub decision: Option<String>,
    pub payload: Option<serde_json::Value>,
    /// An ask's inbox status.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub status: Option<String>,
    /// When a follow-up was handed to an agent. Best effort.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub delivered_at: Option<String>,
    pub actor: String,
    pub author: crate::author::AuthorView,
    /// `hub` for the hub's own act, null for a call.
    pub origin: Option<String>,
    pub created_at: String,
}

/// Status counts for the home summary.
#[derive(Debug, Clone, Copy, Serialize)]
pub struct Counts {
    /// Finished work not yet read.
    pub unread: i64,
    /// Items waiting on a decision: action and waiting.
    pub waiting: i64,
}

/// Add an event to the inbox. Called by the event writer in its transaction.
pub async fn project(
    conn: &Connection,
    event_id: &str,
    needs_action: bool,
    created_at: &str,
) -> Result<()> {
    let status = if needs_action { "action" } else { "unread" };
    conn.execute(
        "INSERT OR IGNORE INTO inbox(event_id, status, assigned_to, updated_at)
         VALUES (?1, ?2, 'human', ?3)",
        vec![
            Value::Text(event_id.to_string()),
            Value::Text(status.to_string()),
            Value::Text(created_at.to_string()),
        ],
    )
    .await
    .map_err(engine)?;
    Ok(())
}

/// Count the items that still wait on the human in one project.
///
/// `actor` confines the count to one actor; `None` counts every actor. Only an
/// open item counts, since a resolved item frees its slot and an unread or
/// read item never waited on the human.
pub(crate) async fn open_count(
    conn: &Connection,
    project_id: &str,
    actor: Option<&str>,
) -> Result<i64> {
    let mut sql = String::from(
        "SELECT COUNT(*) FROM inbox i JOIN events e ON e.id = i.event_id
         WHERE i.status IN ('action', 'waiting') AND e.project_id = ?1",
    );
    let mut params = vec![Value::Text(project_id.to_string())];
    if let Some(actor) = actor {
        params.push(Value::Text(actor.to_string()));
        sql.push_str(&format!(" AND e.actor = ?{}", params.len()));
    }
    let mut rows = conn.query(&sql, params).await.map_err(engine)?;
    match rows.next().await.map_err(engine)? {
        Some(row) => row.get::<i64>(0).map_err(engine),
        None => Ok(0),
    }
}

/// Refuse a new open item when it would push a count past its cap.
///
/// Runs inside the writer's immediate transaction, so the count and the insert
/// it guards commit together and a concurrent writer cannot slip past. The
/// per-actor cap runs first, so the message names the narrowest limit.
pub(crate) async fn enforce_open_cap(
    conn: &Connection,
    project_id: &str,
    actor: &str,
    caps: &crate::limits::InboxCaps,
) -> Result<()> {
    if caps.per_actor > 0 {
        let open = open_count(conn, project_id, Some(actor)).await?;
        if open >= caps.per_actor {
            return Err(Error::RateLimited(format!(
                "{actor} already has {open} open items in {project_id}; the per-agent cap is {}",
                caps.per_actor
            )));
        }
    }
    if caps.per_project > 0 {
        let open = open_count(conn, project_id, None).await?;
        if open >= caps.per_project {
            return Err(Error::RateLimited(format!(
                "{project_id} already has {open} open items; the per-project cap is {}",
                caps.per_project
            )));
        }
    }
    Ok(())
}

/// A page of inbox entries with the cursor to poll from.
#[derive(Debug, Clone)]
pub struct InboxPage {
    /// The entries on this page.
    pub items: Vec<InboxItem>,
    /// The newest event this page accounts for: pass it as `since` to poll.
    /// For a resolved entry it is the answer or decision event, so a caller
    /// that has seen the answer is not shown the entry resolved again.
    pub next_since: Option<String>,
}

/// List inbox entries, newest first, optionally filtered.
pub async fn list(
    db: &Database,
    status: Option<&str>,
    project_id: Option<&str>,
    limit: i64,
) -> Result<Vec<InboxItem>> {
    list_visible(db, status, project_id, limit, None).await
}

/// List inbox entries with an optional project confinement.
///
/// `None` means every project (the admin surface). `Some(set)` keeps only
/// entries from those projects; an empty set yields nothing. The entries carry
/// their real status, so this is the human's own view.
pub async fn list_visible(
    db: &Database,
    status: Option<&str>,
    project_id: Option<&str>,
    limit: i64,
    visible: Option<&[String]>,
) -> Result<Vec<InboxItem>> {
    Ok(list_as(
        db,
        status,
        project_id,
        None,
        None,
        limit,
        visible,
        Listing::human(),
    )
    .await?
    .items)
}

/// One inbox entry as the human sees it, however long ago it was resolved.
/// `None` when the event never entered the inbox.
pub async fn get(db: &Database, event_id: &str) -> Result<Option<InboxItem>> {
    let ids = [event_id.to_string()];
    let page = list_as(
        db,
        None,
        None,
        None,
        None,
        1,
        None,
        Listing {
            collapse_read: false,
            scope: Some(AskedIn::Ids(&ids)),
            ascending: false,
            nudged: Nudged::Ignore,
        },
    )
    .await?;
    Ok(page.items.into_iter().next())
}

/// The same listing as an agent may see it.
///
/// Whether the human has read something is the human's business, so the read
/// axis is collapsed: a `read` entry is reported as `unread`, carrying the
/// timestamp it carried before it was read, and `read` is not a status an agent
/// can filter on. An agent therefore sees exactly what it saw before the human
/// opened the item, and cannot poll the inbox to find out when that was.
pub async fn list_for_agent(
    db: &Database,
    status: Option<&str>,
    project_id: Option<&str>,
    limit: i64,
    visible: Option<&[String]>,
) -> Result<Vec<InboxItem>> {
    Ok(
        page_for_agent(db, status, project_id, None, None, limit, visible)
            .await?
            .items,
    )
}

/// A page of the same listing as an agent may see it, with a cursor.
///
/// `actor` keeps only entries written by that actor; `since` keeps only entries
/// whose own event, or the answer or decision that resolved them, is newer than
/// the cursor. The cursor covers the deciding event as well as the item itself,
/// so an answer that arrives after the caller last looked is returned even
/// though the item's own id is older. `next_since` points at the newest such
/// event on the page, or back at `since` when the page is empty, so a poll that
/// sees nothing does not lose its place.
pub async fn page_for_agent(
    db: &Database,
    status: Option<&str>,
    project_id: Option<&str>,
    actor: Option<&str>,
    since: Option<&str>,
    limit: i64,
    visible: Option<&[String]>,
) -> Result<InboxPage> {
    list_as(
        db,
        status,
        project_id,
        actor,
        since,
        limit,
        visible,
        Listing::agent(),
    )
    .await
}

/// Where an item was asked, for a listing confined to one session scope.
#[derive(Debug, Clone, Copy)]
pub(crate) enum AskedIn<'a> {
    /// Asked in this session.
    Session(&'a str),
    /// Asked outside any session. The label-keyed trailer's scope, kept
    /// until that trailer reads [`crate::store::notifications::attention`].
    #[allow(dead_code)]
    Outside,
    /// Asked outside any session by one member's agent, or by the member
    /// with no agent recorded.
    OutsideBy { member: &'a str, agent: &'a str },
    /// These items, whatever their scope.
    Ids(&'a [String]),
}

/// The resolved entries one actor wrote in one session scope, oldest
/// resolution first, from the first one newer than `since`.
///
/// The scope is part of the query, so the page holds only that scope's items
/// and a long run of resolutions in another scope cannot fill it. The order is
/// ascending by the id a cursor counts, so a caller that moves its cursor to
/// the last item returned passes nothing it was not given.
#[allow(dead_code)]
pub(crate) async fn resolved_in_scope(
    db: &Database,
    actor: &str,
    scope: AskedIn<'_>,
    since: Option<&str>,
    limit: i64,
    visible: Option<&[String]>,
) -> Result<InboxPage> {
    list_as(
        db,
        Some("resolved"),
        None,
        Some(actor),
        since,
        limit,
        visible,
        Listing {
            collapse_read: true,
            scope: Some(scope),
            ascending: true,
            nudged: Nudged::Ignore,
        },
    )
    .await
}

/// The resolved entries of one scope whoever asked them, oldest resolution
/// first, from the first one newer than `since`: the participant delivery
/// path.
pub(crate) async fn resolved_in(
    db: &Database,
    scope: AskedIn<'_>,
    since: Option<&str>,
    limit: i64,
    visible: Option<&[String]>,
) -> Result<InboxPage> {
    list_as(
        db,
        Some("resolved"),
        None,
        None,
        since,
        limit,
        visible,
        Listing {
            collapse_read: true,
            scope: Some(scope),
            ascending: true,
            nudged: Nudged::Ignore,
        },
    )
    .await
}

/// What a participant's attention cursor delivers from one scope, oldest
/// first, from the first newer than `since`: the resolved entries, as
/// [`resolved_in`] lists them, and the open asks the human nudged, which the
/// cursor counts by their newest nudge.
pub(crate) async fn attention_in(
    db: &Database,
    scope: AskedIn<'_>,
    since: Option<&str>,
    limit: i64,
    visible: Option<&[String]>,
) -> Result<InboxPage> {
    list_as(
        db,
        Some("resolved"),
        None,
        None,
        since,
        limit,
        visible,
        Listing {
            collapse_read: true,
            scope: Some(scope),
            ascending: true,
            nudged: Nudged::Alongside,
        },
    )
    .await
}

/// The open asks asked in one session that wait on the agent: each carries a
/// nudge no reply has answered. Oldest first.
pub async fn pending_nudges_in_session(
    db: &Database,
    session_id: &str,
    visible: Option<&[String]>,
) -> Result<Vec<InboxItem>> {
    let mut items = list_as(
        db,
        None,
        None,
        None,
        None,
        crate::limits::FEED_LIMIT_MAX,
        visible,
        Listing {
            collapse_read: true,
            scope: Some(AskedIn::Session(session_id)),
            ascending: true,
            nudged: Nudged::Only,
        },
    )
    .await?
    .items;
    items.retain(|item| item.waiting_on == Some("agent"));
    Ok(items)
}

/// How a listing is presented and ordered.
#[derive(Clone, Copy)]
struct Listing<'a> {
    /// Report a read entry as unread, as an agent sees it.
    collapse_read: bool,
    /// Keep only entries asked in one session scope.
    scope: Option<AskedIn<'a>>,
    /// Oldest first by the id a cursor counts, instead of newest first.
    ascending: bool,
    /// Whether an open ask the human nudged is listed.
    nudged: Nudged,
}

/// How a listing treats an open ask the human nudged.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Nudged {
    /// Only what the listing's status asks for.
    Ignore,
    /// An open nudged ask as well as what the status asks for, so a cursor
    /// that counts nudges delivers one.
    Alongside,
    /// Only open nudged asks, whatever the status.
    Only,
}

impl Listing<'_> {
    fn human() -> Self {
        Listing {
            collapse_read: false,
            scope: None,
            ascending: false,
            nudged: Nudged::Ignore,
        }
    }

    fn agent() -> Self {
        Listing {
            collapse_read: true,
            scope: None,
            ascending: false,
            nudged: Nudged::Ignore,
        }
    }
}

/// The condition that an entry is an open ask with a nudge on its thread.
const OPEN_NUDGED: &str = "(i.status IN ('action', 'waiting') AND EXISTS (
         SELECT 1 FROM events n
         WHERE n.kind = 'nudge' AND n.thread_id = e.id AND n.project_id = e.project_id))";

/// A listing with the agent's filters and cursor, shared by the plain list and
/// the page. The parameters are the query the surfaces pass through.
#[allow(clippy::too_many_arguments)]
async fn list_as(
    db: &Database,
    status: Option<&str>,
    project_id: Option<&str>,
    actor: Option<&str>,
    since: Option<&str>,
    limit: i64,
    visible: Option<&[String]>,
    listing: Listing<'_>,
) -> Result<InboxPage> {
    let collapse_read = listing.collapse_read;
    if let Some(status) = status {
        if collapse_read && status == "read" {
            return Err(Error::InvalidArgument(format!(
                "unknown inbox status '{status}'"
            )));
        }
        validate_status(status)?;
    }
    let limit = limit.clamp(1, crate::limits::FEED_LIMIT_MAX);
    if let Some(visible) = visible
        && visible.is_empty()
    {
        return Ok(InboxPage {
            items: Vec::new(),
            next_since: since.map(str::to_string),
        });
    }

    // A read entry reads as unread and keeps the time it entered the inbox, so
    // no column of the answer moves when the human opens it.
    let projection = if collapse_read {
        "CASE WHEN i.status = 'read' THEN 'unread' ELSE i.status END,
                e.created_at,
                CASE WHEN i.status IN ('unread', 'read') THEN e.created_at ELSE i.updated_at END,
                i.expires_at, i.on_expiry, e.session_id, e.author_kind, e.member_id, e.agent, e.origin, (SELECT s.session_name FROM sessions s WHERE s.id = e.session_id)"
    } else {
        "i.status, e.created_at, i.updated_at, i.expires_at, i.on_expiry, e.session_id, e.author_kind, e.member_id, e.agent, e.origin, (SELECT s.session_name FROM sessions s WHERE s.id = e.session_id)"
    };
    // The newest answer, follow-up or nudge on the entry's own thread in the
    // same project. A cursor counts it, so one that arrived after the caller's
    // cursor is seen even though the entry's own id is older. A question has
    // one answer, a follow-up always sorts after it, and a nudge only reaches
    // an ask no answer has closed.
    let effective = "(SELECT MAX(a.id) FROM events a
         WHERE a.kind IN ('answer', 'follow_up', 'nudge') AND a.thread_id = e.id
           AND a.project_id = e.project_id)";
    let mut sql = format!(
        "SELECT e.id, e.project_id, e.kind, e.actor, e.summary, e.payload,
                {projection}, COALESCE({effective}, e.id)
         FROM inbox i JOIN events e ON e.id = i.event_id WHERE 1 = 1"
    );
    let mut params: Vec<Value> = Vec::new();
    if listing.nudged == Nudged::Only {
        sql.push_str(&format!(" AND {OPEN_NUDGED}"));
    } else if let Some(status) = status {
        params.push(Value::Text(status.to_string()));
        // An agent asking for unread work is asking for work the human has not
        // dealt with, which a read entry still is.
        let wanted = if collapse_read && status == "unread" {
            format!("i.status IN (?{}, 'read')", params.len())
        } else {
            format!("i.status = ?{}", params.len())
        };
        if listing.nudged == Nudged::Alongside {
            sql.push_str(&format!(" AND ({wanted} OR {OPEN_NUDGED})"));
        } else {
            sql.push_str(&format!(" AND {wanted}"));
        }
    }
    if let Some(project_id) = project_id {
        params.push(Value::Text(project_id.to_string()));
        sql.push_str(&format!(" AND e.project_id = ?{}", params.len()));
    }
    if let Some(actor) = actor {
        params.push(Value::Text(actor.to_string()));
        sql.push_str(&format!(" AND e.actor = ?{}", params.len()));
    }
    match listing.scope {
        Some(AskedIn::Session(session_id)) => {
            params.push(Value::Text(session_id.to_string()));
            sql.push_str(&format!(" AND e.session_id = ?{}", params.len()));
        }
        Some(AskedIn::Outside) => sql.push_str(" AND e.session_id IS NULL"),
        Some(AskedIn::OutsideBy { member, agent }) => {
            params.push(Value::Text(member.to_string()));
            let m = params.len();
            params.push(Value::Text(agent.to_string()));
            let a = params.len();
            sql.push_str(&format!(
                " AND e.session_id IS NULL AND e.member_id = ?{m} AND (e.agent = ?{a} OR e.agent = '')"
            ));
        }
        Some(AskedIn::Ids(ids)) => {
            if ids.is_empty() {
                sql.push_str(" AND 0");
            } else {
                let mut placeholders = Vec::with_capacity(ids.len());
                for id in ids {
                    params.push(Value::Text(id.clone()));
                    placeholders.push(format!("?{}", params.len()));
                }
                sql.push_str(&format!(" AND e.id IN ({})", placeholders.join(", ")));
            }
        }
        None => {}
    }
    if let Some(visible) = visible {
        let mut placeholders = Vec::with_capacity(visible.len());
        for id in visible {
            params.push(Value::Text(id.clone()));
            placeholders.push(format!("?{}", params.len()));
        }
        sql.push_str(&format!(
            " AND e.project_id IN ({})",
            placeholders.join(", ")
        ));
    }
    if let Some(since) = since {
        params.push(Value::Text(since.to_string()));
        sql.push_str(&format!(
            " AND COALESCE({effective}, e.id) > ?{}",
            params.len()
        ));
    }
    // Ordered by the event id, which is minted in commit order and never
    // changes. Ordering on the entry's update time would let reading an item
    // pull it to the head of the list, above work that is genuinely newer, and
    // would shift the page a limit cuts. A forward poll from a cursor orders by
    // the deciding event instead, so an answered question lands at the head it
    // belongs at, above older entries.
    params.push(Value::Integer(limit));
    let order = if listing.ascending {
        format!("COALESCE({effective}, e.id) ASC")
    } else if since.is_some() {
        format!("COALESCE({effective}, e.id) DESC")
    } else {
        "e.id DESC".to_string()
    };
    sql.push_str(&format!(" ORDER BY {order} LIMIT ?{}", params.len()));

    let conn = super::connect(db)?;
    let mut rows = conn.query(&sql, params).await.map_err(engine)?;
    let mut items = Vec::new();
    let mut keys = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        items.push(item_from_row(&row)?);
        keys.push(required_text(&row, 17)?);
    }
    drop(rows);
    attach_decisions(&conn, &mut items).await?;
    attach_answers(&conn, &mut items).await?;
    attach_follow_ups(&conn, &mut items).await?;
    attach_nudges(&conn, &mut items, Some(&keys)).await?;
    attach_parents(&conn, &mut items).await?;
    // The follow-ups are a second read. One that committed after the page
    // was selected would move its item's cursor key past items the page never
    // saw, so it waits for the next read.
    for (item, key) in items.iter_mut().zip(&keys) {
        item.follow_ups
            .retain(|follow_up| follow_up.event_id.as_str() <= key.as_str());
    }
    name_projects(&conn, &mut items).await?;
    let next_since = match items.first() {
        Some(first) => Some(item_effective_id(first).to_string()),
        None => since.map(str::to_string),
    };
    Ok(InboxPage { items, next_since })
}

/// The event id a cursor counts for one entry.
///
/// It is the entry's own event, or the newest nudge on it, or the answer or
/// decision that resolved it, or the newest follow-up on that: each is minted
/// after the one before and so is always the newer id. A nudge only reaches an
/// open ask, so it never sits beside an answer it could outrank.
pub(crate) fn item_effective_id(item: &InboxItem) -> &str {
    item.follow_ups
        .last()
        .map(|follow_up| follow_up.event_id.as_str())
        .or_else(|| item.answer.as_ref().map(|answer| answer.event_id.as_str()))
        .or_else(|| {
            item.decision
                .as_ref()
                .map(|decision| decision.event_id.as_str())
        })
        .or_else(|| item.nudge.as_ref().map(|nudge| nudge.event_id.as_str()))
        .unwrap_or(item.event_id.as_str())
}

/// Give each item on a page the name of its project, in one read for the page.
///
/// The name is of a project the item already names by id, so a confined
/// listing learns nothing it was not already shown.
async fn name_projects(conn: &Connection, items: &mut [InboxItem]) -> Result<()> {
    let ids: Vec<&str> = items.iter().map(|item| item.project_id.as_str()).collect();
    let names = super::projects::display_names(conn, &ids).await?;
    for item in items.iter_mut() {
        item.project_display_name = names.get(&item.project_id).cloned();
    }
    Ok(())
}

/// The family of the ask `event_id`, which may be the first ask or one of its
/// linked asks: the first ask, its linked asks and every event on their
/// threads, oldest first. `None` when the event is not a question or an
/// approval.
pub async fn thread(db: &Database, event_id: &str) -> Result<Option<Thread>> {
    let conn = super::connect(db)?;
    let Some(link) = crate::store::events::ask_link(&conn, event_id).await? else {
        return Ok(None);
    };
    if !link.is_ask() {
        return Ok(None);
    }
    let root = link.parent_id.unwrap_or_else(|| event_id.to_string());

    let mut rows = conn
        .query(
            &crate::store::events::family_select("e.id"),
            vec![Value::Text(root.clone())],
        )
        .await
        .map_err(engine)?;
    let mut ids = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        ids.push(Value::Text(required_text(&row, 0)?));
    }
    drop(rows);

    let mut params = vec![Value::Text(link.project_id.clone())];
    let holes: Vec<String> = (2..=ids.len() + 1).map(|at| format!("?{at}")).collect();
    params.extend(ids);
    let mut rows = conn
        .query(
            &format!(
                "SELECT e.id, e.kind, e.summary, e.payload, e.thread_id, e.parent_id,
                        e.created_at, i.status, d.delivered_at, e.actor,
                        e.author_kind, e.member_id, e.agent, e.session_id, e.origin,
                        (SELECT s.session_name FROM sessions s WHERE s.id = e.session_id)
                 FROM events e
                 LEFT JOIN inbox i ON i.event_id = e.id
                 LEFT JOIN follow_up_deliveries d ON d.event_id = e.id
                 WHERE e.project_id = ?1 AND e.id IN ({})
                 ORDER BY e.id ASC",
                holes.join(", ")
            ),
            params,
        )
        .await
        .map_err(engine)?;
    let mut entries: Vec<ThreadEntry> = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        let payload: Option<serde_json::Value> = match text_at(&row, 3)? {
            Some(json) => Some(
                serde_json::from_str(&json)
                    .map_err(|err| Error::Engine(format!("stored payload is not JSON: {err}")))?,
            ),
            None => None,
        };
        let id = required_text(&row, 0)?;
        let kind = required_text(&row, 1)?;
        let thread_id = text_at(&row, 4)?;
        let parent_id = text_at(&row, 5)?;
        let on_ask = thread_id.clone().unwrap_or_else(|| id.clone());
        let decided = payload
            .as_ref()
            .and_then(|payload| payload.get("decision"))
            .and_then(serde_json::Value::as_str)
            .map(str::to_string);
        let role = if id == root {
            "ask"
        } else if kind == "question" || kind == "approval" {
            "linked_ask"
        } else if kind == "answer" && decided.is_some() {
            "decision"
        } else if kind == "answer" {
            "answer"
        } else if kind == "follow_up" {
            "follow_up"
        } else if kind == "nudge" {
            "nudge"
        } else {
            "reply"
        };
        let is_ask = role == "ask" || role == "linked_ask";
        let words = if role == "nudge" { "note" } else { "body" };
        entries.push(ThreadEntry {
            ask_id: if is_ask { id.clone() } else { on_ask },
            respond: respond_of(&kind, payload.as_ref()),
            body: payload
                .as_ref()
                .and_then(|payload| payload.get(words))
                .and_then(serde_json::Value::as_str)
                .map(str::to_string),
            decision: if role == "decision" { decided } else { None },
            status: if is_ask { text_at(&row, 7)? } else { None },
            delivered_at: text_at(&row, 8)?,
            actor: required_text(&row, 9)?,
            author: crate::store::events::author_at(&row, 10, 9)?
                .view(text_at(&row, 15)?.as_deref()),
            origin: text_at(&row, 14)?,
            created_at: required_text(&row, 6)?,
            summary: required_text(&row, 2)?,
            event_id: id,
            kind,
            role,
            parent_id,
            payload,
        });
    }
    Ok(Some(Thread {
        event_id: root,
        project_id: link.project_id,
        entries,
    }))
}

/// Give each decided approval on a page its outcome, in one read for the page.
///
/// The decision is the answer event the decision route appends to the
/// approval's thread. It is looked up by the ids of entries already listed,
/// and an answer held by another project is not the entry's own, so a listing
/// shows nothing its confinement did not already allow.
async fn attach_decisions(conn: &Connection, items: &mut [InboxItem]) -> Result<()> {
    let decided: Vec<&str> = items
        .iter()
        .filter(|item| item.kind == "approval" && item.status == "resolved")
        .map(|item| item.event_id.as_str())
        .collect();
    if decided.is_empty() {
        return Ok(());
    }
    let holes: Vec<String> = (1..=decided.len()).map(|at| format!("?{at}")).collect();
    let mut rows = conn
        .query(
            &format!(
                "SELECT thread_id, project_id, id, actor, payload, created_at,
                        author_kind, member_id, agent, session_id, origin FROM events
                 WHERE kind = 'answer' AND thread_id IN ({}) ORDER BY id ASC",
                holes.join(", ")
            ),
            decided
                .iter()
                .map(|id| Value::Text(id.to_string()))
                .collect::<Vec<_>>(),
        )
        .await
        .map_err(engine)?;
    let mut found: Vec<(String, String, Decision)> = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        let payload: serde_json::Value = match text_at(&row, 4)? {
            Some(json) => serde_json::from_str(&json)
                .map_err(|err| Error::Engine(format!("stored payload is not JSON: {err}")))?,
            None => continue,
        };
        let Some(decision) = payload.get("decision").and_then(|value| value.as_str()) else {
            continue;
        };
        let expired = payload.get("expired").and_then(serde_json::Value::as_bool) == Some(true);
        found.push((
            required_text(&row, 0)?,
            required_text(&row, 1)?,
            Decision {
                decision: decision.to_string(),
                note: payload
                    .get("note")
                    .and_then(|value| value.as_str())
                    .map(str::to_string),
                actor: required_text(&row, 3)?,
                event_id: required_text(&row, 2)?,
                decided_at: required_text(&row, 5)?,
                expired,
                author: crate::store::events::author_at(&row, 6, 3)?.view(None),
                origin: text_at(&row, 10)?,
            },
        ));
    }
    for item in items.iter_mut() {
        if item.kind != "approval" || item.status != "resolved" {
            continue;
        }
        item.decision = found
            .iter()
            .find(|(thread, project, _)| *thread == item.event_id && *project == item.project_id)
            .map(|(_, _, decision)| decision.clone());
    }
    Ok(())
}

/// Give each resolved question on a page its answer, in one read for the page.
///
/// The answer is the answer event the question route appends to the question's
/// thread. It is looked up by the ids of entries already listed, and an answer
/// held by another project is not the entry's own, so a listing shows nothing
/// its confinement did not already allow.
async fn attach_answers(conn: &Connection, items: &mut [InboxItem]) -> Result<()> {
    let answered: Vec<&str> = items
        .iter()
        .filter(|item| {
            (item.kind == "question" || item.kind == "approval") && item.status == "resolved"
        })
        .map(|item| item.event_id.as_str())
        .collect();
    if answered.is_empty() {
        return Ok(());
    }
    let holes: Vec<String> = (1..=answered.len()).map(|at| format!("?{at}")).collect();
    let mut rows = conn
        .query(
            &format!(
                "SELECT thread_id, project_id, id, actor, payload, created_at,
                        author_kind, member_id, agent, session_id, origin FROM events
                 WHERE kind = 'answer' AND thread_id IN ({}) ORDER BY id ASC",
                holes.join(", ")
            ),
            answered
                .iter()
                .map(|id| Value::Text(id.to_string()))
                .collect::<Vec<_>>(),
        )
        .await
        .map_err(engine)?;
    let mut found: Vec<(String, String, Answer)> = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        let payload: serde_json::Value = match text_at(&row, 4)? {
            Some(json) => serde_json::from_str(&json)
                .map_err(|err| Error::Engine(format!("stored payload is not JSON: {err}")))?,
            None => continue,
        };
        let expired = payload.get("expired").and_then(serde_json::Value::as_bool) == Some(true);
        let withdrawn = payload
            .get("withdrawn")
            .and_then(serde_json::Value::as_bool)
            == Some(true);
        let body = payload
            .get("body")
            .and_then(|value| value.as_str())
            .map(str::to_string);
        if body.is_none() && !expired && !withdrawn {
            continue;
        }
        found.push((
            required_text(&row, 0)?,
            required_text(&row, 1)?,
            Answer {
                body: if expired || withdrawn { None } else { body },
                actor: required_text(&row, 3)?,
                event_id: required_text(&row, 2)?,
                answered_at: required_text(&row, 5)?,
                expired,
                withdrawn,
                reason: if withdrawn {
                    payload
                        .get("reason")
                        .and_then(|value| value.as_str())
                        .map(str::to_string)
                } else {
                    None
                },
                author: crate::store::events::author_at(&row, 6, 3)?.view(None),
                origin: text_at(&row, 10)?,
            },
        ));
    }
    for item in items.iter_mut() {
        if item.status != "resolved" || (item.kind != "question" && item.kind != "approval") {
            continue;
        }
        // An approval's outcome is its decision; only a withdraw is an answer
        // on one.
        item.answer = found
            .iter()
            .find(|(thread, project, _)| *thread == item.event_id && *project == item.project_id)
            .map(|(_, _, answer)| answer.clone())
            .filter(|answer| item.kind == "question" || answer.withdrawn);
    }
    Ok(())
}

/// Give each resolved ask on a page its follow-ups, oldest first, in one read
/// for the page, with when each was handed to an agent.
///
/// The follow-ups are looked up by the ids of entries already listed, and one
/// held by another project is not the entry's own, so a listing shows nothing
/// its confinement did not already allow.
async fn attach_follow_ups(conn: &Connection, items: &mut [InboxItem]) -> Result<()> {
    let resolved: Vec<&str> = items
        .iter()
        .filter(|item| {
            item.status == "resolved" && (item.kind == "question" || item.kind == "approval")
        })
        .map(|item| item.event_id.as_str())
        .collect();
    if resolved.is_empty() {
        return Ok(());
    }
    let holes: Vec<String> = (1..=resolved.len()).map(|at| format!("?{at}")).collect();
    let mut rows = conn
        .query(
            &format!(
                "SELECT e.thread_id, e.project_id, e.id, e.actor, e.payload, e.created_at,
                        e.author_kind, e.member_id, e.agent, e.session_id, d.delivered_at
                 FROM events e LEFT JOIN follow_up_deliveries d ON d.event_id = e.id
                 WHERE e.kind = 'follow_up' AND e.thread_id IN ({}) ORDER BY e.id ASC",
                holes.join(", ")
            ),
            resolved
                .iter()
                .map(|id| Value::Text(id.to_string()))
                .collect::<Vec<_>>(),
        )
        .await
        .map_err(engine)?;
    let mut found: Vec<(String, String, FollowUp)> = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        let payload: serde_json::Value = match text_at(&row, 4)? {
            Some(json) => serde_json::from_str(&json)
                .map_err(|err| Error::Engine(format!("stored payload is not JSON: {err}")))?,
            None => continue,
        };
        let Some(body) = payload.get("body").and_then(|value| value.as_str()) else {
            continue;
        };
        found.push((
            required_text(&row, 0)?,
            required_text(&row, 1)?,
            FollowUp {
                body: body.to_string(),
                actor: required_text(&row, 3)?,
                event_id: required_text(&row, 2)?,
                at: required_text(&row, 5)?,
                delivered_at: text_at(&row, 10)?,
                author: crate::store::events::author_at(&row, 6, 3)?.view(None),
            },
        ));
    }
    for item in items.iter_mut() {
        item.follow_ups = found
            .iter()
            .filter(|(thread, project, _)| *thread == item.event_id && *project == item.project_id)
            .map(|(_, _, follow_up)| follow_up.clone())
            .collect();
    }
    Ok(())
}

/// Give each ask on a page its newest nudge and, for an open one, who it waits
/// on, in one read for the page.
///
/// Nothing is stored for either: an open ask waits on the agent when its newest
/// nudge has no reply after it, and on the human otherwise. A nudge and a
/// reply are looked up by the ids of entries already listed, and one held by
/// another project is not the entry's own, so a listing shows nothing its
/// confinement did not already allow.
async fn attach_nudges(
    conn: &Connection,
    items: &mut [InboxItem],
    bounds: Option<&[String]>,
) -> Result<()> {
    let asks: Vec<&str> = items
        .iter()
        .filter(|item| item.kind == "question" || item.kind == "approval")
        .map(|item| item.event_id.as_str())
        .collect();
    if asks.is_empty() {
        return Ok(());
    }
    // A page is selected and ordered by each entry's cursor id. A nudge or a
    // reply newer than it committed after the page was selected, and showing it
    // would move the entry's id past items the page never saw, so it waits for
    // the next read.
    let bound_of: std::collections::HashMap<String, String> = match bounds {
        Some(bounds) => items
            .iter()
            .zip(bounds)
            .map(|(item, bound)| (item.event_id.clone(), bound.clone()))
            .collect(),
        None => std::collections::HashMap::new(),
    };
    let holes: Vec<String> = (1..=asks.len()).map(|at| format!("?{at}")).collect();
    let mut rows = conn
        .query(
            &format!(
                "SELECT e.thread_id, e.project_id, e.id, e.kind, e.actor, e.payload,
                        e.created_at, d.delivered_at
                 FROM events e LEFT JOIN follow_up_deliveries d ON d.event_id = e.id
                 WHERE e.kind IN ('nudge', 'signal') AND e.thread_id IN ({}) ORDER BY e.id ASC",
                holes.join(", ")
            ),
            asks.iter()
                .map(|id| Value::Text(id.to_string()))
                .collect::<Vec<_>>(),
        )
        .await
        .map_err(engine)?;
    let mut found: std::collections::HashMap<(String, String), Nudge> =
        std::collections::HashMap::new();
    let mut held_from: std::collections::HashMap<(String, String), String> =
        std::collections::HashMap::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        let kind = required_text(&row, 3)?;
        let payload: Option<serde_json::Value> = match text_at(&row, 5)? {
            Some(json) => Some(
                serde_json::from_str(&json)
                    .map_err(|err| Error::Engine(format!("stored payload is not JSON: {err}")))?,
            ),
            None => None,
        };
        let key = (required_text(&row, 0)?, required_text(&row, 1)?);
        // A nudge past the bound, and any reply after it, wait for the next
        // read; a reply to a nudge inside the bound does not.
        let id = required_text(&row, 2)?;
        if let Some(held) = held_from.get(&key) {
            if id > *held {
                continue;
            }
        } else if kind == "nudge" && bound_of.get(&key.0).is_some_and(|bound| id > *bound) {
            held_from.insert(key, id);
            continue;
        }
        if kind == "nudge" {
            let Some(ask) = payload
                .as_ref()
                .and_then(|payload| payload.get("ask"))
                .and_then(serde_json::Value::as_str)
            else {
                continue;
            };
            found.insert(
                key,
                Nudge {
                    event_id: required_text(&row, 2)?,
                    ask: ask.to_string(),
                    note: payload
                        .as_ref()
                        .and_then(|payload| payload.get("note"))
                        .and_then(serde_json::Value::as_str)
                        .map(str::to_string),
                    at: required_text(&row, 6)?,
                    actor: required_text(&row, 4)?,
                    delivered_at: text_at(&row, 7)?,
                    reply: None,
                },
            );
        } else if let Some(respond) = respond_of(&kind, payload.as_ref())
            && let Some(nudge) = found.get_mut(&key)
            && nudge.reply.is_none()
        {
            nudge.reply = Some(NudgeReply {
                respond,
                body: payload
                    .as_ref()
                    .and_then(|payload| payload.get("body"))
                    .and_then(serde_json::Value::as_str)
                    .map(str::to_string),
                at: required_text(&row, 6)?,
                event_id: required_text(&row, 2)?,
            });
        }
    }
    for item in items.iter_mut() {
        if item.kind != "question" && item.kind != "approval" {
            continue;
        }
        item.nudge = found
            .get(&(item.event_id.clone(), item.project_id.clone()))
            .cloned();
        item.waiting_on = if item.status == "action" || item.status == "waiting" {
            let asked = item
                .nudge
                .as_ref()
                .is_some_and(|nudge| nudge.reply.is_none());
            Some(if asked { "agent" } else { "human" })
        } else {
            None
        };
    }
    Ok(())
}

/// Give each linked ask on a page the ask it follows from, in one read for the
/// page. A parent is always in the linked ask's own project.
async fn attach_parents(conn: &Connection, items: &mut [InboxItem]) -> Result<()> {
    let asks: Vec<&str> = items
        .iter()
        .filter(|item| item.kind == "question" || item.kind == "approval")
        .map(|item| item.event_id.as_str())
        .collect();
    if asks.is_empty() {
        return Ok(());
    }
    let holes: Vec<String> = (1..=asks.len()).map(|at| format!("?{at}")).collect();
    let mut rows = conn
        .query(
            &format!(
                "SELECT e.id, e.parent_id, p.summary FROM events e
                 LEFT JOIN events p ON p.id = e.parent_id AND p.project_id = e.project_id
                 WHERE e.parent_id IS NOT NULL AND e.id IN ({})",
                holes.join(", ")
            ),
            asks.iter()
                .map(|id| Value::Text(id.to_string()))
                .collect::<Vec<_>>(),
        )
        .await
        .map_err(engine)?;
    let mut found: Vec<(String, Parent)> = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        found.push((
            required_text(&row, 0)?,
            Parent {
                event_id: required_text(&row, 1)?,
                summary: text_at(&row, 2)?,
            },
        ));
    }
    for item in items.iter_mut() {
        item.parent = found
            .iter()
            .find(|(id, _)| *id == item.event_id)
            .map(|(_, parent)| parent.clone());
    }
    Ok(())
}

/// Record that the follow-ups with these ids were handed to an agent, keeping
/// the first time each was. Runs inside the settle that moved the cursor past
/// them.
pub(crate) async fn record_delivered_in_tx(conn: &Connection, ids: &[String]) -> Result<()> {
    let at = crate::store::now_rfc3339();
    for id in ids {
        conn.execute(
            "INSERT OR IGNORE INTO follow_up_deliveries(event_id, delivered_at) VALUES (?1, ?2)",
            vec![Value::Text(id.clone()), Value::Text(at.clone())],
        )
        .await
        .map_err(engine)?;
    }
    Ok(())
}

/// The newest items that still wait on the human, across every project.
///
/// This is the human's own view, so it is not confined. The count of the whole
/// queue is [`counts`]; this is only the head of it.
pub async fn open_items(db: &Database, limit: i64) -> Result<Vec<InboxItem>> {
    let limit = limit.clamp(1, crate::limits::FEED_LIMIT_MAX);
    let conn = super::connect(db)?;
    let mut rows = conn
        .query(
            "SELECT e.id, e.project_id, e.kind, e.actor, e.summary, e.payload,
                    i.status, e.created_at, i.updated_at, i.expires_at, i.on_expiry,
                    e.session_id, e.author_kind, e.member_id, e.agent, e.origin, (SELECT s.session_name FROM sessions s WHERE s.id = e.session_id)
             FROM inbox i JOIN events e ON e.id = i.event_id
             WHERE i.status IN ('action', 'waiting')
             ORDER BY e.id DESC LIMIT ?1",
            vec![Value::Integer(limit)],
        )
        .await
        .map_err(engine)?;
    let mut items = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        items.push(item_from_row(&row)?);
    }
    drop(rows);
    attach_nudges(&conn, &mut items, None).await?;
    attach_parents(&conn, &mut items).await?;
    name_projects(&conn, &mut items).await?;
    Ok(items)
}

/// The status of an inbox entry, if it is tracked there.
///
/// Reads inside a caller's transaction so a status check and the write it
/// guards cannot race a concurrent writer.
pub(crate) async fn status_in_tx(conn: &Connection, event_id: &str) -> Result<Option<String>> {
    let mut rows = conn
        .query(
            "SELECT status FROM inbox WHERE event_id = ?1",
            vec![Value::Text(event_id.to_string())],
        )
        .await
        .map_err(engine)?;
    match rows.next().await.map_err(engine)? {
        Some(row) => match row.get_value(0).map_err(engine)? {
            Value::Text(status) => Ok(Some(status)),
            other => Err(Error::Engine(format!(
                "expected text in an inbox column, found {other:?}"
            ))),
        },
        None => Ok(None),
    }
}

/// The two statuses the human's read verb moves between.
///
/// Read state is one axis and waiting on the human is another. An item that
/// waits, or one already resolved, carries no read state at all: marking an
/// approval read must not take it out of what waits on the human.
const READ_AXIS: &[&str] = &["unread", "read"];

/// What a read or unread call left behind.
#[derive(Debug, Clone, Serialize)]
pub struct ReadState {
    pub event_id: String,
    /// The status the entry carries now.
    pub status: String,
    /// Whether this call moved it. False when the entry was already there and
    /// false when it carries no read state.
    pub changed: bool,
}

/// Mark one inbox entry read.
pub async fn mark_read(db: &Database, event_id: &str) -> Result<ReadState> {
    set_read(db, event_id, "read").await
}

/// Mark one inbox entry unread.
pub async fn mark_unread(db: &Database, event_id: &str) -> Result<ReadState> {
    set_read(db, event_id, "unread").await
}

/// Move one entry along the read axis, leaving every other status alone.
///
/// The read and the write share an immediate transaction, so the status a
/// decision was made on is the status that is written over.
async fn set_read(db: &Database, event_id: &str, target: &str) -> Result<ReadState> {
    let tx = super::begin_write(db).await?;
    let current = status_in_tx(&tx, event_id)
        .await?
        .ok_or_else(|| Error::NotFound(format!("event {event_id} has no inbox entry to read")))?;
    if !READ_AXIS.contains(&current.as_str()) || current == target {
        return Ok(ReadState {
            event_id: event_id.to_string(),
            status: current,
            changed: false,
        });
    }
    set_status_in_tx(&tx, event_id, target).await?;
    tx.commit().await.map_err(engine)?;
    Ok(ReadState {
        event_id: event_id.to_string(),
        status: target.to_string(),
        changed: true,
    })
}

/// Mark every unread entry read, optionally within one project, and return how
/// many moved. Entries waiting on the human are left where they are.
pub async fn mark_all_read(db: &Database, project_id: Option<&str>) -> Result<i64> {
    let _turn = super::write_turn().await?;
    let conn = super::connect(db)?;
    let mut sql =
        String::from("UPDATE inbox SET status = 'read', updated_at = ?1 WHERE status = 'unread'");
    let mut params = vec![Value::Text(crate::store::now_rfc3339())];
    if let Some(project_id) = project_id {
        params.push(Value::Text(project_id.to_string()));
        sql.push_str(&format!(
            " AND event_id IN (SELECT id FROM events WHERE project_id = ?{})",
            params.len()
        ));
    }
    let moved = conn.execute(&sql, params).await.map_err(engine)?;
    Ok(moved as i64)
}

/// Set an inbox entry's status.
pub async fn set_status(db: &Database, event_id: &str, status: &str) -> Result<()> {
    let _turn = super::write_turn().await?;
    let conn = super::connect(db)?;
    if status_in_tx(&conn, event_id).await?.is_none() {
        return Err(Error::NotFound(format!(
            "event {event_id} has no inbox entry to update"
        )));
    }
    set_status_in_tx(&conn, event_id, status).await
}

/// Set an inbox entry's status inside a caller's transaction.
pub(crate) async fn set_status_in_tx(
    conn: &Connection,
    event_id: &str,
    status: &str,
) -> Result<()> {
    validate_status(status)?;
    conn.execute(
        "UPDATE inbox SET status = ?1, updated_at = ?2 WHERE event_id = ?3",
        vec![
            Value::Text(status.to_string()),
            Value::Text(crate::store::now_rfc3339()),
            Value::Text(event_id.to_string()),
        ],
    )
    .await
    .map_err(engine)?;
    Ok(())
}

/// Count unread and waiting items.
pub async fn counts(db: &Database) -> Result<Counts> {
    let conn = super::connect(db)?;
    let mut rows = conn
        .query("SELECT status, COUNT(*) FROM inbox GROUP BY status", ())
        .await
        .map_err(engine)?;
    let mut counts = Counts {
        unread: 0,
        waiting: 0,
    };
    while let Some(row) = rows.next().await.map_err(engine)? {
        let status = match row.get_value(0).map_err(engine)? {
            Value::Text(status) => status,
            _ => continue,
        };
        let count = match row.get_value(1).map_err(engine)? {
            Value::Integer(count) => count,
            _ => 0,
        };
        match status.as_str() {
            "unread" => counts.unread += count,
            "action" | "waiting" => counts.waiting += count,
            _ => {}
        }
    }
    Ok(counts)
}

/// What the hub does to an item still open when its deadline passes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OnExpiry {
    /// Record the approval as approved.
    Approve,
    /// Record the approval as declined.
    Decline,
    /// Close the question with no answer.
    Close,
}

impl OnExpiry {
    /// The stored and wire spelling.
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Approve => "approve",
            Self::Decline => "decline",
            Self::Close => "close",
        }
    }

    fn parse(text: &str) -> Option<Self> {
        match text {
            "approve" => Some(Self::Approve),
            "decline" => Some(Self::Decline),
            "close" => Some(Self::Close),
            _ => None,
        }
    }
}

/// A deadline the asking agent set on one open item.
///
/// This is not retention: nothing expires unless the agent that asked said it
/// can only wait so long, and then only that one item resolves.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Deadline {
    /// When the item resolves itself if it is still open.
    pub expires_at: time::OffsetDateTime,
    /// What the hub records then.
    pub on_expiry: OnExpiry,
}

impl Deadline {
    /// Read the deadline an agent asked for on an item of `kind`.
    ///
    /// `expires_in_seconds` is counted from `now` and must fall within
    /// [`crate::limits::DEADLINE_SECS_MIN`] and
    /// [`crate::limits::DEADLINE_SECS_MAX`]. An approval names `approve` or
    /// `decline` and declines by default, the safe outcome; a question closes
    /// with no answer and takes no outcome. Anything else is refused, so a
    /// mistaken call learns why rather than getting a deadline it did not
    /// mean.
    pub fn from_request(
        kind: &str,
        expires_in_seconds: Option<u64>,
        on_expiry: Option<&str>,
        now: time::OffsetDateTime,
    ) -> Result<Option<Self>> {
        let Some(seconds) = expires_in_seconds else {
            if on_expiry.is_some() {
                return Err(Error::InvalidArgument(
                    "on_expiry needs expires_in_seconds".to_string(),
                ));
            }
            return Ok(None);
        };
        let (min, max) = (
            crate::limits::DEADLINE_SECS_MIN,
            crate::limits::DEADLINE_SECS_MAX,
        );
        if !(min..=max).contains(&seconds) {
            return Err(Error::InvalidArgument(format!(
                "expires_in_seconds must be between {min} and {max}, got {seconds}"
            )));
        }
        let on_expiry = match (kind, on_expiry) {
            ("approval", None) => OnExpiry::Decline,
            ("approval", Some("approve")) => OnExpiry::Approve,
            ("approval", Some("decline")) => OnExpiry::Decline,
            ("approval", Some(other)) => {
                return Err(Error::InvalidArgument(format!(
                    "on_expiry must be approve or decline, got '{other}'"
                )));
            }
            ("question", None) => OnExpiry::Close,
            ("question", Some(_)) => {
                return Err(Error::InvalidArgument(
                    "a question closes unanswered at its deadline and takes no on_expiry"
                        .to_string(),
                ));
            }
            (other, _) => {
                return Err(Error::InvalidArgument(format!(
                    "only a question or an approval can carry a deadline, not a {other}"
                )));
            }
        };
        let seconds = i64::try_from(seconds).unwrap_or(i64::MAX);
        Ok(Some(Self {
            expires_at: now + time::Duration::seconds(seconds),
            on_expiry,
        }))
    }
}

/// An instant as a deadline is stored: RFC 3339 in UTC to the whole second,
/// so every stored stamp has one length and a text comparison orders them.
pub(crate) fn deadline_stamp(at: time::OffsetDateTime) -> String {
    at.to_offset(time::UtcOffset::UTC)
        .replace_nanosecond(0)
        .unwrap_or(at)
        .format(&time::format_description::well_known::Rfc3339)
        .unwrap_or_default()
}

/// Give a freshly written open item its deadline, inside the writer's
/// transaction.
pub(crate) async fn set_deadline_in_tx(
    conn: &Connection,
    event_id: &str,
    deadline: &Deadline,
) -> Result<()> {
    conn.execute(
        "UPDATE inbox SET expires_at = ?1, on_expiry = ?2 WHERE event_id = ?3",
        vec![
            Value::Text(deadline_stamp(deadline.expires_at)),
            Value::Text(deadline.on_expiry.as_str().to_string()),
            Value::Text(event_id.to_string()),
        ],
    )
    .await
    .map_err(engine)?;
    Ok(())
}

/// The outcome an open item's deadline names, when the deadline has passed
/// at `now`. `None` when the item has no deadline, is not open, or still has
/// time. Reads inside the caller's transaction, so the check and the write it
/// guards cannot race.
pub(crate) async fn due_in_tx(
    conn: &Connection,
    event_id: &str,
    now: time::OffsetDateTime,
) -> Result<Option<OnExpiry>> {
    let mut rows = conn
        .query(
            "SELECT on_expiry FROM inbox
             WHERE event_id = ?1 AND status IN ('action', 'waiting')
               AND expires_at IS NOT NULL AND expires_at <= ?2",
            vec![
                Value::Text(event_id.to_string()),
                Value::Text(deadline_stamp(now)),
            ],
        )
        .await
        .map_err(engine)?;
    match rows.next().await.map_err(engine)? {
        Some(row) => Ok(text_at(&row, 0)?.as_deref().and_then(OnExpiry::parse)),
        None => Ok(None),
    }
}

/// The open items whose deadline has passed at `now`, oldest deadline first.
///
/// The index on `expires_at` keeps this to the due rows, so a sweep that finds
/// nothing costs one short range read.
pub(crate) async fn due_items(
    conn: &Connection,
    now: time::OffsetDateTime,
    limit: i64,
) -> Result<Vec<String>> {
    let mut rows = conn
        .query(
            "SELECT event_id FROM inbox
             WHERE expires_at IS NOT NULL AND expires_at <= ?1
               AND status IN ('action', 'waiting')
             ORDER BY expires_at ASC LIMIT ?2",
            vec![Value::Text(deadline_stamp(now)), Value::Integer(limit)],
        )
        .await
        .map_err(engine)?;
    let mut due = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        due.push(required_text(&row, 0)?);
    }
    Ok(due)
}

/// The most notice an open item gets before its deadline.
pub const DEADLINE_WARNING_MAX: time::Duration = time::Duration::minutes(10);

/// An open item close to its deadline, marked as warned.
#[derive(Debug, Clone)]
pub struct NearDeadline {
    pub event_id: String,
    pub project_id: String,
    pub kind: String,
    pub summary: String,
    pub session_id: Option<String>,
    /// Whole minutes until the deadline, at least one.
    pub due_in_mins: i64,
}

/// Mark and return every open item whose deadline is close and that has not
/// been warned about.
///
/// An item is close when what is left of its window is at most the lesser of
/// [`DEADLINE_WARNING_MAX`] and half the window, so an item given a minute is
/// warned at thirty seconds rather than as it is asked. The read is a plain
/// read, so a sweep that finds nothing takes no write turn; the mark is set
/// only where it is still unset, so each item is warned about once, across
/// restarts too.
pub async fn warn_near_deadline(
    db: &Database,
    now: time::OffsetDateTime,
) -> Result<Vec<NearDeadline>> {
    let near = {
        let conn = super::connect(db)?;
        near_deadline(&conn, now).await?
    };
    if near.is_empty() {
        return Ok(near);
    }
    let stamp = deadline_stamp(now);
    let tx = super::begin_write(db).await?;
    let mut marked = Vec::new();
    for item in near {
        let changed = tx
            .execute(
                "UPDATE inbox SET warned_at = ?2 WHERE event_id = ?1 AND warned_at IS NULL",
                vec![
                    Value::Text(item.event_id.clone()),
                    Value::Text(stamp.clone()),
                ],
            )
            .await
            .map_err(engine)?;
        if changed > 0 {
            marked.push(item);
        }
    }
    tx.commit().await.map_err(engine)?;
    Ok(marked)
}

async fn near_deadline(conn: &Connection, now: time::OffsetDateTime) -> Result<Vec<NearDeadline>> {
    let mut rows = conn
        .query(
            "SELECT i.event_id, e.project_id, e.kind, e.summary, e.session_id, e.created_at, i.expires_at
               FROM inbox i JOIN events e ON e.id = i.event_id
              WHERE i.expires_at IS NOT NULL AND i.expires_at <= ?1 AND i.expires_at > ?2
                AND i.warned_at IS NULL AND i.status IN ('action', 'waiting')
              ORDER BY i.expires_at ASC LIMIT 100",
            vec![
                Value::Text(deadline_stamp(now + DEADLINE_WARNING_MAX)),
                Value::Text(deadline_stamp(now)),
            ],
        )
        .await
        .map_err(engine)?;
    let parse = |stamp: &str| {
        time::OffsetDateTime::parse(stamp, &time::format_description::well_known::Rfc3339).ok()
    };
    let mut near = Vec::new();
    while let Some(row) = rows.next().await.map_err(engine)? {
        let (Some(created), Some(expires)) = (
            parse(&required_text(&row, 5)?),
            parse(&required_text(&row, 6)?),
        ) else {
            continue;
        };
        let lead = DEADLINE_WARNING_MAX.min((expires - created) / 2);
        let left = expires - now;
        if left > lead {
            continue;
        }
        near.push(NearDeadline {
            event_id: required_text(&row, 0)?,
            project_id: required_text(&row, 1)?,
            kind: required_text(&row, 2)?,
            summary: required_text(&row, 3)?,
            session_id: text_at(&row, 4)?,
            due_in_mins: ((left.whole_seconds() + 59) / 60).max(1),
        });
    }
    Ok(near)
}

fn item_from_row(row: &Row) -> Result<InboxItem> {
    let payload = match text_at(row, 5)? {
        Some(json) => Some(
            serde_json::from_str(&json)
                .map_err(|err| Error::Engine(format!("stored payload is not JSON: {err}")))?,
        ),
        None => None,
    };
    Ok(InboxItem {
        event_id: required_text(row, 0)?,
        project_id: required_text(row, 1)?,
        kind: required_text(row, 2)?,
        actor: required_text(row, 3)?,
        summary: required_text(row, 4)?,
        payload,
        status: required_text(row, 6)?,
        created_at: required_text(row, 7)?,
        updated_at: required_text(row, 8)?,
        decision: None,
        answer: None,
        follow_ups: Vec::new(),
        nudge: None,
        waiting_on: None,
        parent: None,
        project_display_name: None,
        expires_at: text_at(row, 9)?,
        on_expiry: text_at(row, 10)?,
        session_id: text_at(row, 11)?,
        author: crate::author::Author::from_columns(
            text_at(row, 12)?.as_deref(),
            text_at(row, 13)?.as_deref(),
            text_at(row, 14)?.as_deref(),
            text_at(row, 11)?.as_deref(),
            &required_text(row, 3)?,
        )
        .view(text_at(row, 16)?.as_deref()),
        origin: text_at(row, 15)?,
    })
}

fn validate_status(status: &str) -> Result<()> {
    if STATUSES.contains(&status) {
        Ok(())
    } else {
        Err(Error::InvalidArgument(format!(
            "unknown inbox status '{status}'"
        )))
    }
}

fn required_text(row: &Row, index: usize) -> Result<String> {
    text_at(row, index)?.ok_or_else(|| Error::Engine("inbox row is missing a column".to_string()))
}

fn text_at(row: &Row, index: usize) -> Result<Option<String>> {
    match row.get_value(index).map_err(engine)? {
        Value::Text(text) => Ok(Some(text)),
        Value::Null => Ok(None),
        other => Err(Error::Engine(format!(
            "expected text in an inbox column, found {other:?}"
        ))),
    }
}

fn engine(err: turso::Error) -> Error {
    Error::Engine(err.to_string())
}
