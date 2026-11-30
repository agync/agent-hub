// Now: one stream of what the reader's sessions did, in three tiers. What needs
// the reader, each ask a sentence with its answer at the end of the line; what
// changed since they looked, by project; and the quiet rest, folded. A written
// line opens it and a calm one closes it. Everything is read off the one Home
// response, so painting the screen is one request however much it shows.

import { api } from "./api.mjs";
import { bylineOf, foldSessions, liveCountText } from "./author.mjs";
import { answerLabel, answerOptions, esc, glyph, kindMark, kindName, main, paint, projectName, recMark, stale } from "./dom.mjs";
import { EMPTY_COPY, emptyStateHTML } from "./empty.mjs";
import { formatEventSummary } from "./feed.mjs";
import { glyphSvg } from "./glyphs.mjs";
import { actOnIdea, answer, answerWith, approve, declineApproval, followUpAction, named } from "./inbox.mjs";
import { clearSelection, registerScreen, selectRow } from "./keys.mjs";
import {
  askSentenceHTML,
  endingLine,
  feedSentenceHTML,
  needsYou,
  nudgeState,
  parentLine,
  placeTime,
  readSnoozes,
  sinceAndQuiet,
  sinceOldest,
  snooze,
  summaryHTML,
  unsnooze,
} from "./now-model.mjs";
import { render } from "./router.mjs";
import { installShellLayout, shellHTML, shellStageHead } from "./shell-layout.mjs";
import { deadlineWords, stamp } from "./time.mjs";
import { toast } from "./toast.mjs";

// What the stream shows: everything, or one tier. The Inbox's address is Now
// showing what needs the reader, so an old link lands on the same asks.
const SHOWS = {
  "": "All",
  needs: "Needs you",
  since: "Since you looked",
};

function showFromHash() {
  const [path, query = ""] = location.hash.replace(/^#/, "").split("?");
  if (path.split("/")[1] === "inbox") return "needs";
  const show = new URLSearchParams(query).get("show") || "";
  return Object.hasOwn(SHOWS, show) ? show : "";
}

const hrefFor = (show) => (show ? `#/home?show=${show}` : "#/home");

// The quiet tier stays as the reader left it while they act on the asks above.
let quietOpen = false;

const clock = (size = 16) => glyphSvg("clock", { size, strokeWidth: 1.8 });

const shortId = (id) => String(id || "").slice(-6);

// A receipt reference: a mono id that is a link to what it names.
const ref = (href, id, label) =>
  `<a class="now-ref" href="${esc(href)}" aria-label="${esc(label)}">${esc(shortId(id))}</a>`;

const KIND_WORD = { approval: "Approval", question: "Question", idea: "Idea" };

// The ledger beside an ask: what it is and where, the event, the session it
// was asked in, the artifact it points at, and when it stops waiting.
function askReceipts(item, snoozedUntil) {
  const project = item.project_id;
  const lines = [
    `<span class="now-r now-r-kind">${esc(KIND_WORD[item.kind] || "Ask")} in ${esc(projectName(item))}</span>`,
  ];
  const by = bylineOf(item).receipts;
  if (by) lines.push(`<span class="now-r now-r-by">${esc(by)}</span>`);
  const where = [ref(`#/inbox?open=${encodeURIComponent(item.event_id)}`, item.event_id, `Event ${item.event_id}`)];
  if (item.session_id) {
    where.push(
      `in ${ref(
        `#/projects/${encodeURIComponent(project)}/sessions?id=${encodeURIComponent(item.session_id)}`,
        item.session_id,
        `Session ${item.session_id}`,
      )}`,
    );
  } else {
    where.push(`asked ${esc(placeTime(Date.parse(item.created_at)))}`);
  }
  lines.push(`<span class="now-r">${where.join(" ")}</span>`);
  const artifact = item.payload && typeof item.payload.artifact_id === "string" ? item.payload.artifact_id : "";
  if (artifact) {
    lines.push(
      `<span class="now-r">artifact ${ref(
        `#/artifacts/${encodeURIComponent(artifact)}?project=${encodeURIComponent(project)}`,
        artifact,
        `Artifact ${artifact}`,
      )}</span>`,
    );
  }
  const due = item.expires_at ? deadlineWords(item.expires_at, item.on_expiry) : "";
  if (due) lines.push(`<span class="now-r now-r-due">${clock(14)}${esc(due)}</span>`);
  if (snoozedUntil) {
    lines.push(`<span class="now-r now-r-due">${clock(14)}snoozed until ${esc(placeTime(snoozedUntil))}</span>`);
  }
  return lines.join("");
}

const kbd = (key) => `<kbd aria-hidden="true">${esc(key)}</kbd>`;

// A question's suggested answers. Each is a control that answers with the
// option as the agent wrote it. The keys follow the order answerOptions gives:
// the pick is 1 and the others follow in the agent's order. When the agent
// marked a pick it is one button, the other answers and Reply are folded under
// a disclosure, and 2 to 9 still answer a folded option without opening it.
// With no pick every answer is a row, and Reply is the last of them.
function answerList(item, options) {
  const id = esc(item.event_id);
  const summary = esc(item.summary);
  const choose = (option, at, cls, inner) =>
    `<button type="button" class="${cls}" data-now="choose" data-id="${id}" data-summary="${summary}" data-key="${at + 1}" data-choice="${esc(option.value)}" data-label="${esc(option.label)}">${inner}</button>`;
  const row = (option, at) =>
    choose(
      option,
      at,
      "now-opt",
      `<span class="now-opt-n" aria-hidden="true">${at + 1}</span><span class="now-opt-label">${esc(option.label)}</span>${kbd(at + 1)}`,
    );
  const reply = `<button type="button" class="now-opt now-opt-reply" data-now="reply" data-id="${id}" data-summary="${summary}" data-key="r"><span class="now-opt-n" aria-hidden="true">r</span><span class="now-opt-label">Reply in my own words</span>${kbd("r")}</button>`;
  const pickAt = options.findIndex((option) => option.recommended);
  if (pickAt < 0) {
    return `<span class="now-ans"><span class="now-list" role="group" aria-label="Answers">${options.map(row).join("")}${reply}</span></span>`;
  }
  const rest = options.map((option, at) => (at === pickAt ? "" : row(option, at))).join("");
  const others = options.length - 1;
  const list = `now-fold-${esc(item.event_id)}`;
  const pick = choose(
    options[pickAt],
    pickAt,
    "now-pick",
    `<span class="now-opt-label">${esc(options[pickAt].label)}</span>${recMark()}${kbd(pickAt + 1)}`,
  );
  const toggle = `<button type="button" class="now-fold" data-now="more" aria-expanded="false" aria-controls="${list}"><span>${others} other ${others === 1 ? "answer" : "answers"}, or reply</span>${glyphSvg("chevronDown", { size: 16, strokeWidth: 1.8 })}</button>`;
  return `<span class="now-ans">${pick}${toggle}<span class="now-list" id="${list}" role="group" aria-label="Other answers" hidden>${rest}${reply}</span></span>`;
}

// The verbs at the end of an ask's line. The first is the primary, which only
// the focused row fills. Each button names the keys that press it.
function askActions(item, snoozedUntil) {
  const id = esc(item.event_id);
  const summary = esc(item.summary);
  const open = `<a class="now-sec now-read" href="#/inbox?open=${encodeURIComponent(item.event_id)}" data-open data-id="${id}">Open ${kbd("o")}</a>`;
  const button = (verb, label, keys, extra = "", primary = false) =>
    `<button type="button" class="${primary ? "now-pri" : ""}" data-now="${verb}" data-id="${id}" data-summary="${summary}" data-key="${keys}"${extra}>${esc(label)}${kbd(keys.split(" ")[0])}</button>`;
  const verbs = [];
  const foot = [];
  if (item.kind === "approval") {
    verbs.push(button("approve", "Approve", "1 a", "", true), button("decline", "Decline", "2"));
  } else if (item.kind === "question") {
    const options = answerOptions(item.payload).slice(0, 9);
    if (options.length) verbs.push(answerList(item, options));
    else {
      verbs.push(
        `<button type="button" class="now-pri" data-now="reply" data-id="${id}" data-summary="${summary}" data-key="1 r">Reply${kbd("1")}</button>`,
      );
    }
  } else if (item.kind === "idea") {
    verbs.push(button("resolve", "Resolve", "1 e", "", true), button("clear", "Clear", "2"));
  }
  // Snoozing has a key and a control: the key on a keyboard, and the button on
  // a row that is already snoozed, where bringing it back is the one thing to do.
  if (snoozedUntil) verbs.push(button("unsnooze", "Bring back", "s"));
  else verbs.push(`<button type="button" class="now-key-only" data-now="snooze" data-id="${id}" data-summary="${summary}" data-key="s" tabindex="-1" aria-hidden="true" hidden></button>`);
  foot.push(open);
  return { html: verbs.join(""), foot: foot.join("") };
}

// Where a nudged ask stands, in words and not colour alone: a hollow dot and a
// neutral pill while it waits on its agent, a filled dot and a copper pill once
// the agent replied and it is the reader's again. The words beside it say what
// was asked and when. The row keeps its place and offers nothing for the nudge.
function nudgeLine(item) {
  const state = nudgeState(item);
  if (!state) return "";
  return `<span class="now-state"><span class="now-pill is-${state.tone}"><span class="now-pill-dot" aria-hidden="true"></span>${esc(state.pill)}</span><span class="now-state-words">${esc(state.words)}</span></span>`;
}

export function askRow(item, snoozes, later) {
  const until = snoozes[item.event_id] || 0;
  const acts = askActions(item, until);
  const mark = later
    ? `<span class="now-k now-k-later" aria-hidden="true">${clock()}</span><span class="sr-only">Can wait. ${esc(kindName(item.kind))}</span>`
    : `<span class="now-k">${glyph(item.kind)}</span>`;
  return `<div class="row now-row now-ask${later ? " is-later" : ""}" data-item="${esc(item.event_id)}">
    <div class="now-main">
      ${mark}
      <div class="now-body">
        <p class="now-s"><a class="now-ask-open" href="#/inbox?open=${encodeURIComponent(item.event_id)}" data-open data-id="${esc(item.event_id)}">${askSentenceHTML(item)}${item.parent ? `<span class="now-re">${esc(parentLine(item.parent))}</span>` : ""}</a>${nudgeLine(item)}<span class="now-acts">${acts.html}</span><span class="now-foot">${acts.foot}</span></p>
      </div>
      ${stamp(item.created_at)}
    </div>
    <div class="now-mar now-rc">${askReceipts(item, until)}</div>
  </div>`;
}

const feedHref = (event) =>
  `#/projects/${encodeURIComponent(event.project_id)}/feed?event=${encodeURIComponent(event.id)}`;

// A row for something that happened: the session and what it did, in the words
// the feed uses, opening the event in its project's feed. The receipt is the
// event and, for a publish, the artifact.
export function eventRow(event, quiet = false) {
  const by = bylineOf(event).receipts;
  const receipts = [
    ...(by ? [`<span class="now-r now-r-by">${esc(by)}</span>`] : []),
    `<span class="now-r">${ref(feedHref(event), event.id, `Event ${event.id}`)}${event.inbox_status === "unread" ? " unread" : ""}</span>`,
  ];
  const artifact = event.payload && typeof event.payload.artifact_id === "string" ? event.payload.artifact_id : "";
  if (event.kind === "artifact" && artifact) {
    receipts.push(
      `<span class="now-r">artifact ${ref(
        `#/artifacts/${encodeURIComponent(artifact)}?project=${encodeURIComponent(event.project_id)}`,
        artifact,
        `Artifact ${artifact}`,
      )}</span>`,
    );
  }
  return `<div class="row now-row now-event${quiet ? " is-quiet" : ""}">
    <div class="now-main">
      <span class="now-k">${glyph(event.kind)}</span>
      <div class="now-body">
        <p class="now-s"><a class="now-open" href="${esc(feedHref(event))}" data-open data-id="${esc(event.id)}">${feedSentenceHTML(event, formatEventSummary(event))}</a></p>
      </div>
      ${stamp(event.created_at)}
    </div>
    <div class="now-mar now-rc">${receipts.join("")}</div>
  </div>`;
}

// A ledger line that is not a row: a tier's heading, a project's, the opening
// and the end. It still carries the margin, so the rule beside the stream runs
// unbroken.
const ledger = (cls, mainHTML, marHTML = "") =>
  `<div class="now-lr ${cls}"><div class="now-main">${mainHTML}</div><div class="now-mar">${marHTML}</div></div>`;

const tierGlyph = {
  need: kindMark("approval"),
  since: kindMark("signal"),
  quiet: glyphSvg("chevronDown", { size: 14, strokeWidth: 2 }),
};

function needsTier(asks, snoozes) {
  const count = asks.now.length + asks.unlisted;
  const sub = asks.later.length ? `<span class="now-sub">and ${asks.later.length} can wait</span>` : "";
  // The hub sends no id past the list, so the note opens the oldest listed ask,
  // and the unlisted ones follow it with j.
  const oldest = [...asks.now, ...asks.later].sort((a, b) => Date.parse(a.created_at) - Date.parse(b.created_at))[0];
  const more = `${asks.unlisted} more ${asks.unlisted === 1 ? "ask is" : "asks are"} waiting and not listed here.`;
  const unlisted = asks.unlisted
    ? ledger(
        "now-note",
        `<p class="now-more">${oldest ? `<a href="#/inbox?open=${encodeURIComponent(oldest.event_id)}">${more}</a>` : more}</p>`,
      )
    : "";
  return `<section class="now-tier" aria-labelledby="now-needs">
    ${ledger("now-t is-need", `<h2 class="section-label now-label" id="now-needs">${tierGlyph.need}Needs you · <span class="now-n">${count}</span></h2>${sub}`)}
    ${asks.now.map((item) => askRow(item, snoozes, false)).join("")}
    ${asks.later.map((item) => askRow(item, snoozes, true)).join("")}
    ${unlisted}
  </section>`;
}

function sinceTier(since, count) {
  const projects = since.length;
  const groups = since
    .map((group) => {
      const more = group.more
        ? ledger(
            "now-note",
            `<a class="now-more" href="#/projects/${encodeURIComponent(group.id)}/feed">${group.more} more in ${esc(group.name)}</a>`,
          )
        : "";
      return `${ledger(
        "now-grp",
        `<h3 class="now-grp-name">${esc(group.name)} <span class="now-n">${group.rows.length + group.more}</span></h3>`,
      )}${group.rows.map((event) => eventRow(event)).join("")}${more}`;
    })
    .join("");
  return `<section class="now-tier" aria-labelledby="now-since">
    ${ledger(
      "now-t is-gap",
      `<h2 class="section-label now-label" id="now-since">${tierGlyph.since}Since you looked · <span class="now-n">${count}</span></h2><span class="now-sub is-where">in ${projects} ${projects === 1 ? "project" : "projects"}</span><button type="button" class="now-seen" data-now="seen" data-screen-key="E">Mark seen${kbd("E")}</button>`,
    )}
    ${groups}
  </section>`;
}

function quietTier(quiet) {
  return `<section class="now-tier" aria-labelledby="now-quiet-label">
    ${ledger(
      "now-t is-gap",
      `<h2 class="section-label now-label" id="now-quiet-label">${tierGlyph.quiet}Quiet · <span class="now-n">${quiet.length}</span></h2><span class="now-sub">seen before, folded</span><button type="button" class="now-show" data-now="quiet" data-screen-key="q" aria-expanded="${quietOpen}" aria-controls="now-quiet">${quietOpen ? "Hide" : "Show"}${kbd("q")}</button>`,
    )}
    <div class="now-quiet" id="now-quiet"${quietOpen ? "" : " hidden"}>${quiet.map((event) => eventRow(event, true)).join("")}</div>
  </section>`;
}

function chips(show, asks, sinceCount) {
  const counts = { "": "", needs: asks.now.length + asks.unlisted, since: sinceCount };
  return Object.entries(SHOWS)
    .map(
      ([key, label]) =>
        `<button type="button" class="chip" data-now="show" data-show="${key}" aria-pressed="${show === key}">${esc(label)}${
          key ? ` <span class="now-n">${counts[key]}</span>` : ""
        }</button>`,
    )
    .join("");
}

// The keys that move and open need a row to act on, so their hints go with the
// rows; the shortcut list opens from anywhere.
const HINTS = `<span class="now-hints" aria-hidden="true"><span class="now-hint-row">${kbd("j")}${kbd("k")} move</span><span class="now-hint-row">${kbd("o")} open</span><span>${kbd("?")} keys</span></span>`;

function headerMeta(oldest) {
  const date = new Date();
  const day = date.toLocaleDateString("en-GB", { weekday: "short", day: "numeric", month: "short" });
  return [`${day}, ${placeTime(date.getTime())}`, oldest === null ? "" : `new since ${placeTime(oldest)}`]
    .filter(Boolean)
    .join(" · ");
}

// The margin beside the opening line names three, each on one line, so the
// list sits beside the line without stretching its row, and the rest are a
// link to Sessions.
const LIVE_SHOWN = 3;

// The agents in a session, each named once. The machines they run on are the
// Sessions screen's to show.
function agentsIn(participants) {
  const agents = [];
  for (const p of participants || []) {
    const agent = p && !p.left_at && typeof p.agent === "string" ? p.agent : "";
    if (agent && !agents.includes(agent)) agents.push(agent);
  }
  return agents.join(", ");
}

// The sessions working now, across projects, children folded under their
// parent: one line each, the session in 600, then its project and its agents
// in mono, and its subagents as a count. A line too long for the margin ends
// in an ellipsis and carries its whole text as its title.
function liveSessionsHTML(folded) {
  if (!folded.length) return "";
  const rows = folded.slice(0, LIVE_SHOWN).map(({ session, children }) => {
    const project = session.project_display_name || session.project_id || "";
    const meta = [[project, agentsIn(session.participants)].filter(Boolean).join(" · "), children.length ? `+${children.length}` : ""]
      .filter(Boolean)
      .join(" ");
    const name = session.session_name || session.id;
    const href = `#/projects/${encodeURIComponent(session.project_id)}/sessions?id=${encodeURIComponent(session.id)}`;
    return `<li class="now-live-row" title="${esc([name, meta].filter(Boolean).join("  "))}"><a class="now-live-name" href="${esc(href)}">${esc(name)}</a><span class="now-live-meta mono">${esc(meta)}</span></li>`;
  });
  return `<ul class="now-live" aria-label="Live sessions">${rows.join("")}</ul>`;
}

// The block is three lines and the sessions: its label with the node on the
// same line, the count with the link to the rest, and one line per session,
// so it sits beside the opening line without stretching its row.
function introMargin(data, live) {
  const node = [data.node?.host, data.node?.mode].filter((part) => typeof part === "string" && part);
  const label = `<p class="now-mar-head"><span class="section-label now-mar-label">Working now</span>${
    node.length ? `<span class="now-node">${esc(node.join(" · "))}</span>` : ""
  }</p>`;
  // The head counts what the rows below it show. A hub that would not list its
  // sessions says so, in ink: an empty list and a failed one are not the same.
  if (!live) return `${label}<p class="now-who">Could not list live sessions.</p>`;
  const folded = foldSessions(live, { live: true });
  const left = folded.length - Math.min(folded.length, LIVE_SHOWN);
  const rest = left > 0 ? `<a class="now-live-more" href="#/sessions">${left} more</a>` : "";
  return `${label}<p class="now-who"><span>${esc(liveCountText(live))}</span>${rest}</p>${liveSessionsHTML(folded)}`;
}

export async function now(gen) {
  const show = showFromHash();
  const [data, live] = await Promise.all([
    api("/api/v1/home"),
    // The margin is a nicety: a hub that cannot list them leaves it to say so.
    api("/api/v1/sessions?live=1").then((answer) => answer.sessions || []).catch(() => null),
  ]);
  if (stale(gen)) return data;
  const at = Date.now();
  const snoozes = readSnoozes(at);
  const asks = needsYou(data, { now: at, snoozes });
  const { since, quiet, count: sinceCount } = sinceAndQuiet(data);
  const oldest = sinceOldest(since);
  const needs = asks.now.length + asks.unlisted;
  const anyAsk = needs + asks.later.length > 0;
  const sessions = Math.max(0, Math.trunc(Number(data.sessions_live)) || 0);
  const subagents = Math.max(0, Math.trunc(Number(data.subagents_live)) || 0);

  const summary = summaryHTML({ now: asks.now, later: asks.later.length, since: sinceCount, sessions, subagents, unlisted: asks.unlisted });
  const intro = ledger("now-intro", `<p class="now-sum">${summary}</p>`, introMargin(data, live));

  let tiers = "";
  if (show !== "since" && anyAsk) tiers += needsTier(asks, snoozes);
  if (show !== "needs" && since.length) tiers += sinceTier(since, sinceCount);
  if (!show && quiet.length) tiers += quietTier(quiet);

  let body;
  if (show === "needs" && !anyAsk) {
    body = intro + ledger("now-empty", emptyStateHTML(EMPTY_COPY.needs, {}, { href: "#/home" }));
  } else if (show === "since" && !since.length) {
    body = intro + ledger("now-empty", emptyStateHTML(EMPTY_COPY.since, {}, { href: "#/home" }));
  } else if (!tiers) {
    body = intro + ledger("now-empty", emptyStateHTML(EMPTY_COPY.now, {}, { action: "new-project" }));
  } else {
    const end = endingLine({ needs: show === "since" ? 0 : needs, oldest: show === "needs" ? null : oldest, now: at, scope: show });
    body = intro + tiers + ledger("now-end", `<p class="now-end-line"><span class="now-end-k" aria-hidden="true">${glyphSvg("resolve", { size: 16, strokeWidth: 2 })}</span>${esc(end)}</p>`);
  }

  paint(
    gen,
    shellHTML({
      noIndex: true,
      segment: "now",
      stageHead: shellStageHead("Now", headerMeta(oldest)),
      stageControls: `<div class="shell-controls now-controls" role="toolbar" aria-label="Show">${chips(show, asks, sinceCount)}${HINTS}</div>`,
      stageBody: `<div class="shell-pad now-pad"><div class="now">${body}</div></div>`,
    }),
  );
  installShellLayout(main);
  if (pendingFocus) {
    const focus = pendingFocus;
    pendingFocus = null;
    requestAnimationFrame(focus);
  }
  // The router hands this to the badge, which counts the same payload.
  return data;
}

// Where focus goes once the repaint an action caused has landed.
let pendingFocus = null;

const askRows = () => [...main.querySelectorAll(".now-ask")];

// After an ask is answered it leaves the list, so the row now at its place is
// the next one. Focus goes there, or to the last ask, or to the stream.
function focusAskAt(index) {
  const rows = askRows();
  const row = /** @type {HTMLElement} */ (rows[Math.min(index, rows.length - 1)]);
  if (row) row.focus({ preventScroll: false });
  else /** @type {HTMLElement} */ (main.querySelector(".now-row, .now-sum"))?.focus?.({ preventScroll: true });
}

const failed = (error) => toast(`Nothing changed: ${error.message}`);

async function markSeen(button) {
  button.disabled = true;
  try {
    await markEverythingSeen();
  } finally {
    button.disabled = false;
  }
  toast("Marked everything since you looked as seen.");
}

async function markEverythingSeen() {
  const data = await api("/api/v1/home");
  const { since } = sinceAndQuiet(data);
  const marks = [];
  for (const group of since) {
    let newest = group.rows[0]?.id || "";
    if (!newest) {
      const page = await api(`/api/v1/projects/${encodeURIComponent(group.id)}/feed?limit=1`);
      newest = page.events?.[0]?.id || "";
    }
    if (newest) {
      marks.push(
        api(`/api/v1/projects/${encodeURIComponent(group.id)}/feed/seen`, {
          method: "POST",
          body: JSON.stringify({ event_id: newest }),
        }),
      );
    }
  }
  marks.push(api("/api/v1/inbox/read-all", { method: "POST" }));
  await Promise.all(marks);
  await render();
}

main.addEventListener("click", (event) => {
  const button = /** @type {HTMLElement} */ (/** @type {HTMLElement} */ (event.target).closest("button[data-now]"));
  if (!button || !main.querySelector('.shell[data-segment="now"]')) return;
  const { now: verb, id, summary } = button.dataset;
  const row = button.closest(".now-ask");
  const index = row ? askRows().indexOf(row) : -1;
  const next = () => {
    pendingFocus = () => focusAskAt(index);
  };
  let work = null;
  if (verb === "show") {
    const target = button.dataset.show || "";
    pendingFocus = () => /** @type {HTMLElement} */ (main.querySelector(`[data-now="show"][data-show="${target}"]`))?.focus({ preventScroll: true });
    location.hash = hrefFor(target);
    return;
  }
  if (verb === "quiet") {
    quietOpen = !quietOpen;
    const fold = /** @type {HTMLElement} */ (main.querySelector("#now-quiet"));
    if (fold) fold.hidden = !quietOpen;
    button.setAttribute("aria-expanded", String(quietOpen));
    button.firstChild.textContent = quietOpen ? "Hide" : "Show";
    return;
  }
  if (verb === "more") {
    // The fold opens in place and keeps the focus on its disclosure.
    const open = button.getAttribute("aria-expanded") !== "true";
    button.setAttribute("aria-expanded", String(open));
    const list = document.getElementById(button.getAttribute("aria-controls") || "");
    if (list) list.hidden = !open;
    return;
  }
  if (verb === "seen") work = markSeen(button);
  else if (verb === "approve") work = approve(id, summary).then(() => focusAskAt(index));
  else if (verb === "decline") work = declineApproval(id, summary).then(() => focusAskAt(index));
  else if (verb === "choose") {
    next();
    work = answerWith(id, button.dataset.choice).then(async (queued) => {
      await render();
      if (queued) toast("Queued, will send when online.");
      else {
        toast(`Answered ${named(summary, id)} with \u201c${button.dataset.label || answerLabel(button.dataset.choice)}\u201d, recorded on the feed.`, undefined, {
          action: followUpAction(id),
        });
      }
    });
  } else if (verb === "reply") {
    work = answer(id, button, { onSent: () => focusAskAt(index) });
  } else if (verb === "resolve" || verb === "clear") {
    next();
    work = actOnIdea(id, verb === "clear" ? "cleared" : "resolved", summary);
  } else if (verb === "snooze") {
    snooze(id);
    pendingFocus = () => focusAskAt(index);
    work = render().then(() =>
      toast(`Snoozed ${named(summary, id)} for 1 hour, on this device.`, () => {
        unsnooze(id);
        render().catch(failed);
      }),
    );
  } else if (verb === "unsnooze") {
    unsnooze(id);
    pendingFocus = () => /** @type {HTMLElement} */ (main.querySelector(`.now-ask [data-id="${CSS.escape(id)}"]`)?.closest(".now-ask"))?.focus();
    work = render().then(() => toast(`Brought ${named(summary, id)} back.`));
  }
  if (work) work.catch(failed);
});

// A click on an ask's own ground selects it, which opens it, and on a fine
// pointer at a desktop width a click on the row already open closes it. A
// phone shows every row's verbs, so there is nothing there to close. The
// sentence's link, the verbs and the receipts keep their own clicks. Whether
// the row was open is read when the press starts, since the focus the press
// gives a row selects it before the click lands.
const compact = () => window.matchMedia("(pointer: fine) and (min-width: 720px)").matches;
let pressed = null;

main.addEventListener("pointerdown", (event) => {
  const row = /** @type {HTMLElement} */ (/** @type {HTMLElement} */ (event.target).closest?.(".now-ask"));
  pressed = row ? { row, open: row.tabIndex === 0 } : null;
});
// A press that ends anywhere is forgotten once its click has had its turn.
document.addEventListener("pointerup", () => setTimeout(() => (pressed = null)));
document.addEventListener("pointercancel", () => (pressed = null));

main.addEventListener("click", (event) => {
  const target = /** @type {HTMLElement} */ (event.target);
  const row = /** @type {HTMLElement} */ (target.closest?.(".now-ask"));
  if (!row || target.closest("a, button, input, textarea, select, label")) return;
  // A double-click and a drag that selects the row's words are reading, not
  // choosing, so they leave the row as it was.
  if (event.detail > 1 || !window.getSelection()?.isCollapsed) return;
  if (pressed?.row === row && pressed.open && compact()) clearSelection(row);
  else selectRow(row);
  pressed = null;
});

// Opening a row grows it downward, so the rows above stay where they are and,
// on a fine pointer at a desktop width, the stage scrolls only as far as it
// takes to show the opened row's verbs. A phone's rows do not open, so a tap
// leaves the stream where it is. The row is marked as the reader's choice,
// which is what fades its verbs in.
function reveal(row) {
  row.classList.add("is-chosen");
  if (!compact()) return false;
  row.scrollIntoView({ block: "nearest" });
  return true;
}

// The rows the selection moves through: every ask and event row the reader can
// see, so a folded quiet tier is skipped.
const ROWS = ".now-row:not(.now-quiet[hidden] .now-row)";
registerScreen("home", { rows: ROWS, onSelect: reveal, keepPlace: true });
registerScreen("inbox", { rows: ROWS, onSelect: reveal, keepPlace: true });
