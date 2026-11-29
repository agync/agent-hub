// Following up on an answered ask, and reading its thread. The reader follows
// up from the answered item and from the toast after answering; the follow-up
// shows as sent and then as delivered once the asking agent is handed it; the
// thread reads the ask's family in time order with a linked ask set in under
// it; a linked ask says what it follows from on Now; and an ask too old for the
// lists still opens by its id. Each check posts its own asks, so the seeded
// ones the other checks count stay where they are.

import { expect } from "@playwright/test";
import { test } from "./app.mjs";
import { api, mcp, structured, toolCall } from "./invariants.mjs";

const item = (hub, id) => `${hub.baseUrl}/#/inbox?open=${encodeURIComponent(id)}`;
const title = (page, name) => page.getByRole("heading", { level: 2, name, exact: true });
const thread = (page) => page.getByRole("region", { name: "Thread" }).getByRole("listitem");
const followUp = (page) => page.getByRole("button", { name: "Follow up", exact: true });

// An MCP connection on a member's token, as an agent holds one. A follow-up is
// handed to the agent that asked, through that agent's own attention cursor,
// so the asks here are posted by a member's agent rather than by the admin.
const AGENT = "follow-probe";
const tokens = new Map();

async function newSession(hub) {
  if (!tokens.has(hub.baseUrl)) {
    await api(hub, "POST", "/api/v1/members", { id: AGENT, display_name: "Follow probe" });
    tokens.set(hub.baseUrl, (await api(hub, "POST", `/api/v1/members/${AGENT}/token`)).json().token);
  }
  const session = { id: "" };
  const agent = { ...hub, token: tokens.get(hub.baseUrl) };
  await mcp(agent, session, {
    jsonrpc: "2.0",
    id: 1,
    method: "initialize",
    params: { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "release-bot", version: "0.0.0" } },
  });
  await mcp(agent, session, { jsonrpc: "2.0", method: "notifications/initialized" });
  return { session, agent };
}

const ask = (connection, name, args) => toolCall(connection.agent, connection.session, name, args);

// An answered question and the connection that asked it, so a check can have
// the asking agent read, reply and link a new ask on the same connection.
async function answered(hub, subject, answer = "Cut it") {
  const session = await newSession(hub);
  const posted = structured(
    await ask(session, "question_post", { project_id: hub.projectId, subject, options: [answer, "Wait a day"] }),
  );
  expect(posted.event_id, `the question "${subject}" was not posted`).toBeTruthy();
  const sent = await api(hub, "POST", `/api/v1/questions/${posted.event_id}/answer`, { body: answer });
  expect(sent.status, sent.text).toBe(200);
  return { id: posted.event_id, session };
}

// Answer an ask on Now by one of its choices. On a desktop a row shows its
// verbs once it is selected, which a press on its own ground does.
async function choose(row, answer) {
  const button = row.getByRole("button", { name: answer, exact: true });
  await expect(row).toBeVisible();
  if (!(await button.isVisible())) await row.click({ position: { x: 4, y: 4 } });
  await button.click();
}

// Write and send a follow-up in the composer the item has open.
async function send(page, words) {
  const field = page.getByRole("textbox", { name: /^Follow up on / });
  await expect(field).toBeFocused();
  await field.fill(words);
  await page.getByRole("button", { name: "Send follow-up" }).click();
}

test.describe("following up on an answered ask", () => {
  test("from the item: sent, then delivered once the agent is handed it", async ({ hub, page }) => {
    const { id, session } = await answered(hub, "follow item cut");
    await page.goto(item(hub, id));
    await expect(title(page, "follow item cut")).toBeVisible();
    await expect(page.getByRole("heading", { level: 1, name: "Answered", exact: true })).toBeVisible();

    await followUp(page).click();
    const posted = page.waitForRequest(
      (request) => request.method() === "POST" && request.url().endsWith(`/api/v1/inbox/${id}/follow-up`),
    );
    await send(page, "Wait for the review to land first.");
    expect((await posted).postDataJSON()).toMatchObject({ body: "Wait for the review to land first." });

    await expect(page.getByRole("heading", { level: 1, name: "Answered, followed up" })).toBeVisible();
    await expect(page.getByText("Answered · followed up", { exact: true })).toBeVisible();
    const row = thread(page).filter({ hasText: "you followed up: Wait for the review to land first." });
    await expect(row).toContainText("Sent, not yet given to the agent");

    // The asking agent's next hub call hands it the follow-up.
    await ask(session, "inbox_read", { project_id: hub.projectId, status: "resolved" });
    await page.reload();
    await expect(row).toContainText(/Delivered \d\d:\d\d, given to the agent/);
  });

  test("from the toast after answering on Now", async ({ hub, page }) => {
    const session = await newSession(hub);
    const posted = structured(
      await ask(session, "question_post", { project_id: hub.projectId, subject: "follow toast port", options: ["8080", "9090"] }),
    );
    await page.goto(`${hub.baseUrl}/#/home`);
    await choose(page.locator(".now-ask").filter({ hasText: "follow toast port" }), "8080");

    const toast = page.getByRole("status").filter({ hasText: "follow toast port" });
    await toast.getByRole("button", { name: "Follow up" }).click();
    await expect(page).toHaveURL(new RegExp(`open=${posted.event_id}$`));
    await expect(title(page, "follow toast port")).toBeVisible();
    await send(page, "Use 9090 instead.");
    await expect(thread(page).filter({ hasText: "you followed up: Use 9090 instead." })).toBeVisible();
  });

  test("the f key opens the composer, on the item and on the toast", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "the keys are a desktop's");
    const { id } = await answered(hub, "follow key item");
    await page.goto(item(hub, id));
    await expect(title(page, "follow key item")).toBeVisible();
    await page.keyboard.press("f");
    const field = page.getByRole("textbox", { name: /^Follow up on / });
    await expect(field).toBeFocused();
    // Esc closes an empty composer and leaves the item open.
    await page.keyboard.press("Escape");
    await expect(field).toHaveCount(0);
    await expect(title(page, "follow key item")).toBeVisible();

    const session = await newSession(hub);
    const posted = structured(
      await ask(session, "question_post", { project_id: hub.projectId, subject: "follow key toast", options: ["Keep", "Drop"] }),
    );
    await page.goto(`${hub.baseUrl}/#/home`);
    await choose(page.locator(".now-ask").filter({ hasText: "follow key toast" }), "Keep");
    await expect(page.getByRole("status").getByRole("button", { name: "Follow up" })).toBeVisible();
    await page.keyboard.press("f");
    await expect(page).toHaveURL(new RegExp(`open=${posted.event_id}$`));
    await expect(page.getByRole("textbox", { name: /^Follow up on / })).toBeFocused();
  });
});

test.describe("an ask's thread", () => {
  test("reads in time order, with a linked ask and its answer set in under it", async ({ hub, page }) => {
    // The agent marked its pick; the reader reads the answer without the mark.
    const { id, session } = await answered(hub, "thread cut today", "Cut it (recommended)");
    const follow = await api(hub, "POST", `/api/v1/inbox/${id}/follow-up`, { body: "wait for the fix" });
    expect(follow.status, follow.text).toBe(200);
    await ask(session, "signal_append", {
      project_id: hub.projectId,
      kind: "signal",
      thread_id: id,
      summary: "holding until the fix lands",
    });
    const linked = structured(
      await ask(session, "question_post", {
        project_id: hub.projectId,
        subject: "thread cut without the fix",
        options: ["yes", "no"],
        parent_id: id,
      }),
    );
    expect(linked.event_id, "the linked ask was not posted").toBeTruthy();

    // Waiting, the linked ask says on Now which ask it follows from.
    await page.goto(`${hub.baseUrl}/#/home`);
    const row = page.locator(".now-ask").filter({ hasText: "thread cut without the fix" });
    await expect(row.getByRole("link", { name: /thread cut without the fix/ })).toContainText("re: thread cut today");

    await api(hub, "POST", `/api/v1/questions/${linked.event_id}/answer`, { body: "yes" });
    await page.goto(item(hub, id));
    await expect(title(page, "thread cut today")).toBeVisible();
    await expect(page.getByText("Answered · followed up · 1 linked ask", { exact: true })).toBeVisible();
    const said = (await thread(page).allInnerTexts()).map((text) => text.replace(/\s+/g, " ").trim());
    const order = [
      /asked: thread cut today/,
      /you answered: Cut it \d\d:\d\d/,
      /you followed up: wait for the fix/,
      /replied: holding until the fix lands/,
      /asked: thread cut without the fix .*linked ask · answered/,
      /you answered: yes/,
    ];
    expect(said).toHaveLength(order.length);
    expect(said.join(" ")).not.toContain("(recommended)");
    order.forEach((pattern, at) => expect(said[at]).toMatch(pattern));

    // The linked ask opens as its own item in the same family, and names the
    // ask it follows from.
    await thread(page).getByRole("link", { name: /thread cut without the fix/ }).click();
    await expect(title(page, "thread cut without the fix")).toBeVisible();
    await expect(page.getByRole("link", { name: "re: thread cut today" })).toBeVisible();
    await expect(thread(page)).toHaveCount(order.length);
  });
});

test.describe("an old ask", () => {
  test("opens by its id when the lists no longer carry it", async ({ hub, page }) => {
    const { id } = await answered(hub, "old ask opened by id");
    // The lists hold only the latest resolved items; this one has fallen off.
    await page.route(/\/api\/v1\/inbox\?status=resolved/, (route) =>
      route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ items: [] }) }),
    );
    await page.goto(item(hub, id));
    await expect(title(page, "old ask opened by id")).toBeVisible();
    await expect(page).toHaveURL(new RegExp(`open=${id}$`));
    await expect(followUp(page)).toBeVisible();
  });
});
