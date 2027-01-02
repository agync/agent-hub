// Public artifact sharing via Tendril: the Share sheet's Public link section,
// preflight hygiene acknowledgement, Settings > Public shares, accessibility in
// light and dark themes, and the static /open + /open/frame.html sandbox.

import { existsSync, readFileSync, statSync } from "node:fs";
import http from "node:http";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { expect } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { test } from "./app.mjs";
import { newSession, structured, toolCall } from "./invariants.mjs";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const SITE_DIST = path.join(ROOT, "site", "dist");
const SITE_HEADERS = path.join(ROOT, "site", "_headers");
const OPEN_INDEX = path.join(SITE_DIST, "open", "index.html");

const MIME = {
  ".css": "text/css; charset=utf-8",
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".mjs": "text/javascript; charset=utf-8",
  ".png": "image/png",
  ".svg": "image/svg+xml",
  ".txt": "text/plain; charset=utf-8",
  ".wasm": "application/wasm",
  ".woff2": "font/woff2",
};

async function audit(page, what) {
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa"]).analyze();
  expect(results.violations.map((v) => `${v.id}: ${v.help}`), what).toEqual([]);
}

async function publishArtifact(hub, title, content) {
  const session = await newSession(hub);
  const published = await toolCall(hub, session, "artifact_publish", {
    project_id: hub.projectId,
    title,
    kind: "markdown",
    content,
  });
  return structured(published).artifact_id;
}

async function openShareSheet(page, hub, artifactId) {
  await page.goto(
    `${hub.baseUrl}/#/artifacts/${encodeURIComponent(artifactId)}?project=${encodeURIComponent(hub.projectId)}`,
  );
  await expect(page.locator('.shell.has-selection[data-segment="artifacts"] #hub-frame')).toBeVisible({
    timeout: 8000,
  });
  await expect(page.locator(".hub-share-sheet")).toBeAttached({ timeout: 8000 });
  const opened = await page.evaluate(() => {
    const trigger = document.querySelector('.shell-stage [data-action="stage-more"]');
    const share = document.querySelector('[data-action="stage-share"]');
    if (!trigger || !share) return false;
    trigger.click();
    share.click();
    return true;
  });
  expect(opened).toBe(true);
  const sheet = page.locator(".hub-share-sheet:not([hidden])");
  await expect(sheet).toBeVisible({ timeout: 8000 });
  return sheet;
}

async function tokenColor(page, expr) {
  return page.evaluate((value) => {
    const probe = document.createElement("span");
    probe.style.color = value;
    document.body.append(probe);
    const out = getComputedStyle(probe).color;
    probe.remove();
    return out;
  }, expr);
}

// Parse Cloudflare _headers rules including `! Header-Name` detachments.
function parseHeadersFile(text) {
  const rules = [];
  let current = null;
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trimEnd();
    if (!line.trim() || line.trimStart().startsWith("#")) continue;
    if (!/^\s/.test(line)) {
      current = { pattern: line.trim(), ops: [] };
      rules.push(current);
      continue;
    }
    if (!current) continue;
    const trimmed = line.trim();
    if (trimmed.startsWith("!")) {
      current.ops.push({ type: "detach", name: trimmed.slice(1).trim().toLowerCase() });
      continue;
    }
    const idx = trimmed.indexOf(":");
    if (idx > 0) {
      current.ops.push({
        type: "set",
        name: trimmed.slice(0, idx).trim().toLowerCase(),
        value: trimmed.slice(idx + 1).trim(),
      });
    }
  }
  return rules;
}

function headersForPath(rules, pathname) {
  const out = new Map();
  for (const rule of rules) {
    const matches = rule.pattern.endsWith("/*")
      ? pathname.startsWith(rule.pattern.slice(0, -1))
      : pathname === rule.pattern;
    if (!matches) continue;
    for (const op of rule.ops) {
      if (op.type === "detach") {
        out.delete(op.name);
      } else {
        const values = out.get(op.name) || [];
        values.push(op.value);
        out.set(op.name, values);
      }
    }
  }
  const headers = {};
  for (const [name, values] of out) {
    headers[name] = values.length === 1 ? values[0] : values;
  }
  return headers;
}

function startStaticSiteServer(relayTargetUrl = null) {
  const rules = existsSync(SITE_HEADERS) ? parseHeadersFile(readFileSync(SITE_HEADERS, "utf8")) : [];
  const requests = [];

  const server = http.createServer((req, res) => {
    const reqUrl = new URL(req.url || "/", "http://127.0.0.1");
    requests.push({
      method: req.method,
      url: req.url,
      pathname: reqUrl.pathname,
      search: reqUrl.search,
      headers: { ...req.headers },
    });

    if (relayTargetUrl && reqUrl.pathname.startsWith("/v1/relay")) {
      const target = new URL(reqUrl.pathname + reqUrl.search, relayTargetUrl);
      const client = http.request(
        target,
        { method: req.method, headers: { ...req.headers, host: target.host } },
        (upstream) => {
          res.writeHead(upstream.statusCode || 502, upstream.headers);
          upstream.pipe(res);
        },
      );
      client.on("error", () => {
        res.writeHead(502);
        res.end("relay unavailable");
      });
      req.pipe(client);
      return;
    }

    if (reqUrl.pathname === "/open/frame.html") {
      const headers = headersForPath(rules, "/open/frame.html");
      headers.location = `/open/frame${reqUrl.search}`;
      res.writeHead(307, headers);
      res.end();
      return;
    }

    let filePath =
      reqUrl.pathname === "/open/frame"
        ? path.join(SITE_DIST, "open", "frame.html")
        : path.join(SITE_DIST, reqUrl.pathname === "/" ? "index.html" : reqUrl.pathname);
    if (!filePath.startsWith(SITE_DIST)) {
      res.writeHead(403);
      res.end("forbidden");
      return;
    }
    if (existsSync(filePath) && statSync(filePath).isDirectory()) {
      filePath = path.join(filePath, "index.html");
    }
    if (!existsSync(filePath)) {
      res.writeHead(404);
      res.end("not found");
      return;
    }

    const headers = headersForPath(rules, reqUrl.pathname);
    const ext = path.extname(filePath).toLowerCase();
    headers["content-type"] = headers["content-type"] || MIME[ext] || "application/octet-stream";
    res.writeHead(200, headers);
    res.end(readFileSync(filePath));
  });

  return new Promise((resolve) => {
    server.listen(0, "127.0.0.1", () => {
      const addr = server.address();
      resolve({
        baseUrl: `http://127.0.0.1:${addr.port}`,
        requests,
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

test("share sheet shows Public link defaults above Hub link, creates, copies, revokes, and passes axe", async ({
  hub,
  page,
  context,
}) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  const artifactId = await publishArtifact(hub, "Public share defaults", "# Share defaults\n\nPlain text.\n");
  const encodedId = encodeURIComponent(artifactId);
  const shares = [];

  await page.route(`**/api/v1/artifacts/${encodedId}/public-shares`, async (route) => {
    const method = route.request().method();
    if (method === "GET") {
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          enabled: true,
          available: true,
          reason: null,
          viewer_url: `${hub.baseUrl}/open`,
          active_total: shares.filter((s) => !s.revoked_at).length,
          max_active: 64,
          shares,
        }),
      });
      return;
    }
    if (method === "POST") {
      const created = {
        share_id: "shr_abcdef0123456789",
        url: `${hub.baseUrl}/open#tendril://share?sid=shr_abcdef0123456789&sk=synthetic_one_time`,
        tendril_uri: "tendril://share?sid=shr_abcdef0123456789&sk=synthetic_one_time",
        qr: { size: 21, path: "M0 0h7v7H0z M14 0h7v7h-7z M0 14h7v7H0z" },
        pinned_version: null,
        resolved_version: 1,
        require_protected: false,
        audience: "any",
        max_devices: null,
        label: "",
        created_at: new Date().toISOString(),
        expires_at: new Date(Date.now() + 7 * 86400 * 1000).toISOString(),
        revoked_at: null,
        warnings: [],
      };
      shares.splice(0, shares.length, created);
      await route.fulfill({ status: 201, contentType: "application/json", body: JSON.stringify(created) });
      return;
    }
    await route.continue();
  });
  await page.route(`**/api/v1/artifacts/${encodedId}/public-shares/shr_abcdef0123456789`, async (route) => {
    if (route.request().method() === "DELETE") {
      for (const s of shares) s.revoked_at = new Date().toISOString();
      await route.fulfill({ status: 204 });
      return;
    }
    await route.continue();
  });
  await page.route(`**/api/v1/artifacts/${encodedId}/public-shares/preflight*`, async (route) => {
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        eligible: true,
        blocked_reason: null,
        protected: false,
        confidential: false,
        resolved_version: 1,
        skipped: false,
        skip_reason: null,
        findings: [],
        findings_truncated: false,
      }),
    });
  });

  const sheet = await openShareSheet(page, hub, artifactId);
  const pubSection = sheet.locator(".pub-share-section");
  const hubSection = sheet.locator(".hub-share-hub-section");
  await expect(pubSection).toBeVisible();
  await expect(hubSection).toBeVisible();
  await expect(pubSection.getByRole("heading", { name: "Public link (Tendril)" })).toBeVisible();
  await expect(hubSection.getByRole("heading", { name: /Hub link/ })).toBeVisible();

  const boxes = await Promise.all([pubSection.boundingBox(), hubSection.boundingBox()]);
  expect(boxes[0].y).toBeLessThan(boxes[1].y);

  const versionSelect = pubSection.getByLabel("Version");
  await expect(versionSelect).toBeVisible();
  await expect(versionSelect).toHaveValue("latest");
  await expect(pubSection.getByLabel("Expires")).toHaveValue("604800");
  await expect(pubSection.getByLabel("Who can open")).toHaveValue("any");

  // Create a public share: one-time URL, QR picture, glyph-only confirmCopy (no toast).
  await pubSection.getByRole("button", { name: "Create public link" }).click();
  await expect(pubSection.locator(".pub-share-created")).toBeVisible();
  await expect(pubSection.getByRole("img", { name: "Public share link as a QR picture" })).toBeVisible();
  const pubCopy = pubSection.locator(".pub-share-copy");
  await expect(pubCopy).toBeVisible();
  await expect(pubCopy).toHaveText("");
  await pubCopy.click();
  await expect(pubCopy).toHaveAttribute("aria-label", "Copied");
  await expect(page.locator(".toast-region .toast, .toast")).toHaveCount(0);

  await audit(page, "share sheet");

  // Revoke confirmation focuses Keep and does not use --danger.
  const danger = await tokenColor(page, "var(--danger)");
  const revokeBtn = pubSection.getByRole("button", { name: "Revoke", exact: true });
  await expect(revokeBtn).toBeVisible();
  expect(await revokeBtn.evaluate((el) => getComputedStyle(el).color)).not.toBe(danger);
  await revokeBtn.click();
  const dialog = page.getByRole("dialog", { name: "Revoke this public link?" });
  await expect(dialog.getByRole("button", { name: "Keep" })).toBeFocused();
  const confirmRevoke = dialog.getByRole("button", { name: "Revoke", exact: true });
  expect(await confirmRevoke.evaluate((el) => getComputedStyle(el).backgroundColor)).not.toBe(danger);
  await confirmRevoke.click();
  await expect(dialog).toHaveCount(0);
  await expect(pubSection.locator(".pub-share-created")).toHaveCount(0);

  // Create a Hub link and reload so the copy check verifies zero toast cleanly.
  await hubSection.getByRole("button", { name: "Make link" }).click();
  await expect(hubSection.getByRole("button", { name: "Revoke link" })).toBeVisible();
  await page.reload();
  const reopened = await openShareSheet(page, hub, artifactId);
  const hubCopy = reopened.locator(".hub-share-copy-btn");
  await expect(hubCopy).toBeVisible();
  await expect(hubCopy).toHaveText("");
  await hubCopy.click();
  await expect(hubCopy).toHaveAttribute("aria-label", "Copied");
  await expect(page.locator(".toast-region .toast, .toast")).toHaveCount(0);
});

test("preflight hygiene warning requires acknowledgement in neutral/copper tone without exposing secrets", async ({
  hub,
  page,
}) => {
  const syntheticHome = ["", "home", "example-operator", "private-notes.txt"].join("/");
  const syntheticToken = ["ghp", "A".repeat(36)].join("_");
  const artifactId = await publishArtifact(
    hub,
    "Hygiene check artifact",
    `# Notes\n\nPath: ${syntheticHome}\nToken: ${syntheticToken}\n`,
  );

  // Route public-shares endpoints deterministically so this check validates the
  // warning gate, tone, redaction display, and acknowledgement flow even when a
  // test hub runs without external P2P transport.
  await page.route(`**/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares`, async (route) => {
    if (route.request().method() === "GET") {
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          enabled: true,
          available: true,
          reason: null,
          viewer_url: `${hub.baseUrl}/open`,
          active_total: 0,
          max_active: 64,
          shares: [],
        }),
      });
      return;
    }
    await route.continue();
  });
  await page.route(`**/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares/preflight*`, async (route) => {
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        eligible: true,
        blocked_reason: null,
        protected: false,
        confidential: false,
        resolved_version: 1,
        skipped: false,
        skip_reason: null,
        findings: [
          { category: "home_path", line: 3, snippet: `Path: ${["", "home", "<redacted>", "private-notes.txt"].join("/")}` },
          { category: "credential", line: 4, snippet: `Token: ${["ghp", "<redacted>"].join("_")}` },
        ],
        findings_truncated: false,
      }),
    });
  });

  const sheet = await openShareSheet(page, hub, artifactId);
  const findings = sheet.locator(".pub-share-findings");
  await expect(findings).toBeVisible();
  await expect(findings).not.toContainText(syntheticToken);
  await expect(findings).not.toContainText("example-operator");

  const createBtn = sheet.getByRole("button", { name: "Create public link" });
  await expect(createBtn).toBeDisabled();

  const danger = await tokenColor(page, "var(--danger)");
  const dangerBg = await tokenColor(page, "var(--danger-bg)");
  const style = await findings.evaluate((el) => {
    const cs = getComputedStyle(el);
    return { borderLeftColor: cs.borderLeftColor, backgroundColor: cs.backgroundColor, color: cs.color };
  });
  expect(style.borderLeftColor).not.toBe(danger);
  expect(style.backgroundColor).not.toBe(dangerBg);
  expect(style.color).not.toBe(danger);

  await sheet.getByLabel("I checked these items and want to share publicly").check();
  await expect(createBtn).toBeEnabled();
});

test("Settings > Public shares renders cleanly and passes axe in light and dark themes", async ({ hub, page }) => {
  await page.route("**/api/v1/public-shares", async (route) => {
    if (route.request().method() === "GET") {
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          enabled: true,
          available: true,
          reason: null,
          active_total: 1,
          max_active: 64,
          shares: [
            {
              share_id: "shr_0123456789abcdef",
              project_id: hub.projectId,
              artifact_id: hub.artifactId,
              artifact_title: "Shared note",
              pinned_version: null,
              current_version: 2,
              require_protected: false,
              audience: "claim",
              max_devices: 3,
              claimed_devices: [{ device_id: "dev_abc123", name: "Reader laptop", claimed_at: 1, kicked: false }],
              label: "External review",
              created_at: new Date().toISOString(),
              expires_at: new Date(Date.now() + 7 * 86400 * 1000).toISOString(),
              revoked_at: null,
            },
          ],
        }),
      });
      return;
    }
    await route.continue();
  });

  for (const theme of ["light", "dark"]) {
    await page.emulateMedia({ colorScheme: theme });
    await page.goto(`${hub.baseUrl}/#/settings`);
    await page.evaluate((value) => {
      document.documentElement.dataset.theme = value;
    }, theme);
    await page.getByRole("link", { name: /^Public shares/ }).click();
    await expect(page.locator("main .pub-shares-screen")).toBeVisible();
    await expect(page.locator(".pub-share-count")).toContainText("1 of 64");
    await expect(page.locator(".pub-share-row")).toContainText("Shared note");
    await expect(page.locator(".pub-share-row")).toContainText("Claimed 1/3");
    await audit(page, `public shares ${theme}`);

    const danger = await tokenColor(page, "var(--danger)");
    for (const label of ["Revoke all", "Revoke", "Kick"]) {
      const btn = page.getByRole("button", { name: label, exact: true });
      const color = await btn.evaluate((el) => getComputedStyle(el).color);
      expect(color, `${label} must not use --danger`).not.toBe(danger);
    }
  }
});

test("static /open viewer keeps fragment private and sandboxes /open/frame.html", async ({ page }) => {
  test.skip(!existsSync(OPEN_INDEX), "site/dist/open/index.html is not built yet");
  const server = await startStaticSiteServer(process.env.HUB_SHARES_RELAY || null);
  const cspErrors = [];
  let egressBlocked = false;
  page.on("console", (msg) => {
    const text = msg.text();
    if (msg.type() === "error" && /content security policy|refused to/i.test(text)) {
      if (/connect-src|fetch/i.test(text)) egressBlocked = true;
      else cspErrors.push(text);
    }
  });

  try {
    const syntheticFragment = "tendril://share?sid=shr_test000000000000&sk=fragment_secret_marker";
    await page.goto(`${server.baseUrl}/open#${syntheticFragment}`);

    // The fragment must never appear in any HTTP request path, query, or header.
    for (const req of server.requests) {
      expect(req.url).not.toContain("fragment_secret_marker");
      expect(req.search).not.toContain("fragment_secret_marker");
      expect(JSON.stringify(req.headers)).not.toContain("fragment_secret_marker");
    }

    // Cloudflare Workers Static Assets strips .html with a 307 to /open/frame.
    // Both responses must carry same-origin framing headers, and /open/frame
    // must carry the opaque-origin sandbox policy.
    const parentQuery = `?parent=${encodeURIComponent(server.baseUrl)}`;
    const frameRedirectResp = await page.request.get(`${server.baseUrl}/open/frame.html${parentQuery}`, {
      maxRedirects: 0,
    });
    expect(frameRedirectResp.status()).toBe(307);
    expect(frameRedirectResp.headers().location).toBe(`/open/frame${parentQuery}`);
    expect(frameRedirectResp.headers()["content-security-policy"] || "").toContain("frame-ancestors 'self'");
    expect(frameRedirectResp.headers()["x-frame-options"]).toBe("SAMEORIGIN");

    const frameResp = await page.request.get(`${server.baseUrl}/open/frame${parentQuery}`);
    expect(frameResp.status()).toBe(200);
    const frameCsp = frameResp.headers()["content-security-policy"] || "";
    expect(frameCsp).toContain("sandbox allow-scripts");
    expect(frameCsp).toContain("connect-src 'none'");
    expect(frameCsp).toContain("frame-ancestors 'self'");
    expect(frameResp.headers()["x-frame-options"]).toBe("SAMEORIGIN");

    // Verify /open itself has no unexpected CSP errors when loaded.
    expect(cspErrors).toEqual([]);

    // Embed /open/frame.html inside /open with sandbox="allow-scripts" and verify:
    // 1. the 307 redirect to /open/frame loads with zero unexpected CSP errors
    // 2. invalid postMessage origin/source is ignored
    // 3. HTML artifact fetch egress is blocked by connect-src 'none'
    await page.evaluate(async () => {
      const iframe = document.createElement("iframe");
      iframe.id = "test-open-frame";
      iframe.setAttribute("sandbox", "allow-scripts");
      iframe.src = `/open/frame.html?parent=${encodeURIComponent(location.origin)}`;
      document.body.append(iframe);
      await new Promise((resolve) => iframe.addEventListener("load", resolve, { once: true }));
    });
    const frameHandle = page.frameLocator("#test-open-frame");
    expect(await page.locator("#test-open-frame").getAttribute("sandbox")).toBe("allow-scripts");
    expect(cspErrors).toEqual([]);

    // Send forged hubRender messages (wrong origin and same origin with wrong source).
    const targetFrame = page.frames().find((f) => f.url().includes("/open/frame"));
    expect(targetFrame).toBeTruthy();
    expect(targetFrame.url()).toContain(`/open/frame${parentQuery}`);
    expect(targetFrame.url()).not.toContain("/open/frame.html");
    await targetFrame.evaluate((expectedOrigin) => {
      window.dispatchEvent(
        new MessageEvent("message", {
          origin: "https://evil.example",
          data: { type: "hubRender", kind: "html", html: "<div id='forged-origin'>forged</div>", theme: "light" },
        }),
      );
      window.dispatchEvent(
        new MessageEvent("message", {
          origin: expectedOrigin,
          data: { type: "hubRender", kind: "html", html: "<div id='forged-source'>forged</div>", theme: "light" },
        }),
      );
    }, server.baseUrl);
    const innerFrame = frameHandle.frameLocator("iframe.inner-frame");
    await expect(innerFrame.locator("#forged-origin")).toHaveCount(0);
    await expect(innerFrame.locator("#forged-source")).toHaveCount(0);

    // Positive control: a valid hubRender from /open renders inside iframe.inner-frame
    // and its fetch egress attempt to a reachable same-origin probe is blocked.
    const egressUrl = `${server.baseUrl}/open/index.html?egress-probe=1`;
    await page.evaluate((probeUrl) => {
      const iframe = /** @type {HTMLIFrameElement} */ (document.getElementById("test-open-frame"));
      const html =
        `<div id='legit'>ok</div>` +
        `<script>fetch(${JSON.stringify(probeUrl)}).catch(() => { document.body.dataset.blocked = '1'; });</script>`;
      iframe.contentWindow.postMessage({ type: "hubRender", kind: "html", html, theme: "light" }, "*");
    }, egressUrl);
    await expect(innerFrame.locator("#legit")).toHaveText("ok");
    await expect(innerFrame.locator("body")).toHaveAttribute("data-blocked", "1");
    expect(server.requests.filter((r) => r.search.includes("egress-probe=1"))).toHaveLength(0);
    expect(egressBlocked).toBe(true);
  } finally {
    await server.close();
  }
});
