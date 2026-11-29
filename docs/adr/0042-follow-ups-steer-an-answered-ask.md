---
type: Decision Record
title: Follow-ups steer an answered ask
description: The human corrects an answer or a decision after it is sent with a follow_up event on the ask's own thread; it reaches the agent on the ask's id through the same cursor as the answer, the newest follow-up wins, and Delivered is best effort.
tags: [adr, inbox, questions, approvals, delivery, notifications]
status: stable
---

# 0042. Follow-ups steer an answered ask

## Status

Accepted.

## Context

An answer or a decision cannot be taken back. A hasty "8080" or an approval
given without a condition stands, and the only way to correct it is to wait
for the agent to ask again or to reach it outside the hub. The human needs to
say "use 9090 instead" on the ask itself, at any time after answering, and the
agent needs to hear it on the path it already reads answers from.

The event store is append-only, an ask has one answer, and an answer resolves
its inbox item in the same transaction. The notification trailer, `inbox_read`,
`inbox_wait` and the harness hooks all find a resolved item by one cursor key:
the newest answer on the ask's thread. An agent session can be live, idle,
ended or pruned, and only a prune forgets the session's attention cursor.

## Decision

### A new event kind on the ask's thread

A follow-up is a `follow_up` event whose thread is the question or approval it
steers. It is append-only, carries `needs_action` false, never enters the
inbox and cannot be answered. Its payload holds the human's `body`, the
`answer_event_id` it steers, and a `quote` of the ask and the answer, so a
reader of the feed sees the whole message. Its summary starts with
`follow-up on "<ask>":`, so a line cut short keeps the instruction.

The recorded answer and decision never change. "Approved" stays on record and
the follow-up carries the steering. The kind is the fourteenth; it is not an
amended answer, which would mutate an append-only row and move no cursor, and
not a second answer, which would break the rule that an ask has one.

### When it is allowed

On any resolved question or approval, answered, decided or expired, whose
session row is kept: live, idle, ended, or none at all. An ask asked in a
session that has since been pruned is refused, because nothing would read the
follow-up. An open ask is answered, not followed up, and an enrolment approval
is refused. There is no time limit, and an ask takes any number of follow-ups.
The body is held to the 2000 characters of a decision note and the project's
event ceiling applies, as it does to an answer. Only the human posts one in
this version, through `POST /api/v1/inbox/{id}/follow-up`; `GET
/api/v1/inbox/{id}` opens any ask, however long ago it was resolved. Both are
on the phone allow-list.

### Delivery reuses the answer path

A follow-up joins the cursor key of its ask: the key is the newest answer or
follow-up on the thread. Every path that brings back an answered item, the
trailer on a tool result, `inbox_read` with `since`, `inbox_wait` and the
hooks' pending block, brings the same ask id back once more. The item carries
`follow_ups`, oldest first, and the trailer line carries kind `follow_up` with
the newest body in its title. An answer and a follow-up the agent has not yet
seen arrive as one line. An ended session keeps its cursor until prune, so it
receives the follow-up when it resumes. `session_brief` lists follow-ups on
the reader's own asks beside its answers.

### Delivered is best effort

When an agent's attention cursor moves past a follow-up, on the trailer of a
tool result, a hook's drain or `notify_wait`, the hub records when, and the
item shows it as `delivered_at` on that follow-up. It means the follow-up was given to the
agent. It does not mean the agent read it or obeyed it.

### The agent contract

The newest follow-up wins where it conflicts with the answer. An agent looks
for follow-ups before an irreversible step that rests on an answer. No reply is
required. The tool descriptions and the `agent-hub` skill say so.

### A follow-up wakes an idle agent sooner

The harness watcher and the OpenCode loop wake an idle agent at most once per
five minutes. A batch that carries a follow-up skips that limit, since a
correction that waits five minutes may arrive after the step it was meant to
stop. `HUB_WAKE=never` still holds: nothing wakes the agent then.

## Consequences

- A correction reaches the agent on the id it already knows, with no new tool
  and no new client field it must learn; strict clients see only additive
  fields.
- A follow-up steers what comes next. It cannot recall a step the agent already
  took, and Delivered says only that it was handed over.
- Tooling that gates only on `decision` does not see a follow-up that says
  stop. The skill documents that the newest follow-up wins.
- The metrics kind count, the feed filter and the subscribable kinds grow by
  one.

## Related

- [0007](0007-async-mailbox-semantics.md) - the async mailbox
  this keeps to
- [0024](0024-notifications-on-the-tool-result.md) - the trailer is a
  nudge; the item is the record
- [0037](0037-harness-plugins-and-session-scoped-delivery.md) - session-scoped
  delivery and the wake limit
- [0041](0041-phones-pair-and-connect-through-tendril.md) - the phone
  allow-list
