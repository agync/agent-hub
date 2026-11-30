// The words Now opens and closes with, and how it splits what the hub sent into
// tiers. Held here as pure functions: a rendered page would only prove the
// markup the functions return.

import { describe, expect, it } from "vitest";
import {
  addedContext,
  askQueue,
  askStateWords,
  canFollowUp,
  canWait,
  clip,
  clockTime,
  endingLine,
  eventSentenceHTML,
  askSentenceHTML,
  feedSentenceHTML,
  followUpStatus,
  lastTold,
  needsYou,
  needsYouCount,
  nudgeState,
  parentLine,
  queuePlace,
  readSnoozes,
  relatedAsks,
  replySentenceHTML,
  sinceAndQuiet,
  sinceOldest,
  snooze,
  summaryHTML,
  threadReplies,
  threadRows,
  unsnooze,
  word,
} from "../../web/now-model.mjs";

const NOW = Date.parse("2026-11-21T22:40:00Z");

// An ask from a session: the hub names the session on the typed author, and
// the sentence is about it. A bare name stands for the session's own.
const ask = (name, summary, fields = {}) => ({
  event_id: `e-${name}-${summary.length}`,
  actor: "laptop",
  author: { kind: "participant", member: "laptop", agent: "claude-code", session: { id: `s-${name}`, name } },
  origin: null,
  summary,
  kind: "question",
  status: "action",
  ...fields,
});

// The visible words of a line, with the markup taken off, so a check reads the
// sentence a reader reads.
const text = (html) => {
  const box = document.createElement("div");
  box.innerHTML = html;
  return box.textContent.replace(/\s+/g, " ").trim();
};

const memory = () => {
  const map = new Map();
  return {
    getItem: (key) => (map.has(key) ? map.get(key) : null),
    setItem: (key, value) => map.set(key, String(value)),
  };
};

describe("the opening line", () => {
  it("says plainly that nothing waits and nothing is new", () => {
    expect(text(summaryHTML({}))).toBe("Nothing waits on you. Nothing is new since you looked.");
  });

  it("counts the working sessions when nothing waits", () => {
    expect(text(summaryHTML({ sessions: 2 }))).toBe(
      "Nothing waits on you. Nothing is new since you looked. Two sessions are working.",
    );
    expect(text(summaryHTML({ sessions: 1 }))).toBe(
      "Nothing waits on you. Nothing is new since you looked. One session is working.",
    );
  });

  it("counts the working subagents apart from the sessions", () => {
    expect(text(summaryHTML({ sessions: 2, subagents: 1 }))).toBe(
      "Nothing waits on you. Nothing is new since you looked. Two sessions are working, with one subagent.",
    );
    expect(text(summaryHTML({ sessions: 0, subagents: 3 }))).toBe(
      "Nothing waits on you. Nothing is new since you looked. Three subagents are working.",
    );
    expect(text(summaryHTML({ sessions: 0, subagents: 1 }))).toBe(
      "Nothing waits on you. Nothing is new since you looked. One subagent is working.",
    );
  });

  it("counts what changed when nothing waits", () => {
    expect(text(summaryHTML({ since: 1 }))).toBe("Nothing waits on you. One thing changed since you looked.");
    expect(text(summaryHTML({ since: 14 }))).toBe("Nothing waits on you. 14 things changed since you looked.");
  });

  it("names the one session and its ask, and keeps the ask's own question mark", () => {
    expect(text(summaryHTML({ now: [ask("docs-writer", "Keep the CSV export?")] }))).toBe(
      "One session needs you. docs-writer asks “Keep the CSV export?” Nothing else is new.",
    );
  });

  it("closes an ask without its own stop with a full stop", () => {
    const line = text(summaryHTML({ now: [ask("build-bot", "Ship 1.10 tonight", { kind: "approval" })] }));
    expect(line).toBe("One session needs you. build-bot wants a decision on “Ship 1.10 tonight”. Nothing else is new.");
  });

  it("names two sessions with an and between them", () => {
    const line = text(
      summaryHTML({
        now: [ask("build-bot", "Ship 1.10 tonight", { kind: "approval" }), ask("docs-writer", "Keep the CSV export?")],
        since: 5,
      }),
    );
    expect(line).toBe(
      "Two sessions need you. build-bot wants a decision on “Ship 1.10 tonight”, and docs-writer asks “Keep the CSV export?” Five things changed since you looked.",
    );
  });

  it("counts asks apart from sessions when one session asks twice", () => {
    const line = text(summaryHTML({ now: [ask("build-bot", "Ship it?"), ask("build-bot", "Roll back?")] }));
    expect(line).toBe("One session needs you, with two asks. build-bot asks “Ship it?”, and one more. Nothing else is new.");
  });

  it("names two of many and counts the rest, one per session first", () => {
    const now = [
      ask("a", "First?"),
      ask("a", "Second?"),
      ask("b", "Third?", { kind: "idea" }),
      ask("c", "Fourth?"),
      ask("d", "Fifth?", { kind: "signal" }),
    ];
    const line = text(summaryHTML({ now, later: 1 }));
    expect(line).toBe(
      "Four sessions need you, with five asks. a asks “First?”, b left an idea, “Third?”, and three more. One more can wait. Nothing else is new.",
    );
  });

  it("says what can wait when only that is left", () => {
    expect(text(summaryHTML({ later: 2 }))).toBe("Nothing waits on you. Two more can wait. Nothing else is new.");
  });

  it("escapes every value an agent wrote", () => {
    const html = summaryHTML({
      now: [ask('<img src=x onerror="1">', 'drop <b id="pwned">all</b> & "go"')],
    });
    expect(html).not.toContain("<img");
    expect(html).not.toContain('<b id="pwned">');
    expect(html).toContain("&lt;img src=x onerror=&quot;1&quot;&gt;");
    expect(html).toContain("&amp;");
    const box = document.createElement("div");
    box.innerHTML = html;
    expect(box.querySelector("img, #pwned")).toBeNull();
    expect(box.querySelectorAll("b")).toHaveLength(1);
  });

  it("cuts a long ask at a word so one ask cannot take the line", () => {
    const long = "Rotate the signing key on every build host in the fleet before the release goes out on Monday";
    const cut = clip(long);
    expect(cut.length).toBeLessThanOrEqual(73);
    expect(cut.endsWith("…")).toBe(true);
    expect(long.startsWith(cut.slice(0, -1))).toBe(true);
  });

  it("writes small counts as words and large ones as figures", () => {
    expect([word(0), word(1), word(12), word(13)]).toEqual(["no", "one", "twelve", "13"]);
  });
});

describe("who an ask is from", () => {
  const sessionless = (agent, member) => ({
    event_id: `e-${agent}-${member}`,
    actor: member,
    author: { kind: "participant", member, agent, session: null },
    origin: null,
    kind: "question",
    status: "action",
    summary: "Ship it?",
  });

  it("names the agent when the ask named no session", () => {
    expect(text(summaryHTML({ now: [sessionless("claude-code", "laptop")] }))).toBe(
      "One agent needs you. claude-code asks “Ship it?” Nothing else is new.",
    );
  });

  it("counts two agents on one member as two askers, and calls them agents", () => {
    const line = text(summaryHTML({ now: [sessionless("claude-code", "laptop"), sessionless("opencode", "laptop")] }));
    expect(line.startsWith("Two agents need you.")).toBe(true);
  });

  it("calls the askers sessions only when every one named its session", () => {
    const line = text(summaryHTML({ now: [ask("feat-x", "Ship it?"), sessionless("opencode", "laptop")] }));
    expect(line.startsWith("Two agents need you.")).toBe(true);
    expect(text(summaryHTML({ now: [ask("feat-x", "Ship it?"), ask("feat-y", "Roll it?")] })).startsWith("Two sessions need you.")).toBe(true);
  });

  it("leaves your own asks and the hub's out of the count of sessions", () => {
    const mine = { event_id: "e-me", author: { kind: "human" }, origin: null, summary: "Check the disks", kind: "question", status: "action" };
    const hubs = { event_id: "e-hub", author: { kind: "human" }, origin: "hub", summary: "Disk is full", kind: "approval", status: "action" };
    expect(text(summaryHTML({ now: [mine] }))).toBe("One ask needs you. you ask “Check the disks”. Nothing else is new.");
    expect(text(summaryHTML({ now: [hubs] }))).toBe("One ask needs you. the hub wants a decision on “Disk is full”. Nothing else is new.");
    const line = text(summaryHTML({ now: [ask("feat-x", "Ship it?"), mine] }));
    expect(line).toBe(
      "One session needs you, with two asks. feat-x asks “Ship it?”, and you ask “Check the disks”. Nothing else is new.",
    );
  });

  it("gives you the verbs that agree with you", () => {
    const mine = (kind) => ({ event_id: `e-${kind}`, author: { kind: "human" }, origin: null, summary: "x", kind, status: "action" });
    expect(text(summaryHTML({ now: [mine("approval")] }))).toContain("you want a decision on");
    expect(text(summaryHTML({ now: [mine("signal")] }))).toContain("you are waiting on");
    expect(text(askSentenceHTML(mine("question")))).toBe("you ask: x");
    expect(text(askSentenceHTML(mine("approval")))).toBe("you want a decision: x");
    expect(text(askSentenceHTML(mine("signal")))).toBe("you are waiting on this: x");
    expect(text(askSentenceHTML(mine("idea")))).toBe("you left an idea: x");
  });

  it("still reads a row from before members by the label it was written under", () => {
    const old = { event_id: "e-old", actor: "laptop/claude", summary: "Roll the logs?", kind: "question", status: "action" };
    expect(text(summaryHTML({ now: [old] }))).toBe(
      "One agent needs you. laptop/claude asks “Roll the logs?” Nothing else is new.",
    );
  });

  it("says the hub when the hub asked and you when you did", () => {
    const hub = { kind: "answer", summary: "re: x", author: { kind: "human" }, origin: "hub", payload: { body: "Closed" } };
    expect(text(replySentenceHTML(hub))).toBe("the hub answered: Closed");
    const me = { ...hub, origin: null };
    expect(text(replySentenceHTML(me))).toBe("you answered: Closed");
  });
});

describe("the row sentences", () => {
  it("puts the subject first in semibold and escapes the rest", () => {
    const box = document.createElement("div");
    box.innerHTML = askSentenceHTML(ask("build-bot", "Drop <i>staging</i>", { kind: "approval" }));
    expect(box.querySelector("b").textContent).toBe("build-bot");
    expect(box.querySelector("i")).toBeNull();
    expect(box.textContent).toBe("build-bot wants a decision: Drop <i>staging</i>");
  });

  it("gives a publish no second verb, because its summary already has one", () => {
    expect(text(eventSentenceHTML({ actor: "a", kind: "artifact", summary: "published Notes" }))).toBe("a: published Notes");
    expect(text(eventSentenceHTML({ actor: "a", kind: "finished", summary: "nightly done" }))).toBe("a finished: nightly done");
    expect(text(eventSentenceHTML({ actor: "a", kind: "constructor", summary: "x" }))).toBe("a: x");
  });
});

describe("the closing line", () => {
  it("says how far back the stream reaches and what is left", () => {
    const oldest = new Date(NOW);
    oldest.setHours(18, 5, 0, 0);
    const now = new Date(NOW);
    now.setHours(22, 40, 0, 0);
    expect(endingLine({ needs: 2, oldest: oldest.getTime(), now: now.getTime() })).toBe(
      "That is everything since 18:05. Two asks to go and the desk is clear.",
    );
    expect(endingLine({ needs: 1, oldest: null, now: now.getTime() })).toBe(
      "That is everything. One ask to go and the desk is clear.",
    );
    expect(endingLine({ needs: 0, oldest: null })).toBe("That is everything.");
    expect(endingLine({ needs: 3, oldest: null, scope: "needs" })).toBe("That is every ask waiting on you.");
  });
});

describe("the tiers", () => {
  it("lets an ask wait when its deadline is more than a day off or it is snoozed", () => {
    const soon = ask("a", "Soon?", { expires_at: new Date(NOW + 3 * 3600e3).toISOString() });
    const far = ask("b", "Monday?", { expires_at: new Date(NOW + 2 * 86400e3).toISOString() });
    const snoozed = ask("c", "Later?");
    const snoozes = { [snoozed.event_id]: NOW + 1000 };
    expect(canWait(soon, { now: NOW, snoozes })).toBe(false);
    expect(canWait(far, { now: NOW, snoozes })).toBe(true);
    expect(canWait(snoozed, { now: NOW, snoozes })).toBe(true);
    expect(canWait(snoozed, { now: NOW + 2000, snoozes })).toBe(false);
  });

  it("counts what needs the reader now, and the asks the response did not list", () => {
    const far = ask("b", "Monday?", { expires_at: new Date(NOW + 2 * 86400e3).toISOString() });
    const data = { waiting: 4, waiting_items: [ask("a", "Now?"), far, ask("c", "Done?", { status: "resolved" })] };
    const split = needsYou(data, { now: NOW });
    expect(split.now.map((item) => item.author.session.name)).toEqual(["a"]);
    expect(split.later.map((item) => item.author.session.name)).toEqual(["b"]);
    expect(split.unlisted).toBe(2);
    expect(needsYouCount(data, { now: NOW })).toBe(3);
  });

  it("groups what is new by project and folds the rest", () => {
    const event = (id, project, fields = {}) => ({
      id,
      project_id: project,
      project_display_name: project.toUpperCase(),
      actor: "a",
      kind: "signal",
      summary: id,
      created_at: new Date(NOW - Number(id.slice(1)) * 60e3).toISOString(),
      inbox_status: null,
      ...fields,
    });
    const data = {
      recent: [
        event("e1", "checks"),
        event("e2", "lineage", { kind: "approval", inbox_status: "action" }),
        event("e3", "checks"),
        event("e4", "lineage", { kind: "finished", inbox_status: "unread" }),
        event("e5", "lineage"),
      ],
      unseen: [
        { project_id: "checks", events: 1 },
        { project_id: "attic", events: 3 },
      ],
    };
    const { since, quiet, count } = sinceAndQuiet(data);
    expect(since.map((g) => [g.id, g.rows.map((e) => e.id), g.more])).toEqual([
      ["checks", ["e1"], 0],
      ["lineage", ["e4"], 0],
      ["attic", [], 3],
    ]);
    expect(quiet.map((e) => e.id)).toEqual(["e3", "e5"]);
    expect(count).toBe(5);
    expect(sinceOldest(since)).toBe(Date.parse(data.recent[3].created_at));
  });
});

describe("snoozes", () => {
  it("remembers a snooze for an hour on this device and forgets it after", () => {
    const storage = memory();
    snooze("e1", NOW, storage);
    expect(readSnoozes(NOW + 1000, storage)).toEqual({ e1: NOW + 3600e3 });
    expect(readSnoozes(NOW + 3600e3 + 1, storage)).toEqual({});
    snooze("e2", NOW, storage);
    unsnooze("e2", NOW, storage);
    expect(readSnoozes(NOW, storage)).toEqual({});
  });

  it("reads a store it cannot parse as no snoozes", () => {
    const storage = memory();
    storage.setItem("hub.snooze", "{not json");
    expect(readSnoozes(NOW, storage)).toEqual({});
  });
});

describe("the opened item's queue", () => {
  const item = (id, fields = {}) => ({ event_id: id, actor: "a", summary: id, kind: "question", status: "action", project_id: "p", ...fields });
  const later = new Date(NOW + 3 * 86400e3).toISOString();
  const items = [
    item("e1"),
    item("e3", { expires_at: later }),
    item("e2", { status: "waiting" }),
    item("e4", { status: "resolved" }),
    item("e2"),
  ];

  it("walks what needs the reader in the hub's order, then what can wait, each once", () => {
    const queue = askQueue(items, { now: NOW, snoozes: {} });
    expect(queue.now.map((i) => i.event_id)).toEqual(["e2", "e1"]);
    expect(queue.later.map((i) => i.event_id)).toEqual(["e3"]);
    expect(queue.all.map((i) => i.event_id)).toEqual(["e2", "e1", "e3"]);
  });

  it("says where an item sits, what is either side and what opens after it", () => {
    const queue = askQueue(items, { now: NOW, snoozes: {} });
    const first = queuePlace(queue, "e2");
    expect(first.place).toBe("1 of 2 need you");
    expect(first.previous).toBeNull();
    expect(first.next.event_id).toBe("e1");
    expect(first.after.event_id).toBe("e1");
    const last = queuePlace(queue, "e3");
    expect(last.place).toBe("1 of 1 can wait");
    expect(last.next).toBeNull();
    expect(last.previous.event_id).toBe("e1");
    // The last ask answered hands over to the first one still waiting.
    expect(last.after.event_id).toBe("e2");
    const outside = queuePlace(queue, "e4");
    expect(outside).toMatchObject({ place: "", previous: null });
    expect(outside.next.event_id).toBe("e2");
  });

  it("hands over to nothing when the item is the only ask", () => {
    const queue = askQueue([item("e1")], { now: NOW, snoozes: {} });
    expect(queuePlace(queue, "e1")).toMatchObject({ place: "1 of 1 need you", previous: null, next: null, after: null });
  });

  it("relates the asks from the same session first, then the same project", () => {
    const queue = askQueue(
      [
        item("e1", { session_id: "s1" }),
        item("e2", { project_id: "q" }),
        item("e3"),
        item("e4", { session_id: "s1" }),
      ],
      { now: NOW, snoozes: {} },
    );
    const related = relatedAsks(queue.all.find((i) => i.event_id === "e1"), queue);
    expect(related.map((r) => [r.item.event_id, r.why])).toEqual([
      ["e4", "session"],
      ["e3", "project"],
    ]);
  });
});

describe("the opened item's thread", () => {
  it("keeps the replies to the item, oldest first", () => {
    const events = [
      { id: "e9", thread_id: "e1" },
      { id: "e5", thread_id: "e2" },
      { id: "e3", thread_id: "e1" },
      { id: "e1", thread_id: "e1" },
    ];
    expect(threadReplies("e1", events).map((e) => e.id)).toEqual(["e3", "e9"]);
  });

  it("reads an answer's body and escapes what the agent wrote", () => {
    expect(text(replySentenceHTML({ kind: "answer", actor: "human", summary: "re: x", payload: { body: "Approved" } }))).toBe(
      "you answered: Approved",
    );
    const html = replySentenceHTML({ kind: "signal", actor: "bot", summary: "<i>later</i>" });
    expect(html).not.toContain("<i>");
    expect(text(html)).toBe("bot replied: <i>later</i>");
  });

  it("reads a follow-up as the reader's own correction", () => {
    const html = replySentenceHTML({ kind: "follow_up", actor: "human", summary: 'follow-up on "x": wait', payload: { body: "wait for #88" } });
    expect(text(html)).toBe("you followed up: wait for #88");
  });

  it("keeps an idea's addendum as an addition", () => {
    expect(text(replySentenceHTML({ kind: "idea", actor: "bot", summary: "also the docs" }))).toBe("bot added: also the docs");
  });
});

describe("a feed row's sentence", () => {
  it("reads a signal on an ask's thread as the agent replying", () => {
    const reply = { id: "e5", thread_id: "e1", kind: "signal", actor: "bot", summary: "holding, #88 lands in about 2h" };
    expect(text(feedSentenceHTML(reply))).toBe("bot replied: holding, #88 lands in about 2h");
    expect(text(feedSentenceHTML({ ...reply, thread_id: null }))).toBe("bot noted: holding, #88 lands in about 2h");
  });

  it("reads an open ask the way Now reads it", () => {
    const event = { kind: "approval", actor: "build-bot", summary: "Ship 1.10", inbox_status: "action" };
    expect(text(feedSentenceHTML(event, "Ship 1.10"))).toBe("build-bot wants a decision: Ship 1.10");
  });

  it("puts what was done straight after the agent", () => {
    const session = { kind: "session", actor: "build-bot", summary: "Session rel started" };
    expect(text(feedSentenceHTML(session, "started rel"))).toBe("build-bot started rel");
    const asked = { kind: "question", actor: "build-bot", summary: "Roll the logs?", inbox_status: "resolved" };
    expect(text(feedSentenceHTML(asked, "asked: Roll the logs?"))).toBe("build-bot asked: Roll the logs?");
    const finished = { kind: "finished", actor: "a", summary: "Finished the build" };
    expect(text(feedSentenceHTML(finished, "Finished the build"))).toBe("a finished the build");
  });

  it("reads a signal and a plain summary as Now does, and escapes them", () => {
    const signal = { kind: "signal", actor: "a", summary: "deployed <i>x</i>" };
    const html = feedSentenceHTML(signal);
    expect(html).not.toContain("<i>");
    expect(text(html)).toBe("a noted: deployed <i>x</i>");
    expect(text(feedSentenceHTML({ kind: "finished", actor: "a", summary: "The run scored 4" }))).toBe(
      "a finished: The run scored 4",
    );
  });

  it("gives the clock alone", () => {
    expect(clockTime(new Date(2026, 10, 20, 9, 5).getTime())).toBe("09:05");
  });
});

// An ask's family as the thread route returns it: the first ask, its answer, a
// linked ask the agent posted, the reader's follow-up on the first ask, the
// agent's reply, and the answer to the linked ask, in event id order.
const BOT = { kind: "participant", member: "laptop", agent: "release-bot", session: { id: "s1", name: "release-1-4" } };
const YOU = { kind: "human" };
const at = (minute) => new Date(2026, 10, 21, 14, minute).toISOString();
const entry = (event_id, role, fields = {}) => ({
  event_id,
  role,
  kind: { ask: "question", linked_ask: "question", answer: "answer", decision: "answer", follow_up: "follow_up", reply: "signal" }[role],
  ask_id: "e01",
  summary: "",
  payload: null,
  actor: "laptop",
  author: BOT,
  origin: null,
  created_at: at(Number(event_id.slice(1))),
  ...fields,
});
const family = (more = []) => ({
  event_id: "e01",
  project_id: "checks",
  entries: [
    entry("e01", "ask", { summary: "Cut 1.4 today?", status: "resolved" }),
    entry("e02", "answer", { summary: "re: Cut 1.4 today?", body: "Cut it", author: YOU, actor: "human" }),
    entry("e03", "linked_ask", { ask_id: "e03", parent_id: "e01", summary: "Cut without #89?", status: "resolved" }),
    entry("e04", "follow_up", { summary: 'follow-up on "Cut 1.4 today?": wait for #88', body: "wait for #88", author: YOU, actor: "human", delivered_at: at(10) }),
    entry("e05", "reply", { summary: "holding, #88 lands in about 2h" }),
    entry("e06", "answer", { ask_id: "e03", summary: "re: Cut without #89?", body: "yes", author: YOU, actor: "human" }),
    ...more,
  ],
});

describe("an ask's thread", () => {
  it("reads the family in time order, with a linked ask's own answer set in under it", () => {
    const rows = threadRows(family(), { now: Date.parse(at(30)) });
    expect(rows.map((row) => row.id)).toEqual(["e01", "e02", "e03", "e06", "e04", "e05"]);
    expect(rows.map((row) => row.nested)).toEqual([false, false, false, true, false, false]);
    expect(rows.map((row) => row.linked)).toEqual([false, false, true, true, false, false]);
  });

  it("says who and what at each step", () => {
    const rows = threadRows(family(), { now: Date.parse(at(30)) });
    expect(rows.map((row) => text(row.html))).toEqual([
      "release-1-4 asked: Cut 1.4 today?",
      "you answered: Cut it",
      "release-1-4 asked: Cut without #89?",
      "you answered: yes",
      "you followed up: wait for #88",
      "release-1-4 replied: holding, #88 lands in about 2h",
    ]);
    expect(rows.map((row) => row.glyph)).toEqual(["question", "answer", "question", "answer", "follow_up", "signal"]);
    expect(rows.map((row) => row.at)).toEqual([at(1), at(2), at(3), at(6), at(4), at(5)]);
  });

  it("notes a linked ask's state and a follow-up's delivery under them", () => {
    const rows = threadRows(family(), { now: Date.parse(at(30)) });
    expect(rows[2].note).toBe("linked ask · answered");
    expect(rows[2].waiting).toBe(false);
    expect(rows[4].note).toBe("Delivered 14:10, given to the agent");
    const open = threadRows(
      { event_id: "e01", entries: [entry("e01", "ask", { status: "resolved" }), entry("e03", "linked_ask", { ask_id: "e03", parent_id: "e01", status: "action" })] },
      { now: Date.parse(at(30)) },
    );
    expect(open[1].note).toBe("linked ask · waiting on you");
    expect(open[1].waiting).toBe(true);
  });

  it("waits on an ended session only for that session's own ask", () => {
    const thread = {
      event_id: "e01",
      entries: [
        entry("e01", "ask", { status: "resolved" }),
        entry("e02", "follow_up", { body: "a", author: YOU }),
        entry("e03", "linked_ask", { ask_id: "e03", parent_id: "e01", status: "resolved" }),
        entry("e04", "follow_up", { ask_id: "e03", body: "b", author: YOU }),
      ],
    };
    const rows = threadRows(thread, { now: Date.parse(at(30)), ended: "release-1-4", endedAsk: "e01" });
    expect(rows.find((row) => row.id === "e02").note).toBe("Sent, given to the agent when release-1-4 resumes");
    expect(rows.find((row) => row.id === "e04").note).toBe("Sent, not yet given to the agent");
    expect(rows.map((row) => row.askId)).toEqual(["e01", "e01", "e03", "e03"]);
  });

  it("reads an answer the agent marked as its pick without the suffix", () => {
    const rows = threadRows({
      event_id: "e01",
      entries: [entry("e01", "ask", { summary: "Which port?" }), entry("e02", "answer", { body: "8080 (recommended)", author: YOU })],
    });
    expect(text(rows[1].html)).toBe("you answered: 8080");
    expect(text(replySentenceHTML({ kind: "answer", actor: "human", summary: "re: x", payload: { body: "8080 (recommended)" } }))).toBe(
      "you answered: 8080",
    );
    expect(lastTold({ answer: { body: "8080 (recommended)" } })).toBe("8080");
  });

  it("reads a decision as what was decided, with its note", () => {
    const rows = threadRows({
      event_id: "e01",
      entries: [
        entry("e01", "ask", { kind: "approval", summary: "Run the migration?", status: "resolved" }),
        entry("e02", "decision", { decision: "approved", body: "Approved: staging only", payload: { decision: "approved", note: "staging only" }, author: YOU, actor: "human" }),
      ],
    });
    expect(text(rows[0].html)).toBe("release-1-4 asked for a decision: Run the migration?");
    expect(text(rows[1].html)).toBe("you approved: staging only");
  });

  it("escapes what the agent and the reader wrote", () => {
    const rows = threadRows({
      event_id: "e01",
      entries: [entry("e01", "ask", { summary: "<b>x</b>" }), entry("e02", "follow_up", { body: "<img src=x>", author: YOU })],
    });
    expect(rows.map((row) => row.html).join("")).not.toMatch(/<img|<b>x/);
  });
});

describe("a follow-up's delivery", () => {
  const now = Date.parse(at(30));
  it("says Delivered with the time it was given to the agent", () => {
    expect(followUpStatus({ delivered_at: at(10) }, { now })).toBe("Delivered 14:10, given to the agent");
  });

  it("says it was sent and not yet given, while the session runs", () => {
    expect(followUpStatus({}, { now })).toBe("Sent, not yet given to the agent");
  });

  it("names the session it waits for when that session has ended", () => {
    expect(followUpStatus({}, { now, ended: "feat-payments" })).toBe("Sent, given to the agent when feat-payments resumes");
  });
});

describe("an answered ask's state", () => {
  it("adds a follow-up and the linked asks to the outcome", () => {
    expect(askStateWords("Answered", { followedUp: true, linked: 1 })).toEqual({
      line: "Answered · followed up · 1 linked ask",
      title: "Answered, followed up",
    });
    expect(askStateWords("Approved", { followedUp: false, linked: 2 })).toEqual({ line: "Approved · 2 linked asks", title: "Approved" });
    expect(askStateWords("Answered", {})).toEqual({ line: "Answered", title: "Answered" });
  });

  it("is followed up only once it is answered or decided, and never on an enrolment", () => {
    expect(canFollowUp({ kind: "question", status: "resolved" })).toBe(true);
    expect(canFollowUp({ kind: "approval", status: "resolved", payload: {} })).toBe(true);
    expect(canFollowUp({ kind: "question", status: "action" })).toBe(false);
    expect(canFollowUp({ kind: "idea", status: "resolved" })).toBe(false);
    expect(canFollowUp({ kind: "approval", status: "resolved", payload: { action: "enrol_request" } })).toBe(false);
  });

  it("quotes what the agent was told last: the newest follow-up, else the answer or decision", () => {
    expect(lastTold({ answer: { body: "8080" } })).toBe("8080");
    expect(lastTold({ answer: { body: "8080" }, follow_ups: [{ body: "9090" }, { body: "9091" }] })).toBe("9091");
    expect(lastTold({ decision: { decision: "approved", note: "staging only" } })).toBe("Approved: staging only");
    expect(lastTold({ decision: { decision: "declined", note: null } })).toBe("Declined");
  });
});

describe("a linked ask's line", () => {
  it("names the ask it follows from", () => {
    expect(parentLine({ event_id: "e01", summary: "Cut 1.4 today?" })).toBe("re: Cut 1.4 today?");
    expect(parentLine({ event_id: "e01", summary: null })).toBe("re: an ask that was pruned");
    expect(parentLine(undefined)).toBe("");
  });
});

// An open ask the reader nudged: the hub derives who it waits on from the
// thread, and the newest nudge carries the agent's reply once there is one.
const nudged = (fields = {}, nudge = {}) =>
  ask("rh", "Use balance fallback?", {
    author: { kind: "participant", member: "laptop", agent: "claude-roundhouse", session: { id: "s-rh", name: "claude-roundhouse" } },
    waiting_on: "agent",
    nudge: { event_id: "n1", ask: "context", note: "What does 95% mean?", at: at(2), actor: "human", delivered_at: null, reply: null, ...nudge },
    ...fields,
  });

describe("an ask that waits on its agent", () => {
  it("can wait: it leaves Needs you and the count until the agent replies", () => {
    const item = nudged();
    expect(canWait(item, { now: NOW })).toBe(true);
    const split = needsYou({ waiting: 2, waiting_items: [item, ask("b", "Now?")] }, { now: NOW });
    expect(split.now.map((each) => each.summary)).toEqual(["Now?"]);
    expect(split.later).toEqual([item]);
    expect(needsYouCount({ waiting: 2, waiting_items: [item, ask("b", "Now?")] }, { now: NOW })).toBe(1);
  });

  it("returns to Needs you once the agent has replied", () => {
    const item = nudged({ waiting_on: "human" }, { reply: { respond: "context", body: "95% of calls", at: at(20), event_id: "r1" } });
    expect(canWait(item, { now: NOW })).toBe(false);
  });

  it("says who it waits on, what was asked and when, in words and a neutral pill", () => {
    expect(nudgeState(nudged(), { now: Date.parse(at(30)) })).toEqual({
      tone: "agent",
      pill: "Waiting on claude-roundhouse",
      words: `asked for more ${clockTime(Date.parse(at(2)))}`,
    });
  });

  it("names the relevance question and when the agent was given it", () => {
    const item = nudged({}, { ask: "relevance", note: null, delivered_at: at(3) });
    expect(nudgeState(item, { now: Date.parse(at(30)) }).words).toBe(`asked if still relevant ${clockTime(Date.parse(at(2)))} \u00b7 given ${clockTime(Date.parse(at(3)))}`);
  });

  it("is a copper Updated pill once the agent added context", () => {
    const item = nudged({ waiting_on: "human" }, { reply: { respond: "context", body: "x", at: at(20), event_id: "r1" } });
    expect(nudgeState(item, { now: Date.parse(at(30)) })).toEqual({
      tone: "updated",
      pill: `Updated ${clockTime(Date.parse(at(20)))}`,
      words: "claude-roundhouse added context",
    });
  });

  it("is Still relevant once the agent confirmed it", () => {
    const item = nudged({ waiting_on: "human" }, { reply: { respond: "relevant", body: null, at: at(20), event_id: "r1" } });
    expect(nudgeState(item, { now: Date.parse(at(30)) })).toEqual({
      tone: "updated",
      pill: `Still relevant ${clockTime(Date.parse(at(20)))}`,
      words: "claude-roundhouse says it still matters",
    });
  });

  it("says nothing for an ask nobody nudged, and for one already answered", () => {
    expect(nudgeState(ask("a", "Plain?"))).toBeNull();
    expect(nudgeState(nudged({ status: "resolved", waiting_on: undefined }))).toBeNull();
  });
});

describe("a nudge in an ask's thread", () => {
  const nudgeRows = () =>
    threadRows(
      family([
        entry("e07", "nudge", { kind: "nudge", ask_id: "e01", summary: "more context wanted", body: "What does 95% mean?", payload: { ask: "context", note: "What does 95% mean?" }, author: YOU, actor: "human", delivered_at: at(8) }),
        entry("e08", "reply", { respond: "context", body: "95% of calls", summary: "context added" }),
        entry("e09", "nudge", { kind: "nudge", ask_id: "e01", summary: "still relevant?", payload: { ask: "relevance" }, author: YOU, actor: "human" }),
      ]),
      { now: Date.parse(at(30)) },
    ).filter((row) => ["e07", "e08", "e09"].includes(row.id));

  it("reads the nudge as the reader's own word and the reply as added context", () => {
    expect(nudgeRows().map((row) => text(row.html))).toEqual([
      "you asked for more: What does 95% mean?",
      "release-1-4 added context: 95% of calls",
      "you asked if it is still relevant",
    ]);
  });

  it("marks the nudge row and gives it the delivery a follow-up has", () => {
    const [first, reply, second] = nudgeRows();
    expect(first.nudge).toBe(true);
    expect(first.glyph).toBe("nudge");
    expect(first.note).toBe("Delivered 14:08, given to the agent");
    expect(reply.nudge).toBeFalsy();
    expect(reply.glyph).toBe("signal");
    expect(second.note).toBe("Sent, not yet given to the agent");
  });

  it("says the agent replied when a reply follows a nudge the hub never marked given", () => {
    const rows = threadRows(
      family([
        entry("e07", "nudge", { kind: "nudge", payload: { ask: "context" }, author: YOU, actor: "human" }),
        entry("e08", "reply", { respond: "context", body: "x" }),
      ]),
      { now: Date.parse(at(30)) },
    );
    expect(rows.find((row) => row.id === "e07").note).toBe("The agent replied");
  });

  it("reads a confirmation that carries no words", () => {
    const rows = threadRows(family([entry("e08", "reply", { respond: "relevant", body: null, summary: "still relevant" })]), { now: Date.parse(at(30)) });
    expect(text(rows.find((row) => row.id === "e08").html)).toBe("release-1-4 says it still matters");
  });

  it("escapes what the reader and the agent wrote", () => {
    const rows = threadRows(
      family([
        entry("e07", "nudge", { kind: "nudge", body: "<img src=x>", author: YOU, actor: "human", payload: { ask: "context", note: "<img src=x>" } }),
        entry("e08", "reply", { respond: "context", body: "<b>x</b>" }),
      ]),
    );
    expect(rows.find((row) => row.id === "e07").html).not.toContain("<img");
    expect(rows.find((row) => row.id === "e08").html).not.toContain("<b>x</b>");
  });

  it("reads a withdrawn ask as an outcome in ink, with the agent's reason", () => {
    const rows = threadRows(
      family([entry("e07", "answer", { ask_id: "e01", summary: "re: Cut 1.4 today?", body: null, payload: { withdrawn: true, reason: "done in #212" } })]),
    );
    expect(text(rows.find((row) => row.id === "e07").html)).toBe("Withdrawn by release-1-4: done in #212");
  });

  it("reads a nudge on Now's stream as the reader nudging an ask", () => {
    const html = feedSentenceHTML({ kind: "nudge", actor: "human", author: YOU, summary: 'still relevant? "Bump the pin?"', payload: { ask: "relevance" } });
    expect(text(html)).toBe('you nudged an ask: still relevant? "Bump the pin?"');
  });

  it("reads the same sentences on the project's feed", () => {
    expect(text(replySentenceHTML({ kind: "nudge", actor: "human", author: YOU, summary: "x", payload: { ask: "context", note: "why 95%?" } }))).toBe("you asked for more: why 95%?");
    expect(text(replySentenceHTML({ kind: "nudge", actor: "human", author: YOU, summary: "x", payload: { ask: "relevance" } }))).toBe("you asked if it is still relevant");
    expect(text(replySentenceHTML({ kind: "answer", author: BOT, summary: "re: x", payload: { withdrawn: true, reason: "done" } }))).toBe("Withdrawn by release-1-4: done");
  });
});

describe("the context an agent added", () => {
  it("lists each added body under who added it and when, oldest first", () => {
    const thread = family([
      entry("e07", "reply", { respond: "context", body: "95% of calls" }),
      entry("e08", "reply", { respond: "relevant", body: "still matters" }),
      entry("e09", "reply", { respond: "context", body: "and the rest", ask_id: "e03" }),
      entry("e10", "reply", { respond: "context", body: "second note" }),
    ]);
    expect(addedContext(thread, "e01").map((each) => [each.id, each.by, each.at, each.body])).toEqual([
      ["e07", "release-1-4", at(7), "95% of calls"],
      ["e10", "release-1-4", at(10), "second note"],
    ]);
  });

  it("is empty when nothing was added", () => {
    expect(addedContext(family(), "e01")).toEqual([]);
    expect(addedContext(null, "e01")).toEqual([]);
  });
});
