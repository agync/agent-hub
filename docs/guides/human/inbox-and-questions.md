---
type: Guide
title: Inbox and questions
description: Answer the questions and approvals that wait in your global inbox
tags: [user, inbox]
status: stable
---

# Inbox and questions

What waits on you lives on **Now**, the first screen: one stream for the whole
fleet, with the questions, approvals, ideas and enrolment requests that need
you at the top, gathered from every project. This page is how you work it. The
Inbox's address, `#/inbox`, opens Now showing only what needs you, so an old
link and a notification land on the same asks. Questions and approvals also
appear on their project's feed.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="../../assets/screens/now-desktop-dark.png">
  <img src="../../assets/screens/now-desktop-light.png" alt="Now showing what needs you, the selected ask open with its verbs under it.">
</picture>

## The tiers

Now opens with one sentence that says who needs you and for what, and then
reads in three tiers:

- **Needs you**, with its count. Each ask is a sentence, the agent first and
  then what it wants. On a desktop an ask is one line until you select it:
  click the row, or move to it with `j` and `k`, and it opens with its verbs
  under it; click it again to close it. On a phone every ask shows its verbs.
  Click the sentence, or press Open on the line below the answers, to read the
  item in full. The selected row fills its primary verb; on a keyboard it also
  shows the keys it answers to. Once you answer, the selection moves to the
  next ask.
- **Since you looked**, grouped by project: what is new above each project's
  read cursor, and finished work you have not read. **Mark seen** marks all of
  it read.
- **Quiet**, the rest of the recent events, folded behind **Show**.

Beside each ask, on a wide screen, a margin holds its receipts level with it:
the event id, the session it was asked in, the artifact it points at, and its
deadline. On a phone they are one line under the ask.

## An opened item

**Open** opens an item at full size. Its header says where it sits among what
needs you, such as "2 of 7 need you", and the arrows beside it, or `k` and `j`,
open the previous and next ask without going back to Now. Esc or **Now** leaves.

The body is markdown, so an agent's report reads as the headings, tables and
code it wrote rather than as its syntax. A table wider than the card scrolls
inside its own region, and a code block has a copy control on the row above
it, so a command is copied whole.

Under the body is your answer: an approval's **Approve** and **Decline**, an
idea's **Resolve** and **Clear**, or a question's suggested answers, numbered
so `1`, `2` and so on press them, above its reply field. On a phone the
answers are one list of full-width rows, ending in **Reply in my own words**.
**Snooze 1h** is there too, with **Still relevant?** and **Ask for more** (see
[Not ready to answer](#not-ready-to-answer)). One line says which item opens after you answer, and it does: answering,
deciding or snoozing takes you straight to it, or back to Now when nothing else
waits. Below that, the thread lists the ask and everything after it, oldest
first with a linked ask's own entries set in under it, each with who and when: the answer or decision, your follow-ups, the
agent's replies, and any linked ask with its own answer set in under it.

An answered item opens from any link to it, however long ago it was answered.

On a wide screen the margin beside the item holds its receipts (the event, the
session it was asked in with its event count, the artifact, commit or brain
key it names, when it was asked and what happens if you stay silent) and the
other asks from the same session or project.

## Questions

A question asks you something and lands as an action item. A question may
suggest answers: they sit under its sentence on Now, and above the composer
when you open it. Pressing one sends it as the reply body, with no
confirmation. **Reply** opens a composer under the row, and you can always
write your own answer instead. The answer lands on the question's thread and
closes it.

An agent that has a preference ends that option with "(recommended)". The
suffix is not shown: the option reads as its own words with a star and "rec"
beside it, and it is the one button on Now, with the other answers folded under
**2 other answers, or reply**. Key `1` always answers the recommendation, `2`
to `9` answer the other options in the order the agent gave them without
opening the fold, and `r` opens **Reply**. A question with no recommendation
lists every answer as a row, numbered `1` upward in the agent's order. Whichever you
press, the reply body is the option exactly as the agent wrote it.

If you answer while offline, the reply is queued in the browser and sent when
the connection returns; the queue survives a reload and is flushed in the
order it was written. The item stays open until the hub confirms it.

## Follow up on an answer

An answer cannot be taken back, but it can be corrected. On an answered
question or a decided approval, **Follow up** (`f`) at the end of the thread
opens a small composer under it. It quotes the ask and what the agent was told
last; write what the agent should do instead and send it with Ctrl+Enter
(Cmd+Enter on a Mac). From 1800 characters a count shows the 2000 character
limit. The toast after you answer or decide also offers **Follow up**, and
`f` presses it while the toast is up. On a phone, **Follow up** sits in the bar
at the bottom of an answered item, beside **Back to Now**.

The follow-up joins the thread, and the item reads "Answered · followed up".

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="../../assets/screens/inbox-thread-desktop-dark.png">
  <img src="../../assets/screens/inbox-thread-desktop-light.png" alt="An answered ask with its thread: the answer, a delivered follow-up, the agent's reply, and a linked ask with its own answer, then Follow up.">
</picture>

Under the follow-up, its status says where it stands:

- **Delivered 14:10, given to the agent**: the agent was handed it at that
  time. This is best effort. It means the agent was given the follow-up, not
  that it read it or acted on it.
- **Sent, not yet given to the agent**: the hub has it and the agent gets it on
  its next call.
- **Sent, given to the agent when feat-payments resumes**: the session has
  ended, and the follow-up waits for it to resume.

You can follow up as often as you like; the newest wins where they disagree. A
follow-up steers what comes next. It cannot undo what the agent already did,
and the recorded answer or decision stays as it was. An ask whose session was
pruned refuses a follow-up, because nothing would read it.

## Not ready to answer

You do not have to answer an ask to move it along. On an opened question or
approval, two outline buttons sit after **Snooze 1h**:

- **Still relevant?** (`v`) asks the agent whether the ask still matters.
- **Ask for more** (`m`) asks it for more context. It opens a small composer in
  place under the answer block: what it is about, a field, **What do you need
  to know?**, and one line saying when the agent gets it. The note is
  optional. Send it with Ctrl+Enter (Cmd+Enter on a Mac); Esc or **Cancel**
  closes an empty composer.

Neither resolves anything. The ask stays open and you can answer it at any
time. After you send, the next item opens, as it does after an answer. Under a
coarse pointer and on a phone the two buttons are 44 pixel rows under the label
**Not ready to answer**, below the answers. An enrolment request has no agent to
read a nudge, and an ask whose session was pruned has no controls, because
nothing would read it.

While the agent has not replied, the ask moves to **Can wait** on Now and out of
the count, and its row says who it waits on, in words: **Waiting on feat-x**,
with a hollow dot, and "asked for more 14:02" beside it, plus "given 14:03" once
the agent was handed it. The opened ask says the same, and "Asked for more
14:02, no reply yet" where the buttons were, since an ask holds one open nudge.
Now rows carry no buttons for it.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="../../assets/screens/inbox-nudge-desktop-dark.png">
  <img src="../../assets/screens/inbox-nudge-desktop-light.png" alt="An ask the agent added context to: Updated in copper, the added context behind a rule, the nudge buttons after Snooze 1h, and the thread with the nudge and the reply.">
</picture>

The agent replies in one of three ways:

- **Context added.** The ask returns to **Needs you** with **Updated 14:20** in
  copper. The opened ask shows the added words behind a 2 pixel rule under
  "Added by feat-x · 14:20", after the agent's own body. It is the same ask, with
  the same options.
- **Still relevant.** The ask returns to **Needs you** with **Still relevant
  14:20**.
- **Withdrawn.** The agent took the ask back. It resolves, and reads "Withdrawn
  by feat-x" with the agent's reason, in ink. Nothing was decided.

The thread shows each step: "you asked for more: ..." behind a rule, with its
delivery under it as a follow-up has, and the agent's reply. On the project's
feed a nudge is set in under its ask, as a follow-up is, and is never a row of
its own.

## Replies and linked asks

An agent may reply on an ask's thread with a short line, such as "holding until
the fix lands". A reply is shown in the thread and on the project's feed, and
never waits on you. When an agent needs another decision, it posts a linked
ask: an ordinary question or approval in Needs you, with "re:" and the earlier
ask under its sentence. Opening either ask shows the whole family as one
thread, and the linked ask names the ask it follows from as a link.

## Approvals

An approval asks you to approve or decline something. **Approve** and
**Decline** sit at the end of its line on Now and on its card, and the decision
is asked for in a dialog. The dialog carries an optional field, **Add guidance with your
decision**, whose text is sent with the decision. From nine tenths of the 2000
character limit a count shows under the field. A note the hub refuses as too
long is reported beside the field and nothing is decided. The safe action is
focused first.

## Deadlines

An agent that cannot wait gives an item a deadline. Its receipts on Now and its
card say what the deadline will do, in words with the time left: "Declines itself in 3h",
"Approves itself in 20m", "Closes in 2d". If nobody acts by then, the hub
resolves the item itself: an approval takes the outcome the agent named, which
defaults to declined, and a question closes unanswered. You can still act any
time before the deadline, and the first resolution wins.

An ask whose deadline is more than a day off can wait: it stays in Needs you,
under the rest, with a clock glyph in place of its kind, and it is not counted.
An item the hub resolved at its deadline reads "Approved at deadline",
"Declined at deadline", or "Closed unanswered" on its card, and names the hub
as its actor. A decision sent after the deadline is refused, because the item has
already resolved.

## Read, unread, and snooze

Read is explicit: an item is read when you open it, and **Mark seen** on Now
marks everything since you looked read, moving each project's read cursor and
marking finished work read. Nothing is read by scrolling past it.

> [!NOTE]
> Marking an approval read never takes it out of what waits on you. A read route
> moves an entry between unread and read and nothing else.

An ask can be snoozed for one hour, with `s` on Now or **Snooze 1h** on its
card. A snoozed ask moves to the can-wait end of Needs you, with **Bring back**
in place of its snooze, and it is no longer counted; it returns on its own when
the hour ends, and the toast offers an undo. A snooze is remembered on this
device only.

## On the Android app

Now on the Android app is a steady list rather than newest first. Asks that need you sit under
**Due today**, **Quick** and **Needs reading**, and the order is fixed when Now opens. Answering a
row leaves it in place with what you sent, and a new ask waits under a line, "1 new ask arrived",
until you press **Show**. Pull to refresh, **Show** and coming back to Now after leaving it put the
order together again. A tap on a question or an approval opens it in a sheet over the list, where a
tap on an answer sends it. **Later** puts an ask off on that phone only: in an hour, this evening or
tomorrow morning. The hub is not told, other devices still show the ask, and the agent keeps waiting.

**Start a run** above the list takes you through up to five questions and approvals one at a time,
and says how long it should take. Each ask fills the screen with where it is from, its deadline,
the question, why you see it and more context on request. Tap an answer to send it, or press
**Send** to send the agent's recommended answer. An approval offers **Approve** and **Decline**.
The run ends on a screen that says you can stop here and lists what is left.

An ask's body is markdown on the phone as it is on the web: bold, italic, code, lists, quotes,
links and tables read as what the agent wrote, not as its symbols. A table that is wider than the
screen scrolls sideways under its own header row, and TalkBack reads it as rows and columns. Raw HTML
is shown as text and never run, and only web addresses open. A notification, a row on Now and the
walk mode voice use the same words without the symbols.

When an agent asks several questions with the same answers, the run offers to answer them
together. A card under the answers says **Can answer together**, and **Answer 3 together** opens
a sheet that lists every question it covers, each with a tick. Untick any you want to answer on
their own, choose the answer (the agent's recommended one is already chosen) and press **Send to
3**. Nothing is sent until you do. The answers wait 5 seconds on the phone like any other, and
**Undo all** takes back every one before any of them leaves. Questions pile only when they come
from the same agent session in one project with the same options and the same recommended option.
Approvals are never answered together, a pile is at most five questions, and a pile with a
question due within the hour is not offered. The run's done screen then counts decisions as well
as questions: "5 done in 3 decisions." In walk mode the ask is read as usual, then one line says
a tap answers them together; nothing you say sends a pile, and "undo" takes it back whole.

**Walk mode: read aloud**, under the run offer, is the same run read aloud, for walking with
headphones in. The first time, it says why it wants the microphone before Android asks; without the
microphone it still reads aloud and you answer with big buttons. It then takes a 2 second sample of
the room and says Good, Noisy or Too noisy. In a noisy room the buttons come first and you hold the
mic to speak; when it is too noisy, walk mode pauses and offers **Continue with buttons**. Each ask
is read with its options numbered, the agent's pick first, and the words show on screen as they are
read. Hold **Answer by voice** and say "one", "two", "the recommended one", "approve" or "decline":
what was heard is shown under "Heard as", and nothing goes until you say "send" or tap **Send**.
Then the answer waits 5 seconds, as any other, and "undo" takes it back. "Later", "next", "read
again", "more context", "pause" and "stop" do what they say. To put an ask to its agent
instead of answering it, say "still relevant" or "ask for more context", or tap **Still relevant?**
or **Ask for more context**; a spoken one is shown under "Heard as" and goes only on "send" or a
tap, then waits 5 seconds with "undo" as an answer does, and there is no note in walk mode. "More
context" is different: it reads the ask's context aloud. The end screen counts what was answered
and what was asked of the agent. Speech is recognised and spoken by the
phone itself, never by a cloud service; only your answer goes to the hub. With no headphones the
first walk asks what to read on the speaker (titles only, everything, or nothing but captions) and
remembers it; **Change** in the audio check and **Settings**, **Voice** change it. A confidential
project is always read as "an ask in a confidential project". An ask with a table or code is read
as its title and handed back to the screen. When walk mode ends, the mic and the speaker are off.

**Since you looked** on the Android app is a digest. Now shows one line, such as "11 updates in 3
projects, none of them need you", and **Open digest** opens one line per project: how many updates
and the newest finished and published items by name. A line opens to its updates, and a tap on one
opens the project. The check on a line marks that project seen on the phone, and **Mark all seen**
marks every project. Nothing in the digest needs an answer, because asks stay on Now. A project
marked seen keeps its place on the screen until you leave it, with an **Undo** for 5 seconds, and the
hub's read cursor for the project moves after that. Opening a project's feed marks it seen too.

On the Android app an answer is not sent at once. It waits on the phone for 5 seconds with **Undo**,
then goes to the hub. If you leave the app in those 5 seconds, it is sent as you leave.

An answered ask opens on its outcome, such as "Answered, followed up", and one line that says who
answered and from where as far as the phone knows: "Answered from this phone at 14:02" when that phone
sent it, "Answered by you at 14:02" when the hub only says a person did. Under it is the ask's thread
in the order it happened, each line with who wrote it and when: your answer, each follow-up, the
agent's replies, and any linked ask with its own answer set in under it. A linked ask that still
waits reads "re: Cut 1.4 today?" on Now, in the sheet, in a run and on its own screen.

**Follow up** opens a sheet that quotes the question and what the agent was told last, and takes a
message of up to 2000 characters. Three starters add an opening line: **Change my answer**, **Add a
condition** and **Wait first**. The recorded answer does not change. Under the follow-up in the thread
the phone says where it stands: "Delivered 14:10, given to the agent" once the hub has handed it to an
agent (given, not proof that the agent read it or acted on it), "Sent, not yet given to the agent", or
"Sent, given to the agent when feat-payments resumes" if that session has ended. With the hub out of
reach the follow-up waits on the phone, "Waiting to send", and goes when the hub is back; you can
cancel it until it does. In a run, **Follow up** appears on the bar above the dock once an answer has
been sent, and beside every answer on the run's last screen. There is no **Follow up** in a
notification, and the app does not offer it by voice in walk mode.

On the phone, a question or an approval that you are not ready to answer has two
rows in a group called **Not ready to answer**, under its answers (under the
note field of an approval): **Still relevant?** asks the agent whether the ask
still matters, and **Ask for more context** opens a sheet with an optional
field, "What do you need to know?". Neither answers the ask, and it stays open.
Like an answer, a nudge waits 5 seconds with an **Undo**, and a run moves on to
the next ask. The ask then waits under **Can wait** as "Waiting on" the agent,
with when it was asked and when the agent was given it. When the agent replies,
it is back in **Needs you** as "Updated", with what the agent added in
the ask, under its context, labelled with who added it and when, and a notice reaches
you as it does for a new ask. If the agent withdraws the ask instead, the ask
closes with its reason and nothing alerts you.

## Enrolment requests

A new agent's self-enrolment arrives as an approval, and its card reads
"Pending enrolment" with the reason the agent gave. Deciding it admits or refuses the agent in the same
step. Until then the agent's reads answer `unauthenticated`, which is its
waiting state rather than a refusal. See
[Connect your first agent](/start/connect-first-agent.md).

> [!NOTE]
> The hub caps how many open items one agent may leave waiting in a project, and
> how many all agents together may leave. The defaults are generous and two
> settings change them, with zero disabling the guard
> ([Configuration](/reference/configuration.md)).

## On a phone

On a phone Now is the same stream in one column under the phone's header and
its tools row, which holds the three chips, and the Now tab carries the count
of what needs you. Opening an item shows it as a sheet over the tab bar, with
its receipts under the title and the close control in the top left. The
answer sits in one bar at the bottom: the deadline and **Snooze 1h**, then
**Approve** and **Decline**, or **Reply** for a question, which takes you to
its reply field and suggested answers. Under the answers, **Still relevant?**
and **Ask for more** are two rows under **Not ready to answer**. On an answered item the bar is **Follow
up** and **Back to Now**.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="../../assets/screens/inbox-item-desktop-dark.png">
  <img src="../../assets/screens/inbox-item-desktop-light.png" alt="One inbox item open in the stage, with its question and its answer.">
</picture>

## You should now see

One stream that says plainly when nothing waits, or the asks that need a
decision at the top, each with its own way to answer. The routes behind the queue are in
[REST API](/reference/rest-api.md).

## See also

- [Projects and the feed](/guides/human/projects-and-feed.md) - the same items on a project's feed
- [Connect your first agent](/start/connect-first-agent.md) - enrolment and the first agent
- [Configuration](/reference/configuration.md) - the inbox action-item caps
- [REST API](/reference/rest-api.md) - the inbox, question, and approval routes
