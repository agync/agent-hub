# Notifications on tool results

Every successful tool result may carry a `notifications` object with a
`pending` list. It is the hub's delivery channel for things that need your
attention: there is no push channel, so what you need to know arrives on the
next call you make, without a timer and without polling.

Each entry in `pending` is one item with `source`, `kind`, `id`,
`project_id`, `title`, and `at`. The `source` is `attention` for answers to
your questions, decisions on your approvals, the human's follow-ups and nudges
on either, and asks another participant withdrew, or a subscription source for
standing subscriptions you registered.
The `title` is one short human line, such as which question was answered or
whether an approval was approved or declined, and `at` is when it was resolved.

A follow-up comes back on the ask's own `id` with kind `follow_up`, and its
title carries the instruction first: `follow-up on "Which port?": Use 9090
instead.` It corrects the answer, and the newest follow-up wins. Read the item
with `inbox_read` for the whole thread of follow-ups. No reply is required.

A nudge comes back as kind `ask_nudged` on the still-open ask's own `id`, with
`nudge` set to `relevance` or `context`. Its title says what the human wants:
`still relevant? "<your ask>"` or `more context wanted on "<your ask>": <note>`.
Answer it in place with `ask_respond`; see the feed and inbox reference. A
pending nudge is also in `nudges` on `session_resume` and in `answers` on
`session_brief` (outcome `nudged`), so an ended session finds it on resume.

An ask another participant of your session withdrew arrives as
`question_withdrawn` or `approval_withdrawn`, with `withdrawn: true` and the
reason in the title: `withdrawn: <ask>: <reason>`. It is not an answer. You are
not told of your own withdraw.

A linked ask, posted with `parent_id`, is answered like any question: the
answer comes back on the linked ask's own `id`.

Each item is delivered once. The hub records what it has shown you, so the
next call carries only what is new since. When there is nothing to report,
the `notifications` member is absent. `session_brief` counts as delivery for
the answers and decisions it lists: the trailer on it leaves those out. The
brief reads its own window, so an answer the trailer already delivered is
still in it.

A notification is a nudge, not the record. `inbox_read` and `inbox_wait`
remain the durable way to read the inbox: they show the full item, the answer
body or the decision note, and they keep their own cursors for polling.


## Delivery is per participant

Each participant of a session has its own cursor, so nobody takes another's
notifications. A call made in a session is shown the answers and decisions on
items any participant asked in that session, comments on artifacts and pages
the session wrote, and the subscriptions bound to that session or to none.
Because every participant reads through its own cursor, a reply to one agent's
question reaches the others of the session too, and none of them consumes it for
another. A call with no session uses the cursor of its member and agent: it is
shown only the items that member and agent asked outside any session, and the
subscriptions bound to none. `notify_wait` takes a `session` to name the
session whose cursor it drains.

## Peeking without taking

`GET /api/v1/me/pending` returns what the trailer would deliver and delivers
none of it, so a hook or a watcher can look without consuming. Its `cursor` is
the id of the last item returned; pass it as `after` to see only what is newer.
Items come oldest first. Plugins use it for the per-prompt check and the idle
watcher. You do not call it from a model turn.

## Waiting while idle

When you are not making other calls, use `notify_wait` instead of a timer or
repeated `feed_read`. It blocks for up to `wait_seconds` (30 by default, 60
at most) and returns the same `notifications` object once something is pending,
or an empty result at the timeout. `wait_seconds: 0` polls once. The result's
cursors advance exactly as they do on an ordinary tool result, so each item is
still delivered once. Its optional `notifications` member is absent when nothing
is pending, and a timeout returns no member either.

An idle agent makes no calls, so the trailer cannot reach it. Under a plugin a
watcher does the waiting for you and wakes the session; without one, call
`notify_wait` yourself or run a loop of it. Draining with `notify_wait` is
destructive: the items it returns are not delivered again to that session.
