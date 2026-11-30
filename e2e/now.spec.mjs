// Now: one stream of what needs the reader, what changed since they looked and
// the quiet rest. These hold what a reader reaches on it: the Inbox's address
// landing on the asks, an ask answered in place with focus moving on, a snooze
// that takes an ask out of the count, the quiet tier's fold, and Mark seen
// posting the read state the feed and the inbox already use.

import { expect } from "@playwright/test";
import { open, test } from "./app.mjs";
import { api, oneOffQuestion } from "./invariants.mjs";

const chip = (page, name) => page.locator(".shell-controls").getByRole("button", { name });
const badge = (page) => page.locator("#tab-badge");
const asks = (page) => page.locator(".now-ask");
const ask = (page, subject) => asks(page).filter({ hasText: subject });
const answers = (row) => row.getByRole("button");

// A click on the row's own ground, away from its link and its verbs. Clicking
// the selected row closes it, so a row that is already selected is left alone.
async function select(row) {
  if ((await row.getAttribute("tabindex")) !== "0") await row.click({ position: { x: 2, y: 2 } });
  await expect(row).toHaveAttribute("tabindex", "0");
}

// Two asks the stream lists one after the other, upper first.
async function adjacentPair(hub, page, subjects) {
  const ids = [];
  for (const subject of subjects) ids.push(await oneOffQuestion(hub, hub.projectId, subject, { options: ["Ship it", "Hold"] }));
  await open(page, hub, "#/inbox", "");
  const order = await asks(page).evaluateAll((rows, want) => want.map((s) => rows.findIndex((r) => r.textContent.includes(s))), subjects);
  const [upper, lower] = order[0] < order[1] ? subjects : [...subjects].reverse();
  return { ids, upper: ask(page, upper), lower: ask(page, lower) };
}

async function settle(hub, ids) {
  for (const id of ids) await api(hub, "POST", `/api/v1/questions/${id}/answer`, { body: "done" }).catch(() => {});
}

const away = (page) => page.mouse.move(4, 880);

test.describe("Now", () => {
  test("the Inbox's address opens Now showing what needs the reader", async ({ hub, page }) => {
    await open(page, hub, "#/inbox", "");
    await expect(page.getByRole("heading", { level: 1, name: "Now" })).toBeVisible();
    await expect(chip(page, /^Needs you \d+$/)).toHaveAttribute("aria-pressed", "true");
    await expect(page.getByRole("heading", { name: /^Needs you · \d+/ })).toBeVisible();
    await expect(page.getByRole("heading", { name: /^Since you looked/ })).toHaveCount(0);
    await expect(page.getByRole("heading", { name: /^Quiet/ })).toHaveCount(0);
    // Every ask is a sentence that names the agent first, with a way to open it.
    const first = page.locator(".now-ask").first();
    await expect(first.locator(".now-s b").first()).not.toBeEmpty();
    await expect(first.getByRole("link", { name: "Open", exact: true })).toHaveAttribute("href", /#\/inbox\?open=/);

    await chip(page, "All").click();
    await expect(page).toHaveURL(/#\/home$/);
    await expect(chip(page, "All")).toHaveAttribute("aria-pressed", "true");
    await expect(chip(page, "All")).toBeFocused();
  });

  test("a suggested answer sends at once and the next ask takes the focus", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "the keys are a desktop's");
    const subject = "now choice check";
    const id = await oneOffQuestion(hub, hub.projectId, subject, { options: ["Ship it", "Hold"] });
    expect(id, "the choice question was not posted").toBeTruthy();
    await open(page, hub, "#/inbox", "");
    const asks = page.locator(".now-ask");
    const row = asks.filter({ hasText: subject });
    await expect(row).toBeVisible();
    const at = await asks.evaluateAll((rows, want) => rows.findIndex((r) => r.textContent.includes(want)), subject);
    const before = await asks.count();
    await select(row);
    // Only the selected row fills its primary verb: the unselected approvals
    // and ideas draw theirs as outlines, and a question's answers are rows with
    // no fill of their own.
    const primaries = await page.locator(".now-ask button.now-pri").evaluateAll((buttons) =>
      buttons.map((b) => ({
        selected: b.closest(".now-ask")?.getAttribute("tabindex") === "0",
        filled: getComputedStyle(b).backgroundColor !== "rgba(0, 0, 0, 0)",
      })),
    );
    expect(primaries.length, "no other row's primary was there to compare").toBeGreaterThan(0);
    expect(primaries.filter((p) => p.filled && !p.selected), "a row other than the selected one fills its primary").toEqual([]);

    const sent = page.waitForRequest((request) => request.method() === "POST" && request.url().endsWith(`/api/v1/questions/${id}/answer`));
    await page.keyboard.press("1");
    expect((await sent).postDataJSON()).toEqual({ body: "Ship it" });
    await expect(asks).toHaveCount(before - 1);
    await expect(asks.filter({ hasText: subject })).toHaveCount(0);
    await expect(asks.nth(Math.min(at, before - 2))).toBeFocused();
  });

  test("on a phone the answers are one list and Open sits right-aligned on the line below", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "phone", "the lines under the sentence are a phone's");
    const subject = "now phone verbs";
    await oneOffQuestion(hub, hub.projectId, subject, { options: ["Ship it", "Hold until Monday"] });
    await open(page, hub, "#/inbox", "");
    const row = page.locator(".now-ask").filter({ hasText: subject });
    await expect(row.getByRole("link", { name: "Open", exact: true })).toBeVisible();
    await expect(row.getByRole("button", { name: "Ship it" })).toBeVisible();
    const placed = await row.evaluate((ask) => {
      const box = (el) => el.getBoundingClientRect();
      const answers = box(ask.querySelector(".now-ans"));
      const foot = [...ask.querySelectorAll(".now-foot > *")];
      return {
        right: answers.right,
        edge: box(ask).right,
        answersBottom: answers.bottom,
        footTops: foot.map((el) => box(el).top),
        footRight: Math.max(...foot.map((el) => box(el).right)),
        foot: foot.map((el) => el.firstChild.textContent.trim()).sort(),
      };
    });
    expect(placed.right, "the answers run past the row").toBeLessThanOrEqual(placed.edge + 1);
    expect(placed.foot, "Open is the bottom line").toEqual(["Open"]);
    expect(Math.min(...placed.footTops), "Open is not below the answers").toBeGreaterThanOrEqual(placed.answersBottom);
    expect(placed.edge - placed.footRight, "Open is not right-aligned").toBeLessThanOrEqual(2);
  });

  test("Open is a smaller secondary on a bottom line, right-aligned, under the answers", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "measured on the desktop's pointer");
    const subject = "now bottom line";
    await oneOffQuestion(hub, hub.projectId, subject, { options: ["Ship it", "Hold"] });
    await open(page, hub, "#/inbox", "");
    const row = page.locator(".now-ask").filter({ hasText: subject });
    await select(row);
    const placed = await row.evaluate((ask) => {
      const box = (el) => el.getBoundingClientRect();
      const answers = box(ask.querySelector(".now-ans"));
      const foot = [...ask.querySelectorAll(".now-foot > *")].map((el) => ({ label: el.firstChild.textContent.trim(), top: box(el).top, right: box(el).right, height: box(el).height }));
      const main = box(ask.querySelector(".now-body"));
      return { answers: { bottom: answers.bottom }, foot, bodyRight: main.right };
    });
    expect(placed.foot.map((f) => f.label)).toEqual(["Open"]);
    expect(placed.foot[0].top, "Open is not below the answers").toBeGreaterThanOrEqual(placed.answers.bottom);
    expect(placed.foot[0].height, "Open is not the compact size").toBe(28);
    expect(placed.bodyRight - placed.foot[0].right, "the bottom line is not right-aligned").toBeLessThanOrEqual(2);
  });

  test("under a touch pointer the lines are far enough apart that no 44px target overlaps", async ({ hub, browser }, testInfo) => {
    test.skip(testInfo.project.name !== "phone", "a touch pointer is a phone's");
    const context = await browser.newContext({ viewport: { width: 390, height: 844 }, hasTouch: true });
    await context.addInitScript((token) => window.localStorage.setItem("hub.token", token), hub.token);
    const page = await context.newPage();
    try {
      await oneOffQuestion(hub, hub.projectId, "now touch lines", { options: ["Ship it", "Hold"] });
      await open(page, hub, "#/inbox", "");
      const row = page.locator(".now-ask").filter({ hasText: "now touch lines" });
      await expect(row.getByRole("link", { name: "Open", exact: true })).toBeVisible();
      const gap = await row.evaluate((ask) => {
        const grown = (el) => {
          const b = el.getBoundingClientRect();
          const h = Math.max(b.height, 44);
          const mid = (b.top + b.bottom) / 2;
          return { top: mid - h / 2, bottom: mid + h / 2 };
        };
        const answers = [...ask.querySelectorAll(".now-ans button")].filter((b) => b.offsetParent).map(grown);
        const open = grown(ask.querySelector(".now-foot a"));
        return open.top - Math.max(...answers.map((a) => a.bottom));
      });
      expect(gap, "an answer's and Open's 44px targets overlap").toBeGreaterThanOrEqual(0);
    } finally {
      await context.close();
    }
  });

  test("an ask's sentence opens the item and an answer does not", async ({ hub, page }) => {
    const subject = "now answer stays";
    const other = "now sentence opens";
    const id = await oneOffQuestion(hub, hub.projectId, subject, { options: ["Ship it", "Hold"] });
    const second = await oneOffQuestion(hub, hub.projectId, other, { options: ["Ship it", "Hold"] });
    expect(id && second, "the questions were not posted").toBeTruthy();
    await open(page, hub, "#/inbox", "");
    const row = page.locator(".now-ask").filter({ hasText: subject });
    await expect(row).toBeVisible();
    // Choosing an answer is not opening: the address stays on Now.
    const sent = page.waitForResponse((r) => r.request().method() === "POST" && r.url().endsWith(`/api/v1/questions/${id}/answer`));
    await select(row);
    await row.getByRole("button", { name: "Ship it" }).click();
    await sent;
    await expect(page).not.toHaveURL(/open=/);
    await expect(page.getByRole("heading", { level: 1, name: "Now" })).toBeVisible();

    await page.locator(".now-ask").filter({ hasText: other }).getByRole("link", { name: other }).click();
    await expect(page).toHaveURL(new RegExp(`open=${second}`));
    await expect(page.locator("#inbox-detail-title")).toHaveText(other);
  });

  test("a snoozed ask can wait and leaves the count", async ({ hub, page }) => {
    await open(page, hub, "#/inbox", "");
    const needs = chip(page, /^Needs you \d+$/);
    const count = Number((await needs.textContent()).replace(/\D/g, ""));
    expect(count, "nothing needs the reader, so there is nothing to snooze").toBeGreaterThan(0);
    const first = page.locator(".now-ask:not(.is-later)").first();
    const summary = (await first.locator(".now-s").textContent()).trim().slice(0, 30);
    // The key is the desktop's way in; a phone snoozes from the item's card.
    if (test.info().project.name === "desktop") {
      await select(first);
      await page.keyboard.press("s");
    } else {
      // Snoozed from the item, the next ask opens; the reader closes it to
      // come back to Now.
      const read = first.getByRole("link", { name: "Open", exact: true });
      const opened = (await read.getAttribute("href")).split("open=")[1];
      await read.click();
      await page.getByRole("group", { name: "Answer", exact: true }).getByRole("button", { name: "Snooze 1h" }).click();
      await expect(page).not.toHaveURL(new RegExp(`open=${opened}$`));
      await page.getByRole("link", { name: "Close, back to Now" }).click();
      await expect(page.getByRole("heading", { level: 1, name: "Now" })).toBeVisible();
    }
    try {
      await expect(chip(page, /^Needs you \d+$/)).toHaveText(new RegExp(`^Needs you ${count - 1}$`));
      await expect(badge(page)).toHaveText(String(count - 1));
      const later = page.locator(".now-ask.is-later", { hasText: summary });
      await expect(later).toBeVisible();
      await expect(later).toContainText("Can wait.");
      // On a fine pointer a row shows its verbs once it is selected.
      await select(later);
      await expect(later.getByRole("button", { name: "Bring back" })).toBeVisible();
      await later.getByRole("button", { name: "Bring back" }).click();
      await expect(chip(page, /^Needs you \d+$/)).toHaveText(new RegExp(`^Needs you ${count}$`));
    } finally {
      await page.evaluate(() => localStorage.removeItem("hub.snooze"));
    }
  });

  test("the quiet tier folds, and Mark seen posts the read state", async ({ hub, page }) => {
    // The cursors and the unread items are left where the seed put them: the
    // posts are answered here, and what they carried is what is held.
    const posts = [];
    await page.route(/\/api\/v1\/(projects\/[^/]+\/feed\/seen|inbox\/read-all)$/, async (route) => {
      posts.push({ url: new URL(route.request().url()).pathname, body: route.request().postDataJSON() });
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ advanced: true, marked: 0 }) });
    });
    await open(page, hub, "#/home", "");
    const since = page.getByRole("heading", { name: /^Since you looked · \d+/ });
    await expect(since).toBeVisible();
    const groups = await page.locator(".now-grp-name").allTextContents();
    expect(groups.length, "the since tier names no project").toBeGreaterThan(0);
    await page.getByRole("button", { name: "Mark seen" }).click();
    await expect.poll(() => posts.length).toBeGreaterThanOrEqual(groups.length + 1);
    expect(posts.filter((post) => post.url === "/api/v1/inbox/read-all")).toHaveLength(1);
    for (const post of posts.filter((p) => p.url.endsWith("/feed/seen"))) {
      expect(post.body.event_id, `${post.url} names no event`).toBeTruthy();
    }

    // Answered with the real state again, nothing was seen, so the tier is
    // there and the rest of the stream ends in one calm line.
    await expect(page.getByText(/^That is everything/)).toBeVisible();
    const quiet = page.getByRole("button", { name: "Show" });
    if (await quiet.count()) {
      await expect(quiet).toHaveAttribute("aria-expanded", "false");
      await expect(page.locator("#now-quiet")).toBeHidden();
      await quiet.click();
      await expect(page.getByRole("button", { name: "Hide" })).toHaveAttribute("aria-expanded", "true");
      await expect(page.locator("#now-quiet")).toBeVisible();
    }
  });

  test.describe("on a fine pointer an ask is one line until it is selected", () => {
    test.beforeEach(({ page: _ }, testInfo) => {
      test.skip(testInfo.project.name !== "desktop", "the compact rows are a fine pointer's at a desktop width");
    });

    test("an unselected ask shows no answers and is shorter than the selected one", async ({ hub, page }) => {
      const { ids, upper, lower } = await adjacentPair(hub, page, ["compact shut one", "compact shut two"]);
      try {
        await select(upper);
        await away(page);
        await expect(upper.getByRole("button", { name: "Ship it" })).toBeVisible();
        await expect(upper.getByRole("link", { name: "Open", exact: true })).toBeVisible();
        await expect(answers(lower)).toHaveCount(0);
        await expect(lower.getByRole("link", { name: "Open", exact: true })).toHaveCount(0);
        const open = (await upper.boundingBox()).height;
        const shut = (await lower.boundingBox()).height;
        expect(shut, "the unselected ask holds space for its answers").toBeLessThan(open - 24);
      } finally {
        await settle(hub, ids);
      }
    });

    test("hovering an unselected ask tints it and shows no buttons", async ({ hub, page }) => {
      const { ids, upper, lower } = await adjacentPair(hub, page, ["compact hover one", "compact hover two"]);
      try {
        await select(upper);
        await away(page);
        // On a wide stage the tint is the column's, beside the receipts.
        const column = lower.locator(".now-main");
        const before = await column.evaluate((el) => getComputedStyle(el).backgroundColor);
        await lower.hover({ position: { x: 40, y: 4 } });
        await expect.poll(() => column.evaluate((el) => getComputedStyle(el).backgroundColor)).not.toBe(before);
        await expect(answers(lower)).toHaveCount(0);
        await expect(lower.getByRole("link", { name: "Open", exact: true })).toHaveCount(0);
        await expect(lower).not.toHaveAttribute("tabindex", "0");
      } finally {
        await settle(hub, ids);
      }
    });

    test("a click on an ask opens it and closes the last, and a second click closes it", async ({ hub, page }) => {
      const { ids, upper, lower } = await adjacentPair(hub, page, ["compact click one", "compact click two"]);
      try {
        await select(upper);
        await lower.locator(".now-when").click();
        await expect(lower).toHaveAttribute("tabindex", "0");
        await expect(lower.getByRole("button", { name: "Ship it" })).toBeVisible();
        await away(page);
        await expect(answers(upper)).toHaveCount(0);

        await lower.locator(".now-when").click();
        await away(page);
        await expect(answers(lower)).toHaveCount(0);
        await expect(page.locator('.now-row[tabindex="0"]')).toHaveCount(0);
        // With nothing selected a verb key acts on nothing, and j selects again.
        await page.keyboard.press("1");
        await expect(asks(page).filter({ hasText: "compact click" })).toHaveCount(2);
        await page.keyboard.press("j");
        await expect(page.locator('.now-row[tabindex="0"]')).toHaveCount(1);
      } finally {
        await settle(hub, ids);
      }
    });

    test("the question link still opens the item", async ({ hub, page }) => {
      const { ids, lower } = await adjacentPair(hub, page, ["compact link one", "compact link two"]);
      try {
        const subject = (await lower.textContent()).includes("compact link one") ? "compact link one" : "compact link two";
        await lower.getByRole("link", { name: subject }).click();
        await expect(page).toHaveURL(/#\/inbox\?open=/);
        await expect(page.locator("#inbox-detail-title")).toHaveText(subject);
      } finally {
        await settle(hub, ids);
      }
    });

    test("j moves the selection and opens the row it lands on", async ({ hub, page }) => {
      const { ids, upper, lower } = await adjacentPair(hub, page, ["compact j one", "compact j two"]);
      try {
        await select(upper);
        await away(page);
        await page.keyboard.press("j");
        await expect(lower).toHaveAttribute("tabindex", "0");
        await expect(lower).toBeFocused();
        await expect(lower.getByRole("button", { name: "Ship it" })).toBeVisible();
        await expect(answers(upper)).toHaveCount(0);
        expect((await upper.boundingBox()).height, "the row j left is still open").toBeLessThan((await lower.boundingBox()).height - 24);
      } finally {
        await settle(hub, ids);
      }
    });

    test("the row above keeps its place when a lower row opens", async ({ hub, page }) => {
      const { ids, upper, lower } = await adjacentPair(hub, page, ["compact still one", "compact still two"]);
      try {
        await select(upper);
        await lower.scrollIntoViewIfNeeded();
        await away(page);
        const top = (await upper.boundingBox()).y;
        await lower.locator(".now-when").click();
        await expect(lower.getByRole("button", { name: "Ship it" })).toBeVisible();
        expect((await upper.boundingBox()).y, "the row above moved").toBe(top);
      } finally {
        await settle(hub, ids);
      }
    });

    test("the open fades in, and under reduced motion it is there at once", async ({ hub, page }) => {
      const { ids, upper, lower } = await adjacentPair(hub, page, ["compact motion one", "compact motion two"]);
      const timing = (row) =>
        row.locator(".now-acts").evaluate((el) => {
          const style = getComputedStyle(el);
          return { duration: style.transitionDuration, property: style.transitionProperty };
        });
      try {
        await select(upper);
        await lower.locator(".now-when").click();
        await expect(lower.getByRole("button", { name: "Ship it" })).toBeVisible();
        const moving = await timing(lower);
        expect(moving.duration, "the open has no transition").not.toBe("0s");
        expect(moving.property).toContain("opacity");

        await page.emulateMedia({ reducedMotion: "reduce" });
        await upper.locator(".now-when").click();
        await expect(upper.getByRole("button", { name: "Ship it" })).toBeVisible();
        expect((await timing(upper)).duration).toBe("0s");
        expect(await upper.locator(".now-acts").evaluate((el) => getComputedStyle(el).opacity)).toBe("1");
      } finally {
        await settle(hub, ids);
      }
    });

    test("a double-click or a text drag on an ask does not toggle it", async ({ hub, page }) => {
      const { ids, upper, lower } = await adjacentPair(hub, page, ["compact drag one", "compact drag two"]);
      try {
        await select(upper);
        await lower.locator(".now-when").dblclick();
        await expect(lower, "a double-click closed the row it opened").toHaveAttribute("tabindex", "0");
        await expect(lower.getByRole("button", { name: "Ship it" })).toBeVisible();

        // A drag across the row's words selects them and leaves the row open.
        const box = await lower.locator(".now-rc").boundingBox();
        await page.mouse.move(box.x + box.width - 4, box.y + 20);
        await page.mouse.down();
        await page.mouse.move(box.x + 2, box.y + 20, { steps: 8 });
        await page.mouse.up();
        expect(await page.evaluate(() => String(getSelection()).length), "the drag selected nothing").toBeGreaterThan(0);
        await expect(lower, "a text drag closed the row").toHaveAttribute("tabindex", "0");
      } finally {
        await settle(hub, ids);
      }
    });

    test("j opens the next row with a fade, and at once under reduced motion", async ({ hub, page }) => {
      const { ids, upper, lower } = await adjacentPair(hub, page, ["compact fade one", "compact fade two"]);
      // The key is pressed and the opened row read two frames later, inside
      // the 120ms the fade takes.
      const pressJ = () =>
        page.evaluate(async () => {
          document.dispatchEvent(new KeyboardEvent("keydown", { key: "j", bubbles: true }));
          await new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done)));
          const row = document.querySelector('.now-row[tabindex="0"]');
          return Number(getComputedStyle(row.querySelector(".now-acts")).opacity);
        });
      try {
        await select(upper);
        await away(page);
        expect(await pressJ(), "the row j opened did not fade in").toBeLessThan(1);
        await expect(lower).toHaveAttribute("tabindex", "0");
        await page.keyboard.press("k");
        await page.emulateMedia({ reducedMotion: "reduce" });
        expect(await pressJ(), "the row faded under reduced motion").toBe(1);
      } finally {
        await settle(hub, ids);
      }
    });

    test("an answered ask's place goes to its neighbour, not to the top", async ({ hub, page }) => {
      const subjects = ["compact gone one", "compact gone two", "compact gone three"];
      const ids = [];
      for (const subject of subjects) ids.push(await oneOffQuestion(hub, hub.projectId, subject, { options: ["Ship it", "Hold"] }));
      try {
        await open(page, hub, "#/home", "");
        const rows = asks(page).filter({ hasText: "compact gone" });
        await expect(rows).toHaveCount(3);
        const middle = rows.nth(1);
        const id = await middle.getAttribute("data-item");
        const below = await rows.nth(2).getAttribute("data-item");
        await select(middle);
        await away(page);
        const first = asks(page).first();
        const firstId = await first.getAttribute("data-item");
        // The ask is answered somewhere else, and the stream is painted again.
        await settle(hub, [id]);
        await chip(page, /^Needs you \d+$/).click();
        await expect(page.locator(`.now-ask[data-item="${id}"]`)).toHaveCount(0);
        await expect(page.locator(`.now-ask[data-item="${below}"]`)).toHaveAttribute("tabindex", "0");
        if (firstId !== below) await expect(page.locator(`.now-ask[data-item="${firstId}"]`)).not.toHaveAttribute("tabindex", "0");
      } finally {
        await settle(hub, ids);
      }
    });

    test("Working now lists three live sessions and links the rest to Sessions", async ({ hub, page }) => {
      const live = Array.from({ length: 6 }, (_, at) => ({
        id: `01LIVE${String(at).padStart(20, "0")}`,
        project_id: hub.projectId,
        session_name: `live session ${at + 1}`,
        status: "active",
        live: true,
        participants: [],
      }));
      await page.route(/\/api\/v1\/sessions\?live=1$/, (route) =>
        route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ sessions: live }) }),
      );
      await open(page, hub, "#/home", "");
      const margin = page.getByRole("list", { name: "Live sessions" });
      await expect(margin.getByRole("link", { name: /^live session \d$/ })).toHaveCount(3);
      const more = page.getByRole("link", { name: "3 more", exact: true });
      await expect(more).toHaveAttribute("href", "#/sessions");
      // The fullest the block gets, beside the seed's two-line summary, still
      // leaves the opening row the summary's own height.
      const sizes = await page.evaluate(() => {
        const main = document.querySelector(".now-intro > .now-main");
        const style = getComputedStyle(main);
        return {
          row: document.querySelector(".now-intro").getBoundingClientRect().height,
          text: document.querySelector(".now-sum").getBoundingClientRect().height + parseFloat(style.paddingTop) + parseFloat(style.paddingBottom),
        };
      });
      expect(Math.abs(sizes.row - sizes.text), "three sessions and the rest stretch the opening row").toBeLessThanOrEqual(1);
      await more.click();
      await expect(page).toHaveURL(/#\/sessions$/);
    });

    test("an unselected ask's receipt is its first line, and a deadline stays in view", async ({ hub, page }) => {
      const { ids, upper, lower } = await adjacentPair(hub, page, ["compact receipt one", "compact receipt two"]);
      try {
        await select(upper);
        await away(page);
        // The selected row carries its whole receipt, ids and all.
        await expect(upper.getByRole("link", { name: /^Event / })).toBeVisible();
        // The unselected one is one line: its kind, and no ids.
        await expect(lower.getByText(/^Question in /)).toBeVisible();
        await expect(lower.getByRole("link", { name: /^Event / })).toBeHidden();
        expect((await lower.boundingBox()).height, "an unselected one-line ask is taller than a line").toBeLessThan(56);

        const { secondApproval } = hub.fixture;
        const due = ask(page, secondApproval);
        await expect(due).not.toHaveAttribute("tabindex", "0");
        await expect(due.getByText(/^Declines itself in \d+h/)).toBeVisible();
      } finally {
        await settle(hub, ids);
      }
    });

    test("Working now names each session on one line and leaves the opening row the summary's height", async ({ hub, page }) => {
      // Two sessions as a seeded hub lists them, one with subagents and one
      // with two agents on two machines.
      const at = (n) => `01LIVE${String(n).padStart(20, "0")}`;
      const who = (agent, member) => ({ agent, member, left_at: null });
      const live = [
        { id: at(1), project_id: hub.projectId, session_name: "docs-sweep", status: "active", live: true, participants: [who("opencode", "desktop")] },
        { id: at(2), project_id: hub.projectId, session_name: "release-14", status: "active", live: true, participants: [who("opencode", "desktop"), who("claude-code", "laptop")] },
        { id: at(3), parent_id: at(1), project_id: hub.projectId, session_name: "docs-sweep/a", status: "active", live: true, participants: [] },
        { id: at(4), parent_id: at(1), project_id: hub.projectId, session_name: "docs-sweep/b", status: "active", live: true, participants: [] },
      ];
      await page.route(/\/api\/v1\/sessions\?live=1$/, (route) =>
        route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ sessions: live }) }),
      );
      await open(page, hub, "#/home", "");
      const list = page.getByRole("list", { name: "Live sessions" });
      await expect(list.getByRole("link")).toHaveCount(2);
      await expect(page.locator(".now-intro").getByText("2 live sessions, 2 subagents")).toBeVisible();
      // One line each: the name, then the project and the agents, and the
      // subagents as a count. The machines are the Sessions screen's.
      const rows = list.getByRole("listitem");
      await expect(rows.first()).toContainText(/docs-sweep\s*\S+ · opencode \+2$/);
      await expect(rows.nth(1)).toContainText(/release-14\s*\S+ · opencode, claude-code$/);
      await expect(list).not.toContainText("desktop");
      for (const row of await rows.all()) {
        expect((await row.boundingBox()).height, "a live session takes more than one line").toBeLessThanOrEqual(24);
      }
      const sizes = await page.evaluate(() => {
        const box = (selector) => document.querySelector(selector).getBoundingClientRect();
        const main = document.querySelector(".now-intro > .now-main");
        const style = getComputedStyle(main);
        const rc = document.querySelector(".now-ask .now-rc");
        return {
          row: box(".now-intro").height,
          text: box(".now-sum").height + parseFloat(style.paddingTop) + parseFloat(style.paddingBottom),
          end: box(".now-intro > .now-mar > :last-child").bottom,
          receipt: rc.getBoundingClientRect().top + parseFloat(getComputedStyle(rc).paddingTop),
          gap: parseFloat(getComputedStyle(document.documentElement).getPropertyValue("--s-6")),
        };
      });
      expect(Math.abs(sizes.row - sizes.text), "the margin leaves a blank band under the summary").toBeLessThanOrEqual(1);
      expect(sizes.receipt - sizes.end, "Working now and the first receipt read as one list").toBeGreaterThanOrEqual(sizes.gap);
    });

    test("a long live session line ends in an ellipsis and keeps its full text", async ({ hub, page }) => {
      const long = "a-session-name-long-enough-to-run-past-the-margin-of-any-desktop";
      const live = [{ id: "01LIVE00000000000000000009", project_id: hub.projectId, session_name: long, status: "active", live: true, participants: [{ agent: "opencode", member: "desktop", left_at: null }] }];
      await page.route(/\/api\/v1\/sessions\?live=1$/, (route) =>
        route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ sessions: live }) }),
      );
      await open(page, hub, "#/home", "");
      const row = page.getByRole("list", { name: "Live sessions" }).getByRole("listitem");
      await expect(row.getByRole("link", { name: long })).toBeVisible();
      expect((await row.boundingBox()).height).toBeLessThanOrEqual(24);
      const title = await row.getAttribute("title");
      expect(title).toContain(long);
      expect(title).toContain("opencode");
    });

    test("three live sessions or fewer draw no link", async ({ hub, page }) => {
      const live = Array.from({ length: 3 }, (_, at) => ({
        id: `01LIVE${String(at).padStart(20, "0")}`,
        project_id: hub.projectId,
        session_name: `live session ${at + 1}`,
        status: "active",
        live: true,
        participants: [],
      }));
      await page.route(/\/api\/v1\/sessions\?live=1$/, (route) =>
        route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ sessions: live }) }),
      );
      await open(page, hub, "#/home", "");
      await expect(page.getByRole("list", { name: "Live sessions" }).getByRole("link")).toHaveCount(3);
      await expect(page.locator(".now-intro").getByRole("link", { name: /more$/ })).toHaveCount(0);
    });
  });

  test("on a phone every ask keeps its answers in view", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "phone", "a phone's rows");
    const ids = [];
    for (const subject of ["compact phone one", "compact phone two"]) {
      ids.push(await oneOffQuestion(hub, hub.projectId, subject, { options: ["Ship it", "Hold"] }));
    }
    try {
      await open(page, hub, "#/inbox", "");
      for (const subject of ["compact phone one", "compact phone two"]) {
        await expect(ask(page, subject).getByRole("button", { name: "Ship it" })).toBeVisible();
        await expect(ask(page, subject).getByRole("link", { name: "Open", exact: true })).toBeVisible();
      }
    } finally {
      await settle(hub, ids);
    }
  });

  test("on a narrower desktop stage an unselected ask's receipt is folded too", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "a fine pointer's stage");
    await page.setViewportSize({ width: 1000, height: 900 });
    const { ids, upper, lower } = await adjacentPair(hub, page, ["compact narrow one", "compact narrow two"]);
    try {
      const stage = await page.locator(".now").evaluate((el) => el.getBoundingClientRect().width);
      expect(stage, "the stage is not the narrow one").toBeLessThan(940);
      await select(upper);
      await away(page);
      await expect(upper.getByRole("link", { name: /^Event / })).toBeVisible();
      await expect(lower.getByRole("link", { name: /^Event / })).toBeHidden();
      expect((await lower.boundingBox()).height, "an unselected ask carries its receipt line").toBeLessThan(56);
      const due = ask(page, hub.fixture.secondApproval);
      await expect(due).not.toHaveAttribute("tabindex", "0");
      await expect(due.getByText(/Declines itself in \d+h/)).toBeVisible();
    } finally {
      await settle(hub, ids);
    }
  });

  test("on a phone a tap on an ask does not scroll the stream", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "phone", "a phone's stream");
    await open(page, hub, "#/inbox", "");
    // An ask whose top is in view and whose foot is past the bottom edge is
    // the one a scroll into view would move.
    const placed = await page.evaluate(() => {
      const scroller = (el) => {
        for (let at = el.parentElement; at; at = at.parentElement) {
          if (at.scrollHeight > at.clientHeight + 1 && /auto|scroll/.test(getComputedStyle(at).overflowY)) return at;
        }
        return document.scrollingElement;
      };
      const rows = [...document.querySelectorAll(".now-ask")];
      const row = rows[rows.length - 1];
      const box = scroller(row);
      const bottom = box === document.scrollingElement ? innerHeight : box.getBoundingClientRect().bottom;
      box.scrollTop += row.getBoundingClientRect().top - (bottom - 140);
      row.dataset.probe = "1";
      window.__scroller = box;
      return row.getBoundingClientRect().bottom > bottom;
    });
    expect(placed, "no ask runs past the bottom edge").toBe(true);
    const row = page.locator('.now-ask[data-probe="1"]');
    // The stream's own scroll is what a tap must leave alone; the header
    // settling after the scroll above moves the rows without scrolling.
    const scrolled = () => page.evaluate(() => window.__scroller.scrollTop);
    const before = await scrolled();
    const box = await row.boundingBox();
    // Pressed on its glyph where it is drawn, clear of the tab bar, so the
    // runner does not scroll it first.
    await page.mouse.click(box.x + 4, box.y + 12);
    await expect(row).toHaveAttribute("tabindex", "0");
    expect(await scrolled(), "the tap scrolled the stream").toBe(before);
  });
});

// A question's answers: the pick the agent marked "(recommended)" is one
// button with the rest folded under it, and a question with no pick lists every
// answer. The label drops the suffix and the mark says it in words, and the
// text sent is still the option as the agent wrote it.
test.describe("Now answers", () => {
  const PICK = "Ship it (recommended)";
  const POST = (id) => (request) => request.method() === "POST" && request.url().endsWith(`/api/v1/questions/${id}/answer`);
  const more = (row) => row.getByRole("button", { name: /other answers?, or reply$/ });

  async function asked(hub, subject, options) {
    const id = await oneOffQuestion(hub, hub.projectId, subject, { options });
    expect(id, "the question was not posted").toBeTruthy();
    return id;
  }

  // A coarse pointer on a phone's width, on its own context.
  async function touch(browser, hub) {
    const context = await browser.newContext({ viewport: { width: 390, height: 844 }, hasTouch: true });
    await context.addInitScript((token) => window.localStorage.setItem("hub.token", token), hub.token);
    return { context, page: await context.newPage() };
  }

  test("the pick is one button named Recommended, with no suffix and the rest folded", async ({ hub, page }, testInfo) => {
    const subject = "answers pick fold";
    const id = await asked(hub, subject, [PICK, "Hold", "Wait for Monday"]);
    try {
      await open(page, hub, "#/inbox", "");
      const row = ask(page, subject);
      await select(row);
      const pick = row.getByRole("button", { name: "Ship it Recommended", exact: true });
      await expect(pick).toBeVisible();
      await expect(row.locator(".now-acts")).not.toContainText("(recommended)");
      const toggle = more(row);
      await expect(toggle).toHaveText("2 other answers, or reply");
      await expect(toggle).toHaveAttribute("aria-expanded", "false");
      await expect(row.getByRole("button", { name: "Hold", exact: true })).toBeHidden();
      await expect(row.getByRole("button", { name: "Reply in my own words" })).toBeHidden();

      await toggle.click();
      await expect(toggle).toHaveAttribute("aria-expanded", "true");
      await expect(row.getByRole("button", { name: "Hold", exact: true })).toBeVisible();
      await expect(row.getByRole("button", { name: "Wait for Monday", exact: true })).toBeVisible();
      await expect(row.getByRole("button", { name: "Reply in my own words" })).toBeVisible();

      const sent = page.waitForRequest(POST(id));
      await row.getByRole("button", { name: "Wait for Monday", exact: true }).click();
      expect((await sent).postDataJSON()).toEqual({ body: "Wait for Monday" });
    } finally {
      await settle(hub, [id]);
    }
  });

  test("tapping the pick answers with the option as written", async ({ hub, page }) => {
    const subject = "answers pick sends original";
    const id = await asked(hub, subject, ["Hold", PICK]);
    try {
      await open(page, hub, "#/inbox", "");
      const row = ask(page, subject);
      await select(row);
      const sent = page.waitForRequest(POST(id));
      await row.getByRole("button", { name: "Ship it Recommended", exact: true }).click();
      expect((await sent).postDataJSON()).toEqual({ body: PICK });
      await expect(page.locator(".toast-text")).toContainText("Ship it");
      await expect(page.locator(".toast-text")).not.toContainText("(recommended)");
    } finally {
      await settle(hub, [id]);
    }
  });

  test("a single other answer is said in the singular", async ({ hub, page }) => {
    const subject = "answers singular";
    const id = await asked(hub, subject, ["Hold", "Go (Recommended)"]);
    try {
      await open(page, hub, "#/inbox", "");
      const row = ask(page, subject);
      await select(row);
      await expect(more(row)).toHaveText("1 other answer, or reply");
    } finally {
      await settle(hub, [id]);
    }
  });

  test("with no pick every answer is a row and nothing folds", async ({ hub, page }) => {
    const subject = "answers no pick";
    const id = await asked(hub, subject, ["Ship it", "Hold", "Wait"]);
    try {
      await open(page, hub, "#/inbox", "");
      const row = ask(page, subject);
      await select(row);
      await expect(more(row)).toHaveCount(0);
      for (const name of ["Ship it", "Hold", "Wait", "Reply in my own words"]) {
        await expect(row.getByRole("button", { name, exact: true })).toBeVisible();
      }
      const sent = page.waitForRequest(POST(id));
      await row.getByRole("button", { name: "Hold", exact: true }).click();
      expect((await sent).postDataJSON()).toEqual({ body: "Hold" });
    } finally {
      await settle(hub, [id]);
    }
  });

  test("on a desktop 1 answers the pick and 2 to 9 the others in the agent's order, folded or not", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "the keys are a desktop's");
    const first = "answers keys one";
    const second = "answers keys two";
    const third = "answers keys three";
    const a = await asked(hub, first, ["Hold", PICK, "Wait"]);
    const b = await asked(hub, second, ["Hold", PICK, "Wait"]);
    const c = await asked(hub, third, ["Hold", PICK, "Wait"]);
    try {
      await open(page, hub, "#/inbox", "");
      await select(ask(page, first));
      const folded = page.waitForRequest(POST(a));
      await page.keyboard.press("3");
      expect((await folded).postDataJSON(), "3 did not answer the last folded option").toEqual({ body: "Wait" });

      await select(ask(page, second));
      await expect(ask(page, second).getByRole("button", { name: "Hold", exact: true })).toBeHidden();
      const pick = page.waitForRequest(POST(b));
      await page.keyboard.press("1");
      expect((await pick).postDataJSON(), "1 did not answer the pick").toEqual({ body: PICK });

      await select(ask(page, third));
      const second2 = page.waitForRequest(POST(c));
      await page.keyboard.press("2");
      expect((await second2).postDataJSON(), "2 did not answer the first other option").toEqual({ body: "Hold" });
    } finally {
      await settle(hub, [a, b, c]);
    }
  });

  test("the fold numbers the other answers from 2 after the pick", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "the key chips are a desktop's");
    const subject = "answers fold numbers";
    const id = await asked(hub, subject, ["Hold", PICK, "Wait"]);
    try {
      await open(page, hub, "#/inbox", "");
      const row = ask(page, subject);
      await select(row);
      await more(row).click();
      const numbers = await row.locator(".now-ans button[data-choice] kbd").evaluateAll((keys) => keys.map((k) => k.textContent));
      expect(numbers).toEqual(["1", "2", "3"]);
      const labels = await row.locator(".now-ans button[data-choice]").evaluateAll((buttons) => buttons.map((b) => b.dataset.label));
      expect(labels).toEqual(["Ship it", "Hold", "Wait"]);
    } finally {
      await settle(hub, [id]);
    }
  });

  test("r opens the reply field", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "the keys are a desktop's");
    const subject = "answers key r";
    const id = await asked(hub, subject, [PICK, "Hold"]);
    try {
      await open(page, hub, "#/inbox", "");
      await select(ask(page, subject));
      await page.keyboard.press("r");
      await expect(page.getByRole("textbox", { name: "Your answer" })).toBeFocused();
    } finally {
      await settle(hub, [id]);
    }
  });

  test("the folded rows and the pick keep the fine pointer's sizes", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "measured on the desktop's pointer");
    const subject = "answers fine sizes";
    const id = await asked(hub, subject, [PICK, "Hold"]);
    try {
      await open(page, hub, "#/inbox", "");
      const row = ask(page, subject);
      await select(row);
      await more(row).click();
      const heights = await row.locator(".now-acts button:visible").evaluateAll((buttons) => buttons.map((b) => Math.round(b.getBoundingClientRect().height)));
      expect(heights.length).toBeGreaterThanOrEqual(4);
      for (const height of heights) expect(height, "a control is under the 24px minimum").toBeGreaterThanOrEqual(24);
    } finally {
      await settle(hub, [id]);
    }
  });

  test("on a phone the pick is one full-width button and the fold opens in place", async ({ hub, browser }, testInfo) => {
    test.skip(testInfo.project.name !== "phone", "a touch pointer is a phone's");
    const subject = "answers touch fold";
    const id = await asked(hub, subject, [PICK, "Hold", "Wait"]);
    const { context, page } = await touch(browser, hub);
    try {
      await open(page, hub, "#/inbox", "");
      const row = ask(page, subject);
      const pick = row.getByRole("button", { name: "Ship it Recommended", exact: true });
      await expect(pick).toBeVisible();
      const toggle = more(row);
      await expect(toggle).toHaveAttribute("aria-expanded", "false");
      const size = async (el) => (await el.boundingBox());
      const body = await size(row.locator(".now-acts"));
      const box = await size(pick);
      expect(box.height, "the pick is under the 44px target").toBeGreaterThanOrEqual(44);
      expect(box.width, "the pick is not the width of the answers").toBeGreaterThanOrEqual(body.width - 1);
      expect((await size(toggle)).height).toBeGreaterThanOrEqual(44);
      const before = (await row.boundingBox()).height;
      await expect(row.getByRole("button", { name: "Hold", exact: true })).toBeHidden();

      await toggle.click();
      await expect(toggle).toHaveAttribute("aria-expanded", "true");
      for (const name of ["Hold", "Wait", "Reply in my own words"]) {
        const target = row.getByRole("button", { name, exact: true });
        await expect(target).toBeVisible();
        const rect = await size(target);
        expect(rect.height, `${name} is under the 44px target`).toBeGreaterThanOrEqual(44);
        expect(rect.width, `${name} is not full width`).toBeGreaterThanOrEqual(body.width - 4);
      }
      expect((await row.boundingBox()).height, "the fold did not open in place").toBeGreaterThan(before + 100);

      const sent = page.waitForRequest(POST(id));
      await row.getByRole("button", { name: "Hold", exact: true }).tap();
      expect((await sent).postDataJSON()).toEqual({ body: "Hold" });
    } finally {
      await context.close();
      await settle(hub, [id]);
    }
  });

  test("on a phone an ask with no pick lists every answer at the touch size", async ({ hub, browser }, testInfo) => {
    test.skip(testInfo.project.name !== "phone", "a touch pointer is a phone's");
    const subject = "answers touch list";
    const id = await asked(hub, subject, ["Ship it", "Hold"]);
    const { context, page } = await touch(browser, hub);
    try {
      await open(page, hub, "#/inbox", "");
      const row = ask(page, subject);
      await expect(more(row)).toHaveCount(0);
      for (const name of ["Ship it", "Hold", "Reply in my own words"]) {
        const rect = await row.getByRole("button", { name, exact: true }).boundingBox();
        expect(rect.height, `${name} is under the 44px target`).toBeGreaterThanOrEqual(44);
      }
    } finally {
      await context.close();
      await settle(hub, [id]);
    }
  });

  test("an opened ask lists every answer, the pick marked, and sends the option as written", async ({ hub, browser }, testInfo) => {
    test.skip(testInfo.project.name !== "phone", "a touch pointer is a phone's");
    const subject = "answers opened list";
    const id = await asked(hub, subject, ["Hold", PICK, "Wait"]);
    const { context, page } = await touch(browser, hub);
    try {
      await page.goto(`${hub.baseUrl}/#/inbox?open=${encodeURIComponent(id)}`);
      const group = page.getByRole("group", { name: "Quick answers" });
      await expect(group).toBeVisible();
      const pick = group.getByRole("button", { name: "Ship it Recommended", exact: true });
      await expect(pick).toBeVisible();
      await expect(group).not.toContainText("(recommended)");
      const boxes = [];
      for (const name of ["Ship it Recommended", "Hold", "Wait"]) boxes.push(await group.getByRole("button", { name, exact: true }).boundingBox());
      expect(boxes[0].y, "the pick is not first").toBeLessThan(boxes[1].y);
      expect(boxes[1].y).toBeLessThan(boxes[2].y);
      for (const box of boxes) {
        expect(box.height).toBeGreaterThanOrEqual(44);
        expect(box.width, "a row is not the width of the list").toBeGreaterThanOrEqual(boxes[0].width - 1);
      }
      const sent = page.waitForRequest(POST(id));
      await pick.tap();
      expect((await sent).postDataJSON()).toEqual({ body: PICK });
    } finally {
      await context.close();
      await settle(hub, [id]);
    }
  });

  test("an opened ask on a desktop strips the suffix and 1 answers the pick", async ({ hub, page }, testInfo) => {
    test.skip(testInfo.project.name !== "desktop", "the keys are a desktop's");
    const subject = "answers opened desktop";
    const id = await asked(hub, subject, ["Hold", PICK]);
    try {
      await page.goto(`${hub.baseUrl}/#/inbox?open=${encodeURIComponent(id)}`);
      const group = page.getByRole("group", { name: "Quick answers" });
      await expect(group.getByRole("button", { name: "Ship it Recommended", exact: true })).toBeVisible();
      await expect(group).not.toContainText("(recommended)");
      const sent = page.waitForRequest(POST(id));
      await page.keyboard.press("1");
      expect((await sent).postDataJSON(), "1 did not answer the pick").toEqual({ body: PICK });
    } finally {
      await settle(hub, [id]);
    }
  });
});
