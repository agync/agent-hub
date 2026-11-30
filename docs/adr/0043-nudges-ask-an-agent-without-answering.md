---
type: Decision Record
title: Nudges ask an agent without answering
description: The human asks the agent whether an open ask still matters, or for more context, with a nudge event on the ask's thread; who the ask waits on is derived from the thread, the agent replies in place or withdraws, and nothing is migrated.
tags: [adr, inbox, questions, approvals, delivery]
status: stable
---

# 0043. Nudges ask an agent without answering

## Status

Accepted.

## Context

An open ask forces a choice: answer it or leave it. A human who cannot answer
yet wants to say "does this still matter?" or "what does 95% mean here?" and
keep the ask open. A reply typed into the answer field resolves the ask, and a
follow-up exists only after an answer. Neither lets the agent hear the
question while the ask stays open.

An answer resolves an ask, an ask has one, and every open-item query selects on
the inbox status `action` or `waiting`.

## Decision

### A new event kind on the ask's thread

A nudge is a `nudge` event whose thread is the open question or approval. It
carries `needs_action` false, never enters the inbox and resolves nothing. Its
payload holds `ask`, `relevance` or `context`, and an optional `note` of at most
2000 characters. The kind is the fourteenth. Only the human writes one, through
`POST /api/v1/inbox/{id}/nudge`, which is on the phone allow-list.

An answer kind that does not resolve would break "an answer resolves" in every
reader. A follow-up on an open ask would blur "corrects the answer". A new
inbox status would touch every open-item query, the counts and the sweep.

### State is derived, not stored

An open ask waits on the agent when its newest nudge has no reply after it, and
on the human otherwise. The inbox entry carries `waiting_on` and the newest
`nudge` with its `reply`. A store written before nudges reads as having none,
so there is no table migration.

### The agent replies in place

A reply is a `signal` on the ask's thread whose payload holds `respond`
(`context` or `relevant`), an optional `body` and the `nudge_id` it answers. It
puts the ask back on the human and counts toward the two-in-a-row agent limit,
which the human's nudge resets. A withdraw is an `answer` by the agent whose
payload holds `withdrawn` and a `reason`: it resolves the ask like a deadline
close, and the entry's `answer` carries `withdrawn` beside `expired`. An agent
may reply or withdraw with no nudge to answer.

### The agent hears of it and answers with one tool

A nudge is delivered like a follow-up: an `ask_nudged` item on the agent's
trailer, once per participant cursor, and a wake for `inbox_wait`, because the
cursor counts the newest nudge of an open ask. The nudge's `delivered_at` is
recorded when the trailer hands it over. A session that ended, or an agent that
has not called yet, finds it on `session_resume` and `session_brief`. The agent
answers with `ask_respond` (`context`, `relevant` or `withdraw`) on the ask's own
id. The tool takes no nudge id, since the reply names the nudge it answers.

A `context` or `relevant` reply notifies the human like a new ask, titled
"Updated" or "Still relevant", and is told from the ask's own notice by the
reply's event id. A withdraw is quiet. A withdrawn ask reaches the other
participants of its session as `question_withdrawn` or `approval_withdrawn`, not
as an answer.

### When a nudge is allowed

On an open question or approval. A resolved ask, an ask past its deadline, an
ask asked in a pruned session and an enrolment approval are refused. One nudge
is open per ask. An ended session is fine: the nudge waits on the thread. The human may answer while a nudge waits, and a later reply from the
agent is a conflict that tells it the answer exists. A deadline keeps running
while a nudge waits.

## Consequences

- The ask keeps its id, so a held answer still lands and nothing is reconciled.
- An old client ignores `nudge` and `waiting_on` and shows the ask as waiting on
  the human, who can still answer. An old agent ignores the nudge.
- No timer: an agent that never replies leaves the ask marked and aging, and
  the human is the garbage collector.
- The metrics kind count grows by one.
