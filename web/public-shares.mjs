// Public artifact sharing via Tendril: Settings > Public shares and the
// Public link (Tendril) section mounted inside the Artifact Share sheet.
//
// Full public share URLs carry the link secret only in the browser fragment
// and are returned once on creation. This hub never persists them. Revoking a
// share or kicking a claimed device removes access without deleting bytes, so
// those controls use neutral or action tone and never --danger.

import { api } from "./api.mjs";
import { confirmAction } from "./dialog.mjs";
import { confirmCopy, esc, main, paint, stale } from "./dom.mjs";
import { glyphSvg } from "./glyphs.mjs";
import { render } from "./router.mjs";
import { installShellLayout, shellHTML, shellMobileBar, shellStageHead } from "./shell-layout.mjs";
import { fullStamp, relative } from "./time.mjs";
import { toast } from "./toast.mjs";

const DEFAULT_TTL_SECS = "604800";
const DEFAULT_MAX_DEVICES = 3;
const MAX_DEVICES_CAP = 16;
const MAX_LABEL_BYTES = 64;
const MAX_ACTIVE_DEFAULT = 64;

const TTL_OPTIONS = [
  { value: "3600", label: "1 hour" },
  { value: "86400", label: "24 hours" },
  { value: "604800", label: "7 days" },
  { value: "2592000", label: "30 days" },
  { value: "", label: "No expiry" },
];

const UTF8 = new TextEncoder();

// The listing currently painted on Settings > Public shares, for delegated
// actions to read names without trusting mutable DOM text.
let screenMounted = null;

function isExpired(share) {
  if (!share?.expires_at) return false;
  const ms = Date.parse(share.expires_at);
  return Number.isFinite(ms) && ms <= Date.now();
}

function isActive(share) {
  return Boolean(share) && !share.revoked_at && !isExpired(share);
}

function activeDevices(share) {
  return (Array.isArray(share?.claimed_devices) ? share.claimed_devices : []).filter((d) => !d.kicked);
}

function versionText(share) {
  if (share.pinned_version != null) return `v${Number(share.pinned_version)}`;
  if (share.current_version != null) return `latest (v${Number(share.current_version)})`;
  return "latest";
}

function audienceText(share) {
  if (share.audience === "claim") {
    const claimed = activeDevices(share).length;
    const cap = Number(share.max_devices) || DEFAULT_MAX_DEVICES;
    return `Claimed ${claimed}/${cap}`;
  }
  return "Anyone";
}

function expiryHTML(share) {
  if (!share.expires_at) return "No expiry";
  const ms = Date.parse(share.expires_at);
  if (!Number.isFinite(ms)) return "No expiry";
  if (ms <= Date.now()) return `expired ${esc(relative(ms))}`;
  const full = fullStamp(ms);
  return `<span title="${esc(full)}">expires ${esc(relative(ms))}</span>`;
}

// The QR modules as one path over a size-by-size grid, with the four-module
// quiet zone a reader needs around it. Dark is ink, light is ground in both
// themes, mirroring web/phones.mjs.
function qrSvg(qr) {
  if (!qr || typeof qr.size !== "number" || typeof qr.path !== "string") return "";
  const span = qr.size + 8;
  return `<svg class="pub-share-qr" viewBox="-4 -4 ${span} ${span}" role="img" aria-label="Public share link as a QR picture" shape-rendering="crispEdges"><rect x="-4" y="-4" width="${span}" height="${span}" class="pub-share-qr-bg"/><path d="${esc(qr.path)}" class="pub-share-qr-ink"/></svg>`;
}

function copyButton(label, actionAttr, extraAttrs = "") {
  return `<button type="button" class="pub-share-copy" ${actionAttr} ${extraAttrs} aria-label="${esc(label)}">${glyphSvg("copy", { size: 16 })}</button>`;
}

function countPill(activeTotal, maxActive) {
  const cap = Number(maxActive) || MAX_ACTIVE_DEFAULT;
  return `<span class="pub-share-count mono">${Number(activeTotal) || 0} of ${cap}</span>`;
}

function claimedDevicesHTML(share, { artifactId, scope }) {
  const devices = Array.isArray(share.claimed_devices) ? share.claimed_devices : [];
  if (share.audience !== "claim" || !devices.length) return "";
  const rows = devices
    .map((device) => {
      const name = device.name || String(device.device_id || "").slice(0, 10) || "device";
      const state = device.kicked
        ? `<span class="pub-share-state">kicked</span>`
        : `<button type="button" class="btn-outline pub-share-row-btn" data-action="${scope}-kick" data-artifact-id="${esc(artifactId)}" data-share-id="${esc(share.share_id)}" data-device-id="${esc(device.device_id)}" data-device-name="${esc(name)}">Kick</button>`;
      return `<li class="pub-share-device">
        <span class="pub-share-device-name">${esc(name)}</span>
        ${state}
      </li>`;
    })
    .join("");
  return `<ul class="pub-share-devices" aria-label="Claimed devices">${rows}</ul>`;
}

function screenRowHTML(share) {
  const active = isActive(share);
  const title = share.artifact_title || share.artifact_id;
  const label = (share.label || "").trim();
  const stateLabel = active
    ? `<span class="pub-share-state is-active"><span class="pub-share-dot" aria-hidden="true"></span>active</span>`
    : share.revoked_at
      ? `<span class="pub-share-state">revoked</span>`
      : `<span class="pub-share-state">expired</span>`;
  const parts = [
    esc(share.project_id),
    esc(versionText(share)),
    esc(audienceText(share)),
    expiryHTML(share),
  ];
  if (label) parts.push(esc(label));
  const action = active
    ? `<button type="button" class="btn-outline pub-share-row-btn" data-action="pub-shares-revoke" data-artifact-id="${esc(share.artifact_id)}" data-share-id="${esc(share.share_id)}" data-title="${esc(title)}">Revoke</button>`
    : "";
  const devices = active
    ? claimedDevicesHTML(share, { artifactId: share.artifact_id, scope: "pub-shares" })
    : "";
  return `<li class="pub-share-row">
    <div class="pub-share-row-top">
      <div class="pub-share-row-main">
        <div class="pub-share-row-title">
          <a class="pub-share-artifact-link" href="#/artifacts/${encodeURIComponent(share.artifact_id)}">${esc(title)}</a>
          ${stateLabel}
        </div>
        <div class="pub-share-meta mono">${parts.join(" · ")}</div>
      </div>
      ${action}
    </div>
    ${devices}
  </li>`;
}

function screenBodyHTML(listing) {
  const shares = Array.isArray(listing.shares) ? listing.shares : [];
  const active = shares.filter(isActive);
  const inactive = shares.filter((s) => !isActive(s));
  const ordered = active.concat(inactive);
  const maxActive = Number(listing.max_active) || MAX_ACTIVE_DEFAULT;
  const activeTotal = Number(listing.active_total ?? active.length) || 0;

  if (!listing.enabled || !listing.available) {
    const reason = listing.reason || "Public shares are unavailable on this hub.";
    return `<div class="shell-pad pub-shares-screen">
      <section class="pub-shares-section" aria-labelledby="pub-shares-status-label">
        <h2 class="form-group-label pub-shares-label" id="pub-shares-status-label"><span>Public shares</span>${countPill(0, maxActive)}</h2>
        <p class="pub-shares-prose">${esc(reason)}</p>
      </section>
    </div>`;
  }

  const revokeAll = active.length
    ? `<button type="button" class="btn-outline pub-shares-revoke-all" data-action="pub-shares-revoke-all" data-count="${active.length}">Revoke all</button>`
    : "";
  const list = ordered.length
    ? `<ul class="pub-share-list">${ordered.map(screenRowHTML).join("")}</ul>
       <p class="pub-shares-prose">Revoking a share stops link access immediately and deletes no artifact bytes.</p>`
    : `<p class="pub-shares-prose">No public shares are active. Open an artifact and choose Share to make one.</p>`;

  return `<div class="shell-pad pub-shares-screen">
    <section class="pub-shares-section" aria-labelledby="pub-shares-list-label">
      <div class="pub-shares-head-row">
        <h2 class="form-group-label pub-shares-label" id="pub-shares-list-label"><span>Active shares</span>${countPill(activeTotal, maxActive)}</h2>
        ${revokeAll}
      </div>
      ${list}
    </section>
  </div>`;
}

function screenMeta(listing) {
  const maxActive = Number(listing.max_active) || MAX_ACTIVE_DEFAULT;
  const activeTotal = Number(listing.active_total) || 0;
  return `Settings · ${activeTotal} of ${maxActive} active`;
}

export async function publicSharesScreen(gen) {
  const listing = await api("/api/v1/public-shares");
  if (stale(gen)) return;
  const meta = screenMeta(listing);
  const body = screenBodyHTML(listing);
  const isDesktop = window.matchMedia("(min-width: 720px)").matches;
  paint(
    gen,
    shellHTML({
      segment: "settings",
      noIndex: true,
      stageHead: isDesktop
        ? shellStageHead("Public shares", meta, "", "#/settings")
        : shellMobileBar("Public shares", meta, "#/settings"),
      stageControls: isDesktop
        ? `<div class="shell-controls"><nav class="phones-crumb" aria-label="Path"><a href="#/settings">Settings</a><span aria-hidden="true">/</span><span>Public shares</span></nav></div>`
        : "",
      stageBody: body,
    }),
  );
  installShellLayout(main);
  screenMounted = { gen, listing };
}

async function revokeScreenShare(button) {
  const artifactId = button.dataset.artifactId || "";
  const shareId = button.dataset.shareId || "";
  const title = button.dataset.title || "this artifact";
  const ok = await confirmAction({
    title: `Revoke public link for ${title}?`,
    body: "Anyone holding this link loses access. The artifact itself is not deleted.",
    safe: "Keep",
    danger: "Revoke",
    tone: "action",
    commit: () =>
      api(`/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares/${encodeURIComponent(shareId)}`, {
        method: "DELETE",
      }),
  });
  if (ok) render();
}

async function kickScreenDevice(button) {
  const artifactId = button.dataset.artifactId || "";
  const shareId = button.dataset.shareId || "";
  const deviceId = button.dataset.deviceId || "";
  const name = button.dataset.deviceName || "this device";
  const ok = await confirmAction({
    title: `Kick ${name}?`,
    body: "This device loses access to the share. Other claimed devices keep access.",
    safe: "Keep",
    danger: "Kick",
    tone: "action",
    commit: () =>
      api(
        `/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares/${encodeURIComponent(shareId)}/devices/${encodeURIComponent(deviceId)}`,
        { method: "DELETE" },
      ),
  });
  if (ok) render();
}

async function revokeAllScreenShares(button) {
  const count = Number(button.dataset.count) || 0;
  const ok = await confirmAction({
    title: `Revoke all ${count} active public ${count === 1 ? "share" : "shares"}?`,
    body: "Every public link stops working immediately. No artifact bytes are deleted.",
    safe: "Keep",
    danger: "Revoke all",
    tone: "action",
    commit: () => api("/api/v1/public-shares", { method: "DELETE" }),
  });
  if (ok) render();
}

if (typeof document !== "undefined") {
  document.addEventListener("click", (event) => {
    const target = /** @type {HTMLElement} */ (event.target).closest?.("[data-action^='pub-shares-']");
    if (!(target instanceof HTMLElement) || !screenMounted) return;
    const action = target.dataset.action;
    if (action === "pub-shares-revoke") revokeScreenShare(target);
    else if (action === "pub-shares-kick") kickScreenDevice(target);
    else if (action === "pub-shares-revoke-all") revokeAllScreenShares(target);
  });
  window.addEventListener("hashchange", () => {
    if (!/^#\/public-shares(\?|$)/.test(location.hash)) screenMounted = null;
  });
}

function findingsHTML(preflight, acknowledged) {
  const findings = Array.isArray(preflight?.findings) ? preflight.findings : [];
  if (!findings.length) return "";
  const items = findings
    .map(
      (f) =>
        `<li class="pub-share-finding"><span class="pub-share-finding-cat mono">${esc(f.category)}</span> <span class="pub-share-finding-line mono">line ${Number(f.line) || 0}</span><div class="pub-share-finding-snippet mono">${esc(f.snippet)}</div></li>`,
    )
    .join("");
  const more = preflight.findings_truncated
    ? `<p class="pub-share-note">More findings omitted.</p>`
    : "";
  return `<div class="pub-share-findings" role="region" aria-label="Pre-share hygiene findings">
    <p class="pub-share-findings-title">Check before sharing publicly</p>
    <p class="pub-share-note">Redacted excerpts from this version matched paths, local addresses, or token shapes.</p>
    <ul class="pub-share-findings-list">${items}</ul>
    ${more}
    <label class="pub-share-ack">
      <input type="checkbox" data-ps="ack"${acknowledged ? " checked" : ""}>
      <span>I checked these items and want to share publicly</span>
    </label>
  </div>`;
}

function createdHTML(created) {
  if (!created) return "";
  const warnings = Array.isArray(created.warnings) && created.warnings.length
    ? `<ul class="pub-share-warnings">${created.warnings.map((w) => `<li>${esc(w)}</li>`).join("")}</ul>`
    : "";
  return `<div class="pub-share-created" role="status">
    <p class="pub-share-created-title">Public link ready</p>
    <div class="pub-share-url-row">
      <span class="pub-share-url mono" title="${esc(created.url)}">${esc(created.url)}</span>
      ${copyButton("Copy public link", 'data-ps="copy-url"')}
    </div>
    ${qrSvg(created.qr)}
    ${warnings}
    <p class="pub-share-note">Shown once. This hub does not store the link secret.</p>
  </div>`;
}

function artifactShareRowHTML(share, artifactId) {
  const label = (share.label || "").trim();
  const parts = [esc(versionText(share)), esc(audienceText(share)), expiryHTML(share)];
  if (label) parts.push(esc(label));
  const devices = claimedDevicesHTML(share, { artifactId, scope: "ps" });
  return `<li class="pub-share-row pub-share-row-compact">
    <div class="pub-share-row-top">
      <div class="pub-share-row-main">
        <div class="pub-share-meta mono">${parts.join(" · ")}</div>
      </div>
      <button type="button" class="btn-outline pub-share-row-btn" data-ps="revoke" data-share-id="${esc(share.share_id)}">Revoke</button>
    </div>
    ${devices}
  </li>`;
}

function preflightQuery(mode, shownVersion) {
  if (mode === "pin" && Number.isFinite(Number(shownVersion))) {
    return `?version=${encodeURIComponent(String(Number(shownVersion)))}`;
  }
  return "";
}

/**
 * Mount the Public link (Tendril) section inside the Artifact Share sheet.
 * Returns a `{ dispose() }` handle that stops stale async updates.
 */
export function mountPublicShareSection(container, { artifactId, current, shownVersion, liveDraft = false, onChanged }) {
  let alive = true;
  let loadSeq = 0;
  let listing = null;
  let preflight = null;
  let created = null;
  let errorText = "";
  let creating = false;
  let versionMode = "latest";
  let ttl = DEFAULT_TTL_SECS;
  let audience = "any";
  let maxDevices = String(DEFAULT_MAX_DEVICES);
  let label = "";
  let acknowledged = false;

  const isAlive = () => alive && container.isConnected;
  const effectivePinMode = () => (!liveDraft && versionMode === "pin" ? "pin" : "latest");

  function renderSection() {
    if (!isAlive()) return;
    if (!listing) {
      container.innerHTML = `<div class="pub-share-head"><h3 class="section-label pub-share-section-label">Public link (Tendril)</h3></div>
        <p class="pub-share-note">${errorText ? esc(errorText) : "Checking public share settings."}</p>`;
      return;
    }

    const active = (Array.isArray(listing.shares) ? listing.shares : []).filter(isActive);
    const maxActive = Number(listing.max_active) || MAX_ACTIVE_DEFAULT;
    const activeTotal = Number(listing.active_total ?? active.length) || 0;
    const head = `<div class="pub-share-head">
      <h3 class="section-label pub-share-section-label">Public link (Tendril)</h3>
      ${countPill(activeTotal, maxActive)}
    </div>`;

    if (!listing.enabled || !listing.available) {
      const reason = listing.reason || "Public shares are unavailable on this hub.";
      container.innerHTML = `${head}<p class="pub-share-note">${esc(reason)}</p>`;
      return;
    }

    const findings = Array.isArray(preflight?.findings) ? preflight.findings : [];
    const needsAck = findings.length > 0 && !acknowledged;
    const blocked = preflight && preflight.eligible === false;
    const blockedReason =
      preflight?.blocked_reason ||
      "Plain public shares are forbidden on confidential projects. Encrypt this artifact first.";
    const formError = errorText ? `<p class="pub-share-error" role="alert">${esc(errorText)}</p>` : "";

    const bodyParts = [head];
    if (created) bodyParts.push(createdHTML(created));

    if (blocked) {
      bodyParts.push(`<div class="pub-share-blocked" role="note">${esc(blockedReason)}</div>`);
    } else {
      const ttlOpts = TTL_OPTIONS.map(
        (opt) => `<option value="${esc(opt.value)}"${ttl === opt.value ? " selected" : ""}>${esc(opt.label)}</option>`,
      ).join("");
      const shownNum = Number(shownVersion) || 1;
      const mode = effectivePinMode();
      const pinOption = liveDraft
        ? `<option value="pin" disabled>Pin to v${shownNum} (draft, not sealed)</option>`
        : `<option value="pin"${mode === "pin" ? " selected" : ""}>Pin to v${shownNum}</option>`;
      const submitDisabled = creating || needsAck || !preflight;
      bodyParts.push(`<form class="pub-share-form" data-ps="form">
        <div class="pub-share-field">
          <label class="pub-share-label" for="ps-version">Version</label>
          <select id="ps-version" class="pub-share-input" data-ps="version">
            <option value="latest"${mode === "latest" ? " selected" : ""}>Latest version (updates automatically)</option>
            ${pinOption}
          </select>
        </div>
        <div class="pub-share-field">
          <label class="pub-share-label" for="ps-ttl">Expires</label>
          <select id="ps-ttl" class="pub-share-input" data-ps="ttl">${ttlOpts}</select>
        </div>
        <div class="pub-share-field">
          <label class="pub-share-label" for="ps-audience">Who can open</label>
          <select id="ps-audience" class="pub-share-input" data-ps="audience">
            <option value="any"${audience === "any" ? " selected" : ""}>Anyone with the link</option>
            <option value="claim"${audience === "claim" ? " selected" : ""}>Limited devices</option>
          </select>
        </div>
        <div class="pub-share-field" data-ps="max-devices-wrap"${audience === "claim" ? "" : " hidden"}>
          <label class="pub-share-label" for="ps-max-devices">Device limit (1 to ${MAX_DEVICES_CAP})</label>
          <input id="ps-max-devices" class="pub-share-input mono" data-ps="max-devices" type="number" min="1" max="${MAX_DEVICES_CAP}" value="${esc(maxDevices)}">
        </div>
        <div class="pub-share-field">
          <label class="pub-share-label" for="ps-label">Label (optional)</label>
          <input id="ps-label" class="pub-share-input" data-ps="label" type="text" value="${esc(label)}" placeholder="Shared review">
        </div>
        ${findingsHTML(preflight, acknowledged)}
        ${formError}
        <div class="pub-share-actions">
          <button type="submit" class="primary pub-share-create"${submitDisabled ? " disabled" : ""}>${creating ? "Creating…" : "Create public link"}</button>
        </div>
      </form>`);
    }

    if (active.length) {
      bodyParts.push(`<div class="pub-share-active">
        <h4 class="section-label pub-share-subhead"><span>Active public links</span> <span class="mono">${active.length}</span></h4>
        <ul class="pub-share-list">${active.map((s) => artifactShareRowHTML(s, artifactId)).join("")}</ul>
      </div>`);
    }

    container.innerHTML = bodyParts.join("");
    bindEvents();
  }

  function syncCreateState() {
    const btn = /** @type {HTMLButtonElement | null} */ (container.querySelector(".pub-share-create"));
    if (!btn) return;
    const findings = Array.isArray(preflight?.findings) ? preflight.findings : [];
    btn.disabled = creating || !preflight || (findings.length > 0 && !acknowledged);
  }

  function bindEvents() {
    const form = container.querySelector('[data-ps="form"]');
    form?.addEventListener("submit", onCreate);

    container.querySelector('[data-ps="version"]')?.addEventListener("change", (event) => {
      const picked = /** @type {HTMLSelectElement} */ (event.target).value;
      versionMode = !liveDraft && picked === "pin" ? "pin" : "latest";
      acknowledged = false;
      errorText = "";
      refreshPreflight();
    });

    container.querySelector('[data-ps="ttl"]')?.addEventListener("change", (event) => {
      ttl = /** @type {HTMLSelectElement} */ (event.target).value;
    });

    container.querySelector('[data-ps="audience"]')?.addEventListener("change", (event) => {
      audience = /** @type {HTMLSelectElement} */ (event.target).value === "claim" ? "claim" : "any";
      const wrap = container.querySelector('[data-ps="max-devices-wrap"]');
      if (wrap) wrap.hidden = audience !== "claim";
    });

    container.querySelector('[data-ps="max-devices"]')?.addEventListener("input", (event) => {
      maxDevices = /** @type {HTMLInputElement} */ (event.target).value;
    });

    container.querySelector('[data-ps="label"]')?.addEventListener("input", (event) => {
      label = /** @type {HTMLInputElement} */ (event.target).value;
    });

    container.querySelector('[data-ps="ack"]')?.addEventListener("change", (event) => {
      acknowledged = /** @type {HTMLInputElement} */ (event.target).checked;
      syncCreateState();
    });

    const copyBtn = container.querySelector('[data-ps="copy-url"]');
    if (copyBtn instanceof HTMLElement && created?.url) {
      copyBtn.addEventListener("click", () => {
        confirmCopy(copyBtn, created.url, () => toast("Nothing copied."));
      });
    }

    for (const btn of container.querySelectorAll('[data-ps="revoke"]')) {
      btn.addEventListener("click", async () => {
        const shareId = /** @type {HTMLElement} */ (btn).dataset.shareId || "";
        const ok = await confirmAction({
          title: "Revoke this public link?",
          body: "Anyone holding it loses access. The artifact itself is not deleted.",
          safe: "Keep",
          danger: "Revoke",
          tone: "action",
          commit: () =>
            api(`/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares/${encodeURIComponent(shareId)}`, {
              method: "DELETE",
            }),
        });
        if (!ok || !isAlive()) return;
        if (created?.share_id === shareId) created = null;
        await reloadAll();
        onChanged?.();
      });
    }

    for (const btn of container.querySelectorAll('[data-ps-kick], [data-action="ps-kick"]')) {
      btn.addEventListener("click", async () => {
        const el = /** @type {HTMLElement} */ (btn);
        const shareId = el.dataset.shareId || "";
        const deviceId = el.dataset.deviceId || "";
        const name = el.dataset.deviceName || "this device";
        const ok = await confirmAction({
          title: `Kick ${name}?`,
          body: "This device loses access to the share. Other claimed devices keep access.",
          safe: "Keep",
          danger: "Kick",
          tone: "action",
          commit: () =>
            api(
              `/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares/${encodeURIComponent(shareId)}/devices/${encodeURIComponent(deviceId)}`,
              { method: "DELETE" },
            ),
        });
        if (!ok || !isAlive()) return;
        await reloadAll();
        onChanged?.();
      });
    }
  }

  async function onCreate(event) {
    event.preventDefault();
    if (creating || !preflight || preflight.eligible === false) return;
    const trimmedLabel = label.trim();
    if (UTF8.encode(trimmedLabel).length > MAX_LABEL_BYTES) {
      errorText = `Label must be ${MAX_LABEL_BYTES} bytes or shorter.`;
      renderSection();
      return;
    }
    const payload = {
      pin_version: effectivePinMode() === "pin" ? Number(shownVersion) : null,
      ttl_secs: ttl === "" ? null : Number(ttl),
      audience,
    };
    if (audience === "claim") {
      const cap = Math.trunc(Number(maxDevices));
      if (!Number.isFinite(cap) || cap < 1 || cap > MAX_DEVICES_CAP) {
        errorText = `Device limit must be between 1 and ${MAX_DEVICES_CAP}.`;
        renderSection();
        return;
      }
      payload.max_devices = cap;
    }
    if (trimmedLabel) payload.label = trimmedLabel;

    creating = true;
    errorText = "";
    renderSection();
    try {
      const result = await api(`/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares`, {
        method: "POST",
        body: JSON.stringify(payload),
      });
      if (!isAlive()) return;
      created = result;
      label = "";
      acknowledged = false;
      try {
        await reloadListOnly();
      } catch {}
      onChanged?.();
    } catch (error) {
      if (!isAlive()) return;
      errorText = error.message || "Could not create public link.";
    } finally {
      creating = false;
      if (isAlive()) renderSection();
    }
  }

  async function reloadListOnly() {
    const seq = ++loadSeq;
    const nextListing = await api(`/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares`);
    if (!isAlive() || seq !== loadSeq) return;
    listing = nextListing;
  }

  async function refreshPreflight() {
    const seq = ++loadSeq;
    preflight = null;
    errorText = "";
    renderSection();
    try {
      const next = await api(
        `/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares/preflight${preflightQuery(effectivePinMode(), shownVersion)}`,
      );
      if (!isAlive() || seq !== loadSeq) return;
      preflight = next;
    } catch (error) {
      if (!isAlive() || seq !== loadSeq) return;
      preflight = null;
      errorText = error.message || "Could not run pre-share check.";
    }
    renderSection();
  }

  async function reloadAll() {
    const seq = ++loadSeq;
    preflight = null;
    errorText = "";
    renderSection();
    try {
      const nextListing = await api(`/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares`);
      if (!isAlive() || seq !== loadSeq) return;
      listing = nextListing;
      if (listing.enabled && listing.available) {
        const nextPreflight = await api(
          `/api/v1/artifacts/${encodeURIComponent(artifactId)}/public-shares/preflight${preflightQuery(effectivePinMode(), shownVersion)}`,
        );
        if (!isAlive() || seq !== loadSeq) return;
        preflight = nextPreflight;
      } else {
        preflight = null;
      }
    } catch (error) {
      if (!isAlive() || seq !== loadSeq) return;
      preflight = null;
      errorText = error.message || "Could not load public shares.";
    }
    renderSection();
  }

  const ready = reloadAll().catch(() => {});

  return {
    ready,
    dispose() {
      alive = false;
      loadSeq += 1;
    },
  };
}
