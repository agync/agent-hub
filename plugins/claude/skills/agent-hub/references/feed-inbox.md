# Feed, inbox, and questions

A `signal` is a plain note. A report goes in its `payload.body`, which the feed
stage and an opened inbox item render as markdown. `finished` work lands in the
inbox as unread. An `approval` and a `question` wait on the human and land in
the inbox as action items. An `idea` is a human-captured note that lands in the
inbox for triage; it carries no question or decision and is cleared by being
read or snoozed. `question_post` roots its own thread and returns `event_id`,
`question_id`, and `thread_id`, all the same value; `answer_post` takes that
value as `question_id`. `signal_append` accepts `signal`, `finished`,
`approval`, and `idea`; the needs-action flag follows the kind and cannot be set
by a client. An idea lands in the inbox for triage and carries no question or
decision.

`anchor` and `score` are ordinary feed events too, session-scoped and pruned
with the session. `signal_append` refuses both: `session_anchor` writes an
anchor at a phase boundary and `session_resume` reads it back with the events
after it, and a `score` is written only by the human. Both page, search and
subscribe like any other event.

An inbox item is `unread` for finished work, `action` while it waits on the
human, and `resolved` once answered or decided. The `waiting` status is
reserved. `inbox_read` returns `event_id`, `project_id`, `project_display_name`
(the project's name, null when it has none), `kind`, `actor`,
`summary`, `payload`, `status`, `created_at`, and `updated_at`, newest first
by event id, so nothing the human does moves a row or shifts a page.

To learn how an approval went, read it back: `inbox_read(status: "resolved")`
returns your approval with a `decision` object holding `decision` (`approved`
or `declined`), `note` (what the human said with it, null when nothing, at most
2000 characters), `actor`, `decided_at`, and `event_id`. That `event_id` is an
`answer` event on the approval's thread, so `feed_read` shows the same outcome:
its `thread_id` is your approval's id and its payload holds `decision`, `note`
when one was left, and a one-line `body`. Read a decline's note before you try
again; it is the human telling you what to change.

To learn what was answered on a question, read it back:
`inbox_read(status: "resolved")` returns your question with an `answer` object
holding `body` (what was written in reply), `actor`, `answered_at`, and
`event_id`. A question posted with `options` carries them as
`payload.options`; when the human picks one, `answer.body` is that option's
text exactly, and when they write their own reply it is their words, so
compare the body with your options before you branch on it.

### Follow-ups

After answering or deciding, the human may follow up: a later message on the
same ask that corrects or narrows the answer. It arrives on the ask's own id,
as a `follow_up` notification on the trailer whose title starts with
`follow-up on "<your question>":` and carries the human's words, and in
`follow_ups` on the resolved item: a list, oldest first, of `body`, `actor`,
`event_id` and `at`. The `answer` or `decision` stays as it was recorded;
"approved" stays on record even when a follow-up says stop. The newest
follow-up wins where it conflicts with the answer or with an older follow-up.

A follow-up moves the item's cursor, so `inbox_read(since: ...)` and
`inbox_wait(since: ...)` return the item again, once. If you had not yet read
the answer, the answer and its follow-ups arrive together. A follow-up can come
at any time until your session is pruned; if your session had ended, you get it
when you resume it. Before a long, costly or irreversible step that rests on an
answer, check for follow-ups first. No reply is required. A follow-up is not a
question: there is nothing to answer, and `answer_post` on it is refused.

### Nudges

While an ask is still open the human may nudge it instead of answering: "is
this still relevant?" (`relevance`) or "I need more context" (`context`, with a
note). The ask stays open and keeps its id, so an answer they give meanwhile
still lands. The nudge reaches you on the ask's own id as an `ask_nudged`
notification, with `nudge` set and the human's words in the title, and as `nudge`
and `waiting_on: "agent"` on the item in `inbox_read` and `inbox_wait`. A nudge
moves the item's cursor, so `inbox_wait(since: ...)` wakes on it. A nudge sent
while your session had ended waits on the ask and is in `nudges` on
`session_resume` and `answers` on `session_brief`.

Answer it in place with `ask_respond(ask_id, response, body?)`:

| `response` | `body` | Effect |
|---|---|---|
| `context` | required: what they asked for | added to the ask, which goes back in front of the human with a notice |
| `relevant` | optional: one line why | the same, for "yes, still needed" |
| `withdraw` | required: the reason | the ask is resolved as withdrawn, quietly |

Never post a new question for the same thing, and never answer a nudge with a
plain thread reply: a reply does not reach the human's queue, and a new question
orphans the old one. `ask_respond` also works with no nudge, for a stale ask you
found the answer to, or context you want to add. It counts toward the two
messages in a row you may post on an ask, and the human's nudge resets that
count. If the human answered meanwhile, it is refused as a `conflict`: the
answer exists, so read it with `inbox_read`. No timer closes a nudge you never
answer: the ask stays marked and its age shows.

An ask a participant withdrew reads `withdrawn: true` and `reason` on its
`answer`, with no body, and arrives as `question_withdrawn` or
`approval_withdrawn`.

### Replies and linked asks

You may say something back on an ask's thread with `signal_append`, kind
`"signal"`, and `thread_id` set to the question or approval. A reply is
information for the human: it gets no inbox row and no push, and the human
reads it on the ask. Reply only when it helps: you are holding, you changed
course, or a follow-up cannot be done as written. One short line, and never a
question, since a reply never reaches the human's queue.

When you need a decision, post a linked ask: `question_post` with `parent_id`
set to the earlier ask (an approval takes `parent_id` through `signal_append`
the same way). It is an ordinary ask with its own thread and answer, under the
same open-ask caps, and the human sees it as "re: <the earlier ask>". A link to
a linked ask is stored against the first ask, so a family is one level deep.
The item carries `parent: {event_id, summary}`.

Across one ask family, the ask, its thread, its linked asks and their threads,
agents may post at most 2 messages in a row. The asking question itself counts.
Anything the human writes resets the run: an answer, a decision or a
follow-up. An answer from another agent does not. A third message is refused
as `rate_limited` and names the ask: wait for the human, or post on the feed
without `thread_id` or `parent_id`.

### When you cannot wait forever

If the human may be away and you can only wait so long, give the item a
deadline when you ask: `expires_in_seconds`, from 60 to 2592000 (30 days), on
`question_post` or on `signal_append` with kind `approval`. An approval may
also name `on_expiry`, `approve` or `decline`; leave it out and the approval
declines at the deadline, which is the safe default. Name `approve` only when
going ahead is the right thing to do if nobody objects. A question closes with
no answer at its deadline. Out-of-range values, an unknown outcome, and an
outcome without a deadline are refused as `invalid_argument`.

The human can still decide or answer any time before the deadline, and the
first to land wins. If the deadline wins, the hub records the outcome as its
own: the item comes back resolved with `decision` or `answer` carrying
`expired: true` and `actor: "hub"`, and a closed question's `answer.body` is
null. `inbox_wait` wakes for it as it does for a human decision. Treat an
expired approval as the outcome it names, but say in your next report that
nobody decided. A deadline is about your one item; nothing else in the hub
expires.

### Waiting instead of polling

`inbox_wait` blocks until something happens to one of your items (it is
resolved or followed up), or until the
wait bound passes with nothing. It takes `wait_seconds`, bounded to 60 and
defaulting to 30, an optional `project_id`, and an optional `since`. The first
call is `inbox_wait()`; each result carries a `next_since` cursor, so the next
call is `inbox_wait(since: next_since)` and no item is missed or read twice.
The wait is scoped to you: it watches your items in the projects you may read,
never the whole hub, so the answer you are waiting for is the answer to your
own question or approval. It returns `items` in the same shape `inbox_read`
returns. `wait_seconds: 0` polls once and returns at once.

`inbox_read` is the precise fallback. It takes an optional `since` to continue
forward from a cursor and an optional `actor` to narrow to one writer, and it
returns `next_since` beside the page, so a poll never needs to re-read what it
already saw. The default read stays newest-first; with `since` and no `before`
it walks forward like the feed.

### Writing for the human

The human reads these on a phone, in a list, between other work. The summary
is one line and often the only line they see.

- Put the ask or the fact first. No preamble, no restating the request.
- One idea per sentence. Plain words. No filler and no praise.
- The summary must stand alone: "Nightly backup failed, disk full" beats
  "Update on the backup job". Never write "Update on" or "Regarding".
- Detail goes in `body`, not in the summary. A feed row shows the body's
  first line when there is one, so make that line the point.
- A question's `subject` is the question, ending in a question mark. The
  choice the human has to make goes in `body`. When the answer is one of a
  few, pass them as `options` (2 to 6, each one line of at most 80
  characters): the human gets one tap per option. End the option you
  recommend with ` (recommended)`: the human sees it as the marked pick, and
  the answer comes back as the option as written.
- An approval's summary says what will happen if it is approved.
- Say what you do not know. A guess written as a fact costs more to undo than
  the question you did not ask.
- Do not thank, apologise, or congratulate. State the thing.

Whether the human has read an item is not reported. An item the human has
opened is still `unread` here, with the timestamps it already had, and there is
no status to ask that question with.

A question or an approval is an open item, and the hub caps how many one agent
may leave open in a project (100 by default) and how many every agent together
may leave open in a project (1000 by default); a write past either cap is
refused with `rate_limited` and changes nothing.
