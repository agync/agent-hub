// Nudging an open ask. The reader is not ready to answer, so they ask the
// agent whether the ask still matters, or for more, and the ask stays open:
// it can be answered at any time. A nudge moves the ask to Can wait on Now
// under a neutral "Waiting on <agent>", the agent's reply puts it back in
// Needs you under a copper "Updated" or "Still relevant", context the agent
// adds shows under a labelled 2px rule, and the thread reads each step. The
// controls are two outline buttons with keys on a desktop and two rows under
// "Not ready to answer" under a coarse pointer.
//
// The asks are posted by a member's agent, which is also how the agent's reply
// is written: a signal on the ask's thread carrying `respond`, the same event
// the hub's own reply writer appends. A withdrawn ask has no route a check can
// call, so that outcome is read from a response the check supplies.

import { expect } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { test } from "./app.mjs";
import { api, mcp, structured, toolCall } from "./invariants.mjs";
import { fontsSettled, pinFont, pinnedFontOptions, SCREENSHOT } from "./pinned-font.mjs";

const AGENT = "nudge-bot";
const SCHEMES = ["light", "dark"];
const tokens = new Map();

const item = (hub, id) => `${hub.baseUrl}/#/inbox?open=${encodeURIComponent(id)}`;
const title = (page, name) => page.getByRole("heading", { level: 2, name, exact: true });
const thread = (page) => page.getByRole("region", { name: "Thread" }).getByRole("listitem");
const relevant = (page) => page.getByRole("button", { name: "Still relevant?", exact: true });
const more = (page) => page.getByRole("button", { name: "Ask for more", exact: true });
const card = (page) => page.locator("#item-nudge-card");
const field = (page) => page.getByRole("textbox", { name: "What do you need to know?" });
const asks = (page) => page.locator(".now-ask");
const nudgeRoute = (id) => (request) => request.method() === "POST" && request.url().endsWith(`/api/v1/inbox/${id}/nudge`);

const desktop = (testInfo) => testInfo.project.name === "nudge-desktop";

// An MCP connection on a member's token, as an agent holds one.
async function connect(hub) {
  if (!tokens.has(hub.baseUrl)) {
    await api(hub, "POST", "/api/v1/members", { id: AGENT, display_name: "Nudge bot" });
    tokens.set(hub.baseUrl, (await api(hub, "POST", `/api/v1/members/${AGENT}/token`)).json().token);
  }
  const session = { id: "" };
  const agent = { ...hub, token: tokens.get(hub.baseUrl) };
  await mcp(agent, session, {
    jsonrpc: "2.0",
    id: 1,
    method: "initialize",
    params: { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: AGENT, version: "0.0.0" } },
  });
  await mcp(agent, session, { jsonrpc: "2.0", method: "notifications/initialized" });
  return { session, agent };
}

const call = (connection, name, args) => toolCall(connection.agent, connection.session, name, args);

// An open question and the connection that asked it.
async function post(hub, subject, options = ["Ship it", "Hold"]) {
  const connection = await connect(hub);
  const posted = structured(await call(connection, "question_post", { project_id: hub.projectId, subject, options }));
  expect(posted.event_id, `the question "${subject}" was not posted`).toBeTruthy();
  return { id: posted.event_id, connection };
}

// An open approval, which is nudged the same way.
async function postApproval(hub, summary) {
  const connection = await connect(hub);
  const posted = structured(await call(connection, "signal_append", { project_id: hub.projectId, kind: "approval", summary }));
  expect(posted.event_id, `the approval "${summary}" was not posted`).toBeTruthy();
  return { id: posted.event_id, connection };
}

async function nudge(hub, id, ask, note) {
  const sent = await api(hub, "POST", `/api/v1/inbox/${id}/nudge`, note ? { ask, note } : { ask });
  expect(sent.status, sent.text).toBe(201);
  return sent.json().event_id;
}

// What the agent writes to answer a nudge.
async function respond(hub, connection, id, response, body, nudgeId) {
  await call(connection, "signal_append", {
    project_id: hub.projectId,
    kind: "signal",
    thread_id: id,
    summary: `${response}: ${body || "still relevant"}`,
    payload: { respond: response, body, nudge_id: nudgeId },
  });
}

// An answered ask leaves the queue, so a check leaves the hub as it found it.
const settle = (hub, ...ids) =>
  Promise.all(ids.map((id) => api(hub, "POST", `/api/v1/questions/${id}/answer`, { body: "done" }).catch(() => {})));

const held = async (hub, id) => (await api(hub, "GET", `/api/v1/inbox/${id}`)).json();

const count = async (locator) => Number((await locator.locator(".now-n").textContent()).trim());
const needs = (page) => page.getByRole("button", { name: /^Needs you/ });

test.describe("Still relevant?", () => {
  test("asks the agent, leaves the ask open and opens the next one", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge relevance probe");
    await post(hub, "nudge relevance next");
    await page.goto(item(hub, id));
    await expect(title(page, "nudge relevance probe")).toBeVisible();

    const posted = page.waitForRequest(nudgeRoute(id));
    await relevant(page).click();
    expect((await posted).postDataJSON()).toMatchObject({ ask: "relevance" });

    await expect(page).not.toHaveURL(new RegExp(`open=${id}$`));
    await expect(page.getByRole("status").filter({ hasText: "nudge relevance probe" })).toContainText(`Asked ${AGENT} if`);
    const after = await held(hub, id);
    expect(after.status).toBe("action");
    expect(after.waiting_on).toBe("agent");
    expect(after.nudge.ask).toBe("relevance");
    await settle(hub, id);
  });

  test("nudges an approval the same way", async ({ hub, page }) => {
    const { id } = await postApproval(hub, "nudge approval probe");
    await page.goto(item(hub, id));
    await expect(title(page, "nudge approval probe")).toBeVisible();
    await expect(page.getByRole("button", { name: "Approve", exact: true }).first()).toBeVisible();
    const posted = page.waitForRequest(nudgeRoute(id));
    await relevant(page).click();
    expect((await posted).postDataJSON()).toMatchObject({ ask: "relevance" });
    expect((await held(hub, id)).waiting_on).toBe("agent");
    await api(hub, "POST", `/api/v1/approvals/${id}/decision`, { decision: "decline" });
  });
});

test.describe("Ask for more", () => {
  test("opens a composer in place, with no dialog, and Cancel and Esc close it", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge composer probe");
    await page.goto(item(hub, id));
    await more(page).click();
    await expect(card(page)).toBeVisible();
    await expect(page.getByRole("dialog")).toHaveCount(0);
    await expect(more(page)).toHaveAttribute("aria-expanded", "true");
    await expect(card(page).getByText(`Ask ${AGENT} for more`, { exact: true })).toBeVisible();
    await expect(card(page).getByText("nudge composer probe", { exact: true })).toBeVisible();
    await expect(field(page)).toBeFocused();
    await expect(card(page)).toContainText("The ask stays open and you can still answer it.");
    await expect(card(page)).toContainText(`${AGENT} gets it on its next hub call.`);

    await card(page).getByRole("button", { name: "Cancel" }).click();
    await expect(card(page)).toBeHidden();
    await expect(more(page)).toHaveAttribute("aria-expanded", "false");
    await expect(more(page)).toBeFocused();

    await more(page).click();
    await page.keyboard.press("Escape");
    await expect(card(page)).toBeHidden();
    await expect(title(page, "nudge composer probe")).toBeVisible();
    await settle(hub, id);
  });

  test("sends the note with Ctrl+Enter, opens the next ask and reads in the thread", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge note probe");
    await post(hub, "nudge note next");
    await page.goto(item(hub, id));
    await more(page).click();
    await field(page).fill("What does 95% mean here?");
    const posted = page.waitForRequest(nudgeRoute(id));
    await page.keyboard.press("Control+Enter");
    expect((await posted).postDataJSON()).toMatchObject({ ask: "context", note: "What does 95% mean here?" });
    await expect(page).not.toHaveURL(new RegExp(`open=${id}$`));
    await expect(page.getByRole("status").filter({ hasText: "nudge note probe" })).toContainText(`Asked ${AGENT} for more on`);

    await page.goto(item(hub, id));
    await expect(title(page, "nudge note probe")).toBeVisible();
    await expect(page.getByText(`Waiting on ${AGENT}`, { exact: true })).toBeVisible();
    const row = thread(page).filter({ hasText: "you asked for more: What does 95% mean here?" });
    await expect(row).toContainText("Sent, not yet given to the agent");
    // The ask still waits on the reader too: the reply field stays.
    await expect(page.getByRole("textbox", { name: "Your answer" })).toBeVisible();
    await settle(hub, id);
  });

  test("the note is optional", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge blank probe");
    await page.goto(item(hub, id));
    await more(page).click();
    const posted = page.waitForRequest(nudgeRoute(id));
    await card(page).getByRole("button", { name: "Send" }).click();
    const body = (await posted).postDataJSON();
    expect(body.ask).toBe("context");
    expect(body).not.toHaveProperty("note");
    await expect.poll(async () => (await held(hub, id)).waiting_on).toBe("agent");
    await settle(hub, id);
  });

  test("a refusal keeps the words and says why", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge refusal probe");
    await page.goto(item(hub, id));
    await more(page).click();
    await field(page).fill("keep these words");
    // Another device nudged first: the hub refuses a second open nudge.
    await nudge(hub, id, "relevance");
    await page.keyboard.press("Control+Enter");
    await expect(card(page).getByRole("alert")).toContainText("Nothing was sent:");
    await expect(field(page)).toHaveValue("keep these words");
    await settle(hub, id);
  });
});

test.describe("Esc on the composer", () => {
  test("keeps a draft whichever control has focus, and an answer draft keeps an empty card open", async ({ hub, page }, testInfo) => {
    test.skip(!desktop(testInfo), "Esc is a keyboard's");
    const { id } = await post(hub, "nudge esc probe");
    await page.goto(item(hub, id));
    await more(page).click();
    await field(page).fill("keep this draft");
    await card(page).getByRole("button", { name: "Send" }).focus();
    await page.keyboard.press("Escape");
    await expect(card(page)).toBeVisible();
    await expect(field(page)).toHaveValue("keep this draft");

    await field(page).fill("");
    await page.getByRole("textbox", { name: "Your answer" }).fill("half an answer");
    await card(page).getByRole("button", { name: "Cancel" }).focus();
    await page.keyboard.press("Escape");
    await expect(card(page)).toBeVisible();
    await settle(hub, id);
  });

  test("a note over the limit is refused before it is sent", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge limit probe");
    await page.goto(item(hub, id));
    await more(page).click();
    await field(page).fill("x".repeat(2001));
    await page.keyboard.press("Control+Enter");
    await expect(card(page).getByRole("alert")).toContainText("over the 2000 character limit");
    expect((await held(hub, id)).waiting_on).toBe("human");
    await settle(hub, id);
  });
});

test.describe("an ask that waits on its agent", () => {
  test("offers no second nudge and says when it was asked", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge single probe");
    await nudge(hub, id, "context", "why?");
    await page.goto(item(hub, id));
    await expect(title(page, "nudge single probe")).toBeVisible();
    await expect(relevant(page)).toHaveCount(0);
    await expect(more(page)).toHaveCount(0);
    await expect(page.getByText(/^Asked for more \d\d:\d\d, no reply yet\./)).toBeVisible();
    await expect(page.getByRole("button", { name: "Snooze 1h" })).toBeVisible();
    await settle(hub, id);
  });

  test("sits under Can wait on Now in a neutral pill and returns to Needs you in copper", async ({ hub, page }) => {
    const { id, connection } = await post(hub, "nudge now probe");
    await page.goto(`${hub.baseUrl}/#/home`);
    const row = asks(page).filter({ hasText: "nudge now probe" });
    await expect(row).toBeVisible();
    await expect(row).not.toHaveClass(/is-later/);
    const before = await count(needs(page));

    const nudgeId = await nudge(hub, id, "context", "What does 95% mean?");
    await page.reload();
    await expect(row).toHaveClass(/is-later/);
    const state = row.locator(".now-state");
    await expect(state).toContainText(`Waiting on ${AGENT}`);
    await expect(state).toContainText(/asked for more \d\d:\d\d/);
    await expect(state.locator(".is-agent")).toBeVisible();
    expect(await count(needs(page))).toBe(before - 1);
    // Nothing for the nudge on the row, selected or not.
    await row.click({ position: { x: 4, y: 4 } });
    await expect(row).toHaveAttribute("tabindex", "0");
    await expect(more(page)).toHaveCount(0);
    await expect(relevant(page)).toHaveCount(0);

    await respond(hub, connection, id, "context", "95% is the share of calls the bench finished.", nudgeId);
    await page.reload();
    await expect(row).not.toHaveClass(/is-later/);
    await expect(row.locator(".now-state")).toContainText(/Updated \d\d:\d\d/);
    await expect(row.locator(".now-state")).toContainText(`${AGENT} added context`);
    await expect(row.locator(".now-state .is-updated")).toBeVisible();
    expect(await count(needs(page))).toBe(before);
    await settle(hub, id);
  });

  test("a confirmation reads Still relevant", async ({ hub, page }) => {
    const { id, connection } = await post(hub, "nudge confirm probe");
    const nudgeId = await nudge(hub, id, "relevance");
    await respond(hub, connection, id, "relevant", "", nudgeId);
    await page.goto(`${hub.baseUrl}/#/home`);
    const row = asks(page).filter({ hasText: "nudge confirm probe" });
    await expect(row.locator(".now-state")).toContainText(/Still relevant \d\d:\d\d/);
    await expect(row.locator(".now-state")).toContainText(`${AGENT} says it still matters`);
    await settle(hub, id);
  });
});

test.describe("context the agent added", () => {
  test("shows under a 2px rule and a label, with the thread reading each step", async ({ hub, page }) => {
    const { id, connection } = await post(hub, "nudge added probe");
    const nudgeId = await nudge(hub, id, "context", "What does 95% mean here?");
    await respond(hub, connection, id, "context", "95% is the share of calls the bench finished.", nudgeId);
    await page.goto(item(hub, id));
    await expect(title(page, "nudge added probe")).toBeVisible();

    await expect(page.getByText(/^Updated \d\d:\d\d$/)).toBeVisible();
    const added = page.getByRole("region", { name: "Added context" });
    await expect(added.getByRole("heading", { level: 3 })).toHaveText(new RegExp(`^Added by ${AGENT} · \\d\\d:\\d\\d$`));
    await expect(added).toContainText("95% is the share of calls the bench finished.");
    await expect(added).toHaveCSS("border-left-width", "2px");

    const said = (await thread(page).allInnerTexts()).map((text) => text.replace(/\s+/g, " ").trim());
    expect(said[1]).toMatch(/^you asked for more: What does 95% mean here\? The agent replied \d\d:\d\d/);
    expect(said[2]).toMatch(new RegExp(`^${AGENT} added context: 95% is the share of calls the bench finished\\. \\d\\d:\\d\\d`));
    // The reply put the ask back with the reader: the nudge controls return.
    await expect(relevant(page)).toBeVisible();
    await expect(more(page)).toBeVisible();
    await settle(hub, id);
  });
});

test.describe("the project feed", () => {
  test("reads a nudge under its ask and never as a row of its own", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge feed probe");
    await nudge(hub, id, "context", "feed nested note");
    await page.goto(`${hub.baseUrl}/#/projects/${encodeURIComponent(hub.projectId)}/feed`);
    const row = page.locator(".feed-row").filter({ has: page.getByRole("link", { name: /nudge feed probe/ }) });
    await expect(row).toBeVisible();
    await expect(row.locator(".feed-thread-reply")).toContainText("you asked for more: feed nested note");
    await expect(page.locator(".feed-row .feed-s").filter({ hasText: /more context wanted/ })).toHaveCount(0);
    await settle(hub, id);
  });
});

test.describe("an ask the agent withdrew", () => {
  // No route writes a withdraw, so the hub's own answer is rewritten to the
  // shape it sends once an agent has taken an ask back.
  test("reads as Withdrawn by the agent with its reason, in ink", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge withdrawn probe");
    const real = await held(hub, id);
    const family = (await api(hub, "GET", `/api/v1/inbox/${id}/thread`)).json();
    const author = { kind: "participant", member: AGENT, agent: AGENT };
    const answer = { actor: AGENT, event_id: "zzzz-withdrawn", answered_at: new Date().toISOString(), withdrawn: true, reason: "done in #212", author, origin: null };
    const resolved = { ...real, status: "resolved", answer, waiting_on: undefined };
    delete resolved.waiting_on;
    const entries = [
      ...family.entries,
      {
        event_id: "zzzz-withdrawn",
        kind: "answer",
        role: "answer",
        ask_id: id,
        summary: `re: ${real.summary}`,
        payload: { withdrawn: true, reason: "done in #212" },
        actor: AGENT,
        author,
        origin: null,
        created_at: new Date().toISOString(),
      },
    ];
    await page.route(/\/api\/v1\/inbox\?/, (route) => {
      const resolvedList = new URL(route.request().url()).searchParams.get("status") === "resolved";
      return route.fulfill({ contentType: "application/json", body: JSON.stringify({ items: resolvedList ? [resolved] : [] }) });
    });
    await page.route(new RegExp(`/api/v1/inbox/${id}/thread$`), (route) =>
      route.fulfill({ contentType: "application/json", body: JSON.stringify({ ...family, entries }) }),
    );
    await page.goto(item(hub, id));
    await expect(title(page, "nudge withdrawn probe")).toBeVisible();
    await expect(page.getByRole("heading", { level: 1, name: "Withdrawn", exact: true })).toBeVisible();
    const state = page.locator(".item-kindline .item-state");
    await expect(state).toHaveText(`Withdrawn by ${AGENT}`);
    await expect(page.locator(".inbox-detail-resolved-note")).toHaveText("Reason: done in #212");
    await expect(thread(page).filter({ hasText: `Withdrawn by ${AGENT}: done in #212` })).toBeVisible();

    // Ink, never the deletion tone.
    const danger = await page.evaluate(() => {
      const probe = document.createElement("span");
      probe.style.color = "var(--danger)";
      document.body.appendChild(probe);
      const colour = getComputedStyle(probe).color;
      probe.remove();
      return colour;
    });
    for (const where of [state, page.locator(".inbox-detail-resolved-note"), thread(page).last()]) {
      expect(await where.evaluate((el) => getComputedStyle(el).color)).not.toBe(danger);
    }
    await settle(hub, id);
  });
});

test.describe("the keys", () => {
  test.beforeEach(async ({ page: _ }, testInfo) => {
    test.skip(!desktop(testInfo), "the keys and their hints are a desktop's");
  });

  test("m opens the composer, Esc closes it and v asks if it is still relevant", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge keys probe");
    await post(hub, "nudge keys next");
    await page.goto(item(hub, id));
    await expect(title(page, "nudge keys probe")).toBeVisible();
    await expect(relevant(page).locator("kbd")).toHaveText("v");
    await expect(more(page).locator("kbd")).toHaveText("m");

    await page.keyboard.press("m");
    await expect(field(page)).toBeFocused();
    await page.keyboard.press("Escape");
    await expect(card(page)).toBeHidden();
    await expect(title(page, "nudge keys probe")).toBeVisible();

    const posted = page.waitForRequest(nudgeRoute(id));
    await page.keyboard.press("v");
    expect((await posted).postDataJSON()).toMatchObject({ ask: "relevance" });
    await settle(hub, id);
  });

  test("the shortcut list names both keys", async ({ hub, page }) => {
    await page.goto(`${hub.baseUrl}/#/home`);
    await page.keyboard.press("?");
    const keys = page.getByRole("dialog").locator("dl");
    await expect(keys).toContainText("Ask the agent on an opened ask whether it is still relevant");
    await expect(keys).toContainText("Ask the agent on an opened ask for more");
  });
});

test.describe("under a coarse pointer", () => {
  test.beforeEach(async ({ page: _ }, testInfo) => {
    test.skip(desktop(testInfo), "a coarse pointer is the phone project's");
  });

  test("the two ways to say not yet are 44px rows under their label", async ({ hub, page }) => {
    const { id } = await post(hub, "nudge coarse probe");
    await page.goto(item(hub, id));
    await expect(title(page, "nudge coarse probe")).toBeVisible();
    const group = page.getByRole("group", { name: "Not ready to answer" });
    await expect(group).toBeVisible();
    await expect(group.getByText("Not ready to answer", { exact: true })).toBeVisible();
    for (const button of [relevant(page), more(page)]) {
      const box = await button.boundingBox();
      expect(box.height).toBeGreaterThanOrEqual(44);
      expect(box.width).toBeGreaterThan(300);
    }
    await expect(relevant(page).locator("kbd")).toBeHidden();
    await settle(hub, id);
  });
});

test.describe("the accessibility audit", () => {
  for (const scheme of SCHEMES) {
    test(`has no WCAG A or AA violation in the ${scheme} theme`, async ({ hub, page }) => {
      await page.emulateMedia({ colorScheme: scheme });
      const { id, connection } = await post(hub, `nudge audit ${scheme}`);
      const waiting = await post(hub, `nudge audit waiting ${scheme}`);
      const nudgeId = await nudge(hub, id, "context", "audit note");
      await respond(hub, connection, id, "context", "audit context body", nudgeId);
      await nudge(hub, waiting.id, "relevance");
      const audit = async (what) => {
        const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa", "wcag22aa"]).analyze();
        expect(
          results.violations.map((violation) => `${violation.id}: ${violation.help}`),
          `${what} has accessibility violations`,
        ).toEqual([]);
      };
      await page.goto(`${hub.baseUrl}/#/home`);
      await expect(asks(page).filter({ hasText: `nudge audit waiting ${scheme}` }).locator(".now-state")).toBeVisible();
      await audit("Now with nudged asks");
      await page.goto(item(hub, id));
      await expect(page.getByRole("region", { name: "Added context" })).toBeVisible();
      await audit("an opened ask with added context");
      await more(page).click();
      await expect(card(page)).toBeVisible();
      await audit("an opened ask with the composer open");
      await settle(hub, id, waiting.id);
    });
  }
});

test.describe("looks", () => {
  test.use(pinnedFontOptions);

  test("the opened ask and Now match their baselines @visual", async ({ hub, page }) => {
    await pinFont(page);
    const { id, connection } = await post(hub, "Provider profiles 015: model Go's Use balance fallback?");
    const waiting = await post(hub, "Bump the Turso engine pin?");
    const nudgeId = await nudge(hub, id, "context", "What does 95% mean here?");
    await respond(hub, connection, id, "context", "95% is the share of calls the bench finished under the plan quota.", nudgeId);
    await nudge(hub, waiting.id, "relevance");
    for (const scheme of SCHEMES) {
      await page.emulateMedia({ colorScheme: scheme });
      await page.goto(item(hub, id));
      await fontsSettled(page);
      await expect(page.getByRole("region", { name: "Added context" })).toBeVisible();
      await more(page).click();
      await expect(card(page)).toBeVisible();
      await page.mouse.move(0, 0);
      await expect(page.locator(".item-answer")).toHaveScreenshot(`nudge-answer-${scheme}.png`, {
        ...SCREENSHOT,
        mask: [page.locator("time")],
      });
      await page.goto(`${hub.baseUrl}/#/home`);
      await fontsSettled(page);
      const row = asks(page).filter({ hasText: "Bump the Turso engine pin?" });
      await expect(row.locator(".now-state")).toBeVisible();
      await expect(row.locator(".now-state")).toHaveScreenshot(`nudge-now-state-${scheme}.png`, {
        ...SCREENSHOT,
        mask: [row.locator(".now-state-words")],
      });
    }
    await settle(hub, id, waiting.id);
  });
});
