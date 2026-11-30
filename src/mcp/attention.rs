//! The caller's own attention queue, drained into the notification trailer.
//!
//! A participant learns here of an answer to a question it or another
//! participant of its session posted, a decision on an approval, a follow-up
//! the human sent on either, a nudge on one that is still open, an ask another
//! participant withdrew, and a comment or page edit that names its session or
//! itself. A server-side cursor per participant and session scope records
//! the newest id shown, so each item is delivered once and an empty read moves
//! nothing.
//!
//! An item belongs to the session it was asked in, and the cursor is kept per
//! session: a call bound to a session is shown that session's items and the
//! items asked outside any session, each against its own cursor. A call bound
//! to no session is shown only the second kind.

use serde_json::{Value, json};

use super::notifications::Entry;
use crate::app::AppState;
use crate::author::ParticipantKey;
use crate::principal::Principal;
use crate::store::events::Event;
use crate::store::inbox::{self, InboxItem};
use crate::store::notifications::{self as cursors, Settle};

/// How many resolved items one read takes from one scope.
///
/// A trailer rides along with an ordinary tool result, so a backlog is
/// delivered a page at a time, oldest first, and the rest waits above the
/// cursor for the next call.
const PAGE: i64 = 50;

/// What one read of the attention queue found: the entries of each scope's
/// page with the compare-and-set that delivering the page makes.
pub(crate) struct Read {
    pub pages: Vec<(Settle, Vec<Entry>)>,
}

/// The caller's attention pages, one per scope, oldest first.
///
/// Each scope is read on its own, so what another scope holds can neither
/// crowd a page nor stand between the cursor and an item. With `consume` the
/// read is [`cursors::attention`], whose settle moves the cursor; without it
/// the read is a peek, which moves nothing.
pub(crate) async fn read(
    state: &AppState,
    principal: &Principal,
    session: Option<&str>,
    after: Option<&str>,
    consume: bool,
) -> crate::Result<Read> {
    let mut read = Read { pages: Vec::new() };
    let Some(key) = principal.participant() else {
        return Ok(read);
    };
    let visible = crate::policy::visibility(&state.db, principal).await?;
    let scopes = session.into_iter().map(Some).chain(std::iter::once(None));
    for scope in scopes {
        let scope_id = scope.unwrap_or_default();
        let page = if consume {
            cursors::attention(&state.db, &key, scope_id, PAGE, visible.as_filter()).await?
        } else {
            cursors::peek(&state.db, &key, scope_id, after, PAGE, visible.as_filter()).await?
        };
        let mut entries: Vec<Entry> = page
            .items
            .iter()
            .filter_map(|item| entry(item, &key))
            .collect();
        entries.extend(page.events.iter().map(event_entry));
        read.pages.push((page.settle, entries));
    }
    Ok(read)
}

/// The trailer line for a comment or page event whose audience names the
/// reader's session or the reader.
fn event_entry(event: &Event) -> Entry {
    Entry {
        item: json!({
            "source": "attention",
            "kind": event.kind,
            "id": event.id,
            "project_id": event.project_id,
            "title": event.summary,
            "at": event.created_at,
            "direct": true,
        }),
        key: event.id.clone(),
    }
}

/// The trailer line for one item, when it is one an agent hears of. `reader`
/// is the participant the line is for.
fn entry(item: &InboxItem, reader: &ParticipantKey) -> Option<Entry> {
    if item.waiting_on.is_some() {
        return nudge_entry(item);
    }
    if let Some(line) = follow_up_entry(item) {
        return Some(line);
    }
    // An ask an agent withdrew is told to the other participants of its
    // session; the one that withdrew it knows.
    if let Some(answer) = item.answer.as_ref().filter(|answer| answer.withdrawn) {
        let author = &answer.author;
        let member = match author.kind {
            crate::author::AuthorKind::Local => Some(crate::author::LOCAL_MEMBER),
            _ => author.member.as_deref(),
        };
        let same_agent = author.kind == crate::author::AuthorKind::Local
            || author.agent.as_deref() == Some(reader.agent.as_str());
        if member == Some(reader.member.as_str()) && same_agent {
            return None;
        }
        return Some(withdrawn_entry(item, answer));
    }
    // A resolution the hub made at a deadline arrives under the same kind
    // as a human's, so an agent handles both on one path, and says it
    // expired in its title and its own flag.
    let (kind, title, at, expired) = match item.kind.as_str() {
        "question" => {
            let answer = item.answer.as_ref()?;
            let title = if answer.expired {
                format!("expired, closed with no answer: {}", item.summary)
            } else {
                format!("answered: {}", item.summary)
            };
            (
                "question_answered",
                title,
                answer.answered_at.clone(),
                answer.expired,
            )
        }
        "approval" => {
            let decision = item.decision.as_ref()?;
            let verb = if decision.decision == "approved" {
                "approved"
            } else {
                "declined"
            };
            let title = if decision.expired {
                format!("expired, {verb}: {}", item.summary)
            } else {
                format!("{verb}: {}", item.summary)
            };
            (
                "approval_decided",
                title,
                decision.decided_at.clone(),
                decision.expired,
            )
        }
        _ => return None,
    };
    let mut line = json!({
        "source": "attention",
        "kind": kind,
        "id": item.event_id,
        "project_id": item.project_id,
        "title": title,
        "at": at,
        "direct": true,
    });
    if expired {
        line["expired"] = Value::Bool(true);
    }
    Some(Entry {
        item: line,
        key: inbox::item_effective_id(item).to_string(),
    })
}

/// The trailer line for a resolved item the human has followed up on. It
/// carries the ask's own id and the newest follow-up, with the instruction at
/// the head of the title so a line cut short keeps it. An answer the agent has
/// not seen yet arrives in the same line: the item carries both.
fn follow_up_entry(item: &InboxItem) -> Option<Entry> {
    let newest = item.follow_ups.last()?;
    let quoted = crate::store::questions::quoted_ask(&item.summary);
    let (ask, expired) = match (item.decision.as_ref(), item.answer.as_ref()) {
        (Some(decision), _) => (
            format!("{} \"{quoted}\"", decision.decision),
            decision.expired,
        ),
        (None, Some(answer)) if answer.expired => (format!("expired \"{quoted}\""), true),
        _ => (format!("\"{quoted}\""), false),
    };
    let mut line = json!({
        "source": "attention",
        "kind": "follow_up",
        "id": item.event_id,
        "project_id": item.project_id,
        "title": format!("follow-up on {ask}: {}", newest.body),
        "at": newest.at,
        "direct": true,
    });
    if expired {
        line["expired"] = Value::Bool(true);
    }
    Some(Entry {
        item: line,
        key: inbox::item_effective_id(item).to_string(),
    })
}

/// The trailer line for an open ask the human nudged and the agent has not yet
/// answered. It carries the ask's own id and what the human wants, with the ask
/// first in the title so a line cut short keeps it. An ask whose nudge a reply
/// already answered says nothing: the cursor passes it.
fn nudge_entry(item: &InboxItem) -> Option<Entry> {
    if item.waiting_on != Some("agent") {
        return None;
    }
    let nudge = item.nudge.as_ref()?;
    let quoted = crate::store::questions::quoted_ask(&item.summary);
    let mut title = match nudge.ask.as_str() {
        "relevance" => format!("still relevant? \"{quoted}\""),
        _ => format!("more context wanted on \"{quoted}\""),
    };
    if nudge.ask == "context"
        && let Some(note) = &nudge.note
    {
        title.push_str(": ");
        title.push_str(note);
    }
    Some(Entry {
        item: json!({
            "source": "attention",
            "kind": "ask_nudged",
            "id": item.event_id,
            "project_id": item.project_id,
            "nudge": nudge.ask,
            "title": title,
            "at": nudge.at,
            "direct": true,
        }),
        key: inbox::item_effective_id(item).to_string(),
    })
}

/// The trailer line for an ask another participant withdrew: its own kind, so
/// it is never read as the human's answer, with the reason in the title.
fn withdrawn_entry(item: &InboxItem, answer: &inbox::Answer) -> Entry {
    let kind = if item.kind == "approval" {
        "approval_withdrawn"
    } else {
        "question_withdrawn"
    };
    let mut title = format!("withdrawn: {}", item.summary);
    if let Some(reason) = &answer.reason {
        title.push_str(": ");
        title.push_str(reason);
    }
    Entry {
        item: json!({
            "source": "attention",
            "kind": kind,
            "id": item.event_id,
            "project_id": item.project_id,
            "title": title,
            "at": answer.answered_at,
            "direct": true,
            "withdrawn": true,
        }),
        key: inbox::item_effective_id(item).to_string(),
    }
}
