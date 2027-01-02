// Static public viewer for Tendril artifact shares (`#tendril://share?...`).
// Secrets (fragment, share URI, sk, and password) stay strictly in memory and
// are never logged or persisted in browser storage.
import {
  TendrilWebClient,
  b64urlDecode,
  initTendril,
  openTendrilVault,
  parseShareUri,
} from "./vendor/tendril/src/index.js";
import { decrypt, INSECURE_CONTEXT, UNSUPPORTED_ENVELOPE } from "./vendor/crypto.mjs";

const THEME_KEY = "hub-open-theme";
const VAULT_DB_NAME = "agent-hub-share-viewer";
const TAG_CONTROL = 0x01;
const TAG_CHUNK = 0x02;
const TAG_DONE = 0x03;
const MAX_BYTES = 52_428_800;
const CONNECT_TIMEOUT_MS = 25_000;
const TRANSFER_DEADLINE_MS = 120_000;
const POLL_SLICE_MS = 5_000;
const VISIBILITY_COOLDOWN_MS = 60_000;
const MIN_FRAME_HEIGHT = 120;
const MAX_FRAME_HEIGHT = 200_000;
const SHA256_RE = /^[0-9a-f]{64}$/;

const encoder = new TextEncoder();
const decoder = new TextDecoder();

const ERROR_COPY = {
  share_expired: {
    title: "Share expired",
    message: "This share link has expired and is no longer accepting connections.",
    retryable: false,
  },
  share_device_kicked: {
    title: "Access revoked",
    message: "This device no longer has access to this share link.",
    retryable: false,
  },
  share_claim_limit_reached: {
    title: "Device limit reached",
    message: "This share link has already reached its maximum number of claimed devices.",
    retryable: false,
  },
  policy_blocked: {
    title: "Blocked by hub policy",
    message: "The hub refused to serve this artifact version under its confidentiality policy.",
    retryable: false,
  },
  protocol_error: {
    title: "Unexpected response",
    message: "The hub returned an invalid response for this share.",
    retryable: true,
  },
  timeout: {
    title: "Connection timed out",
    message: "Could not reach the hub in time. It may be offline, asleep, or restarting.",
    retryable: true,
  },
  integrity_error: {
    title: "Integrity check failed",
    message: "The downloaded content did not match its SHA-256 digest and was not displayed.",
    retryable: true,
  },
  unsupported_audience: {
    title: "Unsupported share type",
    message: "This viewer supports public and claimed-device shares only.",
    retryable: false,
  },
  "insecure-context": {
    title: "Secure context required",
    message:
      "Web Crypto is unavailable in this browser context. Open this viewer over HTTPS or localhost.",
    retryable: false,
  },
  revoked: {
    title: "Share unavailable",
    message: "This share link is no longer active.",
    retryable: false,
  },
  not_found: {
    title: "Share unavailable",
    message: "This artifact or share link could not be found.",
    retryable: false,
  },
  share_not_found: {
    title: "Share unavailable",
    message: "This share link could not be found or has been withdrawn.",
    retryable: false,
  },
  share_revoked: {
    title: "Share unavailable",
    message: "This share link is no longer active.",
    retryable: false,
  },
  too_large: {
    title: "Artifact too large",
    message: "This artifact exceeds the maximum public share size.",
    retryable: false,
  },
  unauthorized: {
    title: "Access denied",
    message: "This share link does not grant access to this artifact.",
    retryable: false,
  },
  peer_revoked: {
    title: "Access revoked",
    message: "This peer's access to this share link has been revoked.",
    retryable: false,
  },
};

const FATAL_REFRESH_CODES = new Set([
  "share_expired",
  "share_device_kicked",
  "share_claim_limit_reached",
  "share_not_found",
  "share_revoked",
  "too_large",
  "unauthorized",
  "peer_revoked",
  "policy_blocked",
  "revoked",
  "not_found",
]);

function codedError(code, message) {
  return Object.assign(new Error(message), { code });
}

function createThemeStore() {
  let memory = null;
  return {
    read() {
      try {
        return window.localStorage.getItem(THEME_KEY);
      } catch {
        return memory;
      }
    },
    write(value) {
      memory = value;
      try {
        window.localStorage.setItem(THEME_KEY, value);
      } catch {}
    },
  };
}

function preferredTheme() {
  try {
    if (window.matchMedia("(prefers-color-scheme: dark)").matches) return "dark";
  } catch {}
  return "light";
}

function isLoopbackHost(hostname) {
  return (
    hostname === "127.0.0.1" ||
    hostname === "localhost" ||
    hostname === "[::1]" ||
    hostname === "::1"
  );
}

function escHtml(value) {
  return String(value)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function safeHref(url) {
  const value = String(url == null ? "" : url).trim();
  if (!value || /[\s\u0000-\u001f\u007f]/.test(value)) return null;
  const colon = value.indexOf(":");
  if (colon === -1) return value;
  const scheme = value.slice(0, colon);
  if (/[/?#]/.test(scheme)) return value;
  return ["http", "https", "mailto"].includes(scheme.toLowerCase()) ? value : null;
}

function parseMarkdown(source) {
  const lib = globalThis.marked;
  if (!lib || typeof lib.parse !== "function" || typeof lib.Marked !== "function") {
    return null;
  }
  const engine = new lib.Marked();
  engine.use({
    renderer: {
      html(token) {
        return escHtml(token.raw != null ? token.raw : token.text || "");
      },
      link(token) {
        const text = this.parser.parseInline(token.tokens || []);
        const href = safeHref(token.href);
        if (!href) return text;
        const title = token.title ? ` title="${escHtml(token.title)}"` : "";
        return `<a href="${escHtml(href)}"${title}>${text}</a>`;
      },
    },
  });
  return engine.parse(source);
}

function renderCallouts(html) {
  return html.replace(
    /<blockquote>\s*<p>\[!(NOTE|TIP|WARNING|CAUTION)\]([\s\S]*?)<\/p>([\s\S]*?)<\/blockquote>/g,
    (match, marker, first, tail) => {
      const body = first.replace(/^\s*(<br\s*\/?>)?/, "").trim();
      const head = body ? `<p>${body}</p>` : "";
      return `<aside class="hub-callout ${marker.toLowerCase()}">${head}${tail}</aside>`;
    }
  );
}

function renderMermaidPlaceholders(html) {
  return html.replace(
    /<pre><code class="language-mermaid">([\s\S]*?)<\/code><\/pre>/g,
    (match, body) => `<pre class="mermaid">${body}</pre>`
  );
}

function bytesToHex(bytes) {
  let out = "";
  for (let i = 0; i < bytes.length; i += 1) {
    out += bytes[i].toString(16).padStart(2, "0");
  }
  return out;
}

function formatBytes(count) {
  if (count < 1024) return `${count} B`;
  if (count < 1024 * 1024) return `${(count / 1024).toFixed(1)} KiB`;
  return `${(count / (1024 * 1024)).toFixed(1)} MiB`;
}

function formatCheckTime(ts) {
  try {
    return new Date(ts).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  } catch {
    return "";
  }
}

let mermaidSourcePromise = null;
function loadMermaidSource() {
  if (!mermaidSourcePromise) {
    mermaidSourcePromise = fetch(new URL("./vendor/mermaid.runtime.js", import.meta.url).href, {
      credentials: "omit",
      referrerPolicy: "no-referrer",
    })
      .then((res) => (res.ok ? res.text() : null))
      .catch(() => {
        mermaidSourcePromise = null;
        return null;
      });
  }
  return mermaidSourcePromise;
}

function parseShareFragment() {
  const rawHash = window.location.hash.startsWith("#") ? window.location.hash.slice(1) : "";
  if (!rawHash || !rawHash.startsWith("tendril://share")) {
    return null;
  }
  return rawHash;
}

function validateMeta(msg) {
  if (!msg || typeof msg !== "object" || msg.v !== 1 || msg.op !== "meta") {
    throw codedError("protocol_error", "invalid metadata frame");
  }
  if (msg.kind !== "html" && msg.kind !== "markdown") {
    throw codedError("protocol_error", "unsupported artifact kind");
  }
  if (!Number.isInteger(msg.version) || msg.version < 1) {
    throw codedError("protocol_error", "invalid version number");
  }
  if (!Number.isInteger(msg.size_bytes) || msg.size_bytes < 0 || msg.size_bytes > MAX_BYTES) {
    throw codedError("protocol_error", "artifact exceeds allowed size");
  }
  if (typeof msg.sha256 !== "string" || !SHA256_RE.test(msg.sha256)) {
    throw codedError("protocol_error", "invalid sha256 digest");
  }
  if (!Number.isInteger(msg.chunks) || msg.chunks < 0) {
    throw codedError("protocol_error", "invalid chunk count");
  }
  if (msg.size_bytes === 0 && msg.chunks !== 0) {
    throw codedError("protocol_error", "inconsistent chunk count");
  }
  if (msg.size_bytes > 0 && msg.chunks === 0) {
    throw codedError("protocol_error", "inconsistent chunk count");
  }
  return msg;
}

function mapCloseCode(ev) {
  const reason = typeof ev?.reason === "string" ? ev.reason : "";
  if (ERROR_COPY[reason]) return reason;
  if (ev?.refusal === "revoked" || ev?.code === 1008) return "share_device_kicked";
  return "protocol_error";
}

async function fetchArtifactOverSession(session, ifNoneMatchSha256, onProgress, signal) {
  const reqPayload = encoder.encode(
    JSON.stringify({
      v: 1,
      op: "fetch",
      if_none_match_sha256: ifNoneMatchSha256 || null,
    })
  );
  const reqFrame = new Uint8Array(1 + reqPayload.length);
  reqFrame[0] = TAG_CONTROL;
  reqFrame.set(reqPayload, 1);
  await session.sendData(reqFrame);

  const deadline = performance.now() + TRANSFER_DEADLINE_MS;
  let meta = null;
  let assembled = null;
  let expectedSeq = 0;
  let receivedBytes = 0;
  let receivedChunks = 0;

  while (true) {
    if (signal?.aborted) {
      throw codedError("aborted", "cancelled");
    }
    const remaining = deadline - performance.now();
    if (remaining <= 0) {
      throw codedError("timeout", "transfer timed out");
    }
    const slice = Math.max(100, Math.min(POLL_SLICE_MS, Math.ceil(remaining)));
    const ev = await session.pollEvent(slice);
    if (ev.status === "would_block") {
      continue;
    }
    if (ev.status === "eof") {
      throw codedError("protocol_error", "stream ended before transfer finished");
    }
    if (ev.event === "closed") {
      throw codedError(mapCloseCode(ev), "share session closed");
    }
    if (ev.event !== "data" || typeof ev.data_b64 !== "string") {
      continue;
    }

    const frame = b64urlDecode(ev.data_b64);
    if (frame.length < 1) {
      throw codedError("protocol_error", "empty frame");
    }
    const tag = frame[0];
    const body = frame.subarray(1);

    if (tag === TAG_CONTROL) {
      let msg;
      try {
        msg = JSON.parse(decoder.decode(body));
      } catch {
        throw codedError("protocol_error", "malformed control message");
      }
      if (!msg || typeof msg !== "object" || msg.v !== 1) {
        throw codedError("protocol_error", "unsupported protocol version");
      }
      if (msg.op === "error") {
        const code = typeof msg.code === "string" && msg.code ? msg.code : "protocol_error";
        throw codedError(code, "hub refused share request");
      }
      if (msg.op === "not_modified") {
        if (meta || !ifNoneMatchSha256) {
          throw codedError("protocol_error", "unexpected not_modified");
        }
        return { kind: "not_modified", version: msg.version, sha256: msg.sha256 };
      }
      if (msg.op === "meta") {
        if (meta) {
          throw codedError("protocol_error", "duplicate metadata frame");
        }
        meta = validateMeta(msg);
        assembled = new Uint8Array(meta.size_bytes);
        if (typeof onProgress === "function") {
          onProgress(`Downloading ${formatBytes(meta.size_bytes)}...`);
        }
        continue;
      }
      throw codedError("protocol_error", "unknown control operation");
    }

    if (tag === TAG_CHUNK) {
      if (!meta || !assembled) {
        throw codedError("protocol_error", "chunk arrived before metadata");
      }
      if (body.length < 4) {
        throw codedError("protocol_error", "truncated chunk header");
      }
      const view = new DataView(body.buffer, body.byteOffset, 4);
      const seq = view.getUint32(0, false);
      if (seq !== expectedSeq || receivedChunks >= meta.chunks) {
        throw codedError("protocol_error", "out-of-order or extra chunk");
      }
      const chunk = body.subarray(4);
      if (receivedBytes + chunk.length > meta.size_bytes) {
        throw codedError("protocol_error", "chunk exceeded declared size");
      }
      assembled.set(chunk, receivedBytes);
      receivedBytes += chunk.length;
      receivedChunks += 1;
      expectedSeq += 1;
      if (typeof onProgress === "function") {
        onProgress(`Downloading ${formatBytes(receivedBytes)} of ${formatBytes(meta.size_bytes)}...`);
      }
      continue;
    }

    if (tag === TAG_DONE) {
      if (!meta || !assembled) {
        throw codedError("protocol_error", "done arrived before metadata");
      }
      let msg;
      try {
        msg = JSON.parse(decoder.decode(body));
      } catch {
        throw codedError("protocol_error", "malformed done frame");
      }
      if (!msg || typeof msg !== "object" || msg.v !== 1 || msg.op !== "done") {
        throw codedError("protocol_error", "invalid done frame");
      }
      if (receivedBytes !== meta.size_bytes || receivedChunks !== meta.chunks) {
        throw codedError("integrity_error", "incomplete transfer");
      }
      if (!globalThis.crypto || !globalThis.crypto.subtle) {
        throw codedError(INSECURE_CONTEXT, "Web Crypto unavailable");
      }
      const digest = await globalThis.crypto.subtle.digest("SHA-256", assembled);
      const digestHex = bytesToHex(new Uint8Array(digest));
      if (digestHex !== meta.sha256) {
        throw codedError("integrity_error", "sha256 mismatch");
      }
      return { kind: "artifact", meta, bytes: assembled, sha256: digestHex };
    }

    throw codedError("protocol_error", "unknown frame tag");
  }
}

async function openClientForAudience(parsed) {
  if (parsed.aud === "any") {
    return {
      client: await TendrilWebClient.create(),
      vault: null,
      ephemeralIdentity: true,
    };
  }
  if (parsed.aud === "claim") {
    const entryId = `claim-identity:${parsed.sid}`;
    let vault = null;
    let savedBytes = null;
    try {
      vault = openTendrilVault({ dbName: VAULT_DB_NAME });
      savedBytes = await vault.readBytes(entryId);
    } catch {
      vault = null;
      savedBytes = null;
    }
    let client;
    try {
      client = savedBytes
        ? await TendrilWebClient.create({ identityBytes: savedBytes })
        : await TendrilWebClient.create();
    } finally {
      if (savedBytes) savedBytes.fill(0);
    }
    if (vault && !savedBytes) {
      let exported = null;
      try {
        exported = client.exportIdentityBytes();
        await vault.writeBytes(entryId, exported);
      } catch {
        // Ignore storage write failures so viewing still proceeds.
      } finally {
        if (exported) exported.fill(0);
      }
    }
    return {
      client,
      vault,
      ephemeralIdentity: false,
    };
  }
  throw codedError("unsupported_audience", "unsupported audience");
}

function init() {
  const themeStore = createThemeStore();
  const storedTheme = themeStore.read();
  let theme = storedTheme === "light" || storedTheme === "dark" ? storedTheme : preferredTheme();

  // In-memory state only; password and shareUri are never written to storage.
  let shareUri = parseShareFragment();
  let cachedPassword = null;
  let lastSha256 = null;
  let lastCheckMs = 0;
  let inFlight = false;
  let loadSeq = 0;
  let gateSeq = 0;
  let activeAbort = null;
  let currentMeta = null;
  let currentPlaintext = null;
  let pendingLocked = null;
  let currentFrame = null;
  let pendingRenderPayload = null;
  let renderedFrame = false;

  const titleEl = document.getElementById("open-title");
  const versionEl = document.getElementById("open-version");
  const hostEl = document.getElementById("open-host");
  const checkNoteEl = document.getElementById("open-check-note");
  const refreshBtn = document.getElementById("open-refresh");
  const themeBtn = document.getElementById("open-theme");

  const emptyEl = document.getElementById("state-empty");
  const loadingEl = document.getElementById("state-loading");
  const loadingHostEl = document.getElementById("loading-host");
  const loadingStatusEl = document.getElementById("loading-status");
  const loadingCancelBtn = document.getElementById("loading-cancel");

  const gateEl = document.getElementById("state-gate");
  const gateCopyEl = document.getElementById("gate-copy");
  const gateFingerprintEl = document.getElementById("gate-fingerprint");
  const gateNoticeEl = document.getElementById("gate-notice");
  const gateForm = document.getElementById("gate-form");
  const gatePassword = /** @type {HTMLInputElement} */ (document.getElementById("gate-password"));
  const gateShow = /** @type {HTMLInputElement} */ (document.getElementById("gate-show"));
  const gateErrorEl = document.getElementById("gate-error");
  const gateSubmit = /** @type {HTMLButtonElement} */ (document.getElementById("gate-submit"));

  const errorEl = document.getElementById("state-error");
  const errorTitleEl = document.getElementById("error-title");
  const errorMessageEl = document.getElementById("error-message");
  const errorCodeEl = document.getElementById("error-code");
  const errorRetryBtn = document.getElementById("error-retry");

  const stageEl = document.getElementById("state-stage");
  const stageNoticeEl = document.getElementById("stage-notice");
  const frameHostEl = document.getElementById("open-frame-host");

  function showPanel(target) {
    emptyEl.hidden = target !== emptyEl;
    loadingEl.hidden = target !== loadingEl;
    gateEl.hidden = target !== gateEl;
    errorEl.hidden = target !== errorEl;
    stageEl.hidden = target !== stageEl;
  }

  function applyTheme(nextTheme) {
    theme = nextTheme;
    document.documentElement.setAttribute("data-theme", theme);
    if (!themeBtn) return;
    const svgs = themeBtn.querySelectorAll("svg");
    svgs.forEach((svg) => {
      const target = svg.getAttribute("data-theme-icon");
      if (target === theme) svg.setAttribute("hidden", "");
      else svg.removeAttribute("hidden");
    });
    themeBtn.setAttribute(
      "aria-label",
      theme === "dark" ? "Switch to light theme" : "Switch to dark theme"
    );
  }

  function updateHeader(meta, hostName) {
    const title = meta && typeof meta.title === "string" && meta.title ? meta.title : "Shared artifact";
    titleEl.textContent = title;
    document.title = meta ? `${title} - Agent Hub` : "Shared artifact - Agent Hub";

    if (meta && Number.isInteger(meta.version)) {
      versionEl.textContent = meta.live_tracking ? `v${meta.version} · latest` : `v${meta.version}`;
      versionEl.classList.toggle("is-latest", Boolean(meta.live_tracking));
      versionEl.hidden = false;
      refreshBtn.hidden = !meta.live_tracking;
    } else {
      versionEl.textContent = "";
      versionEl.hidden = true;
      refreshBtn.hidden = true;
    }

    if (typeof hostName === "string" && hostName) {
      hostEl.textContent = hostName;
      hostEl.hidden = false;
    }
  }

  function setStageNotice(text) {
    if (!text) {
      stageNoticeEl.textContent = "";
      stageNoticeEl.hidden = true;
      return;
    }
    stageNoticeEl.textContent = text;
    stageNoticeEl.hidden = false;
  }

  function setCheckNote(text) {
    if (!text) {
      checkNoteEl.textContent = "";
      checkNoteEl.hidden = true;
      return;
    }
    checkNoteEl.textContent = text;
    checkNoteEl.hidden = false;
  }

  function showError(code) {
    currentPlaintext = null;
    refreshBtn.hidden = true;
    const key = typeof code === "string" && ERROR_COPY[code] ? code : "fallback";
    const copy =
      ERROR_COPY[key] || {
        title: "Could not open share",
        message: "The connection failed before the artifact could be loaded.",
        retryable: true,
      };
    errorTitleEl.textContent = copy.title;
    errorMessageEl.textContent = copy.message;
    if (typeof code === "string" && code && code !== "fallback") {
      errorCodeEl.textContent = `Code: ${code}`;
      errorCodeEl.hidden = false;
    } else {
      errorCodeEl.textContent = "";
      errorCodeEl.hidden = true;
    }
    errorRetryBtn.hidden = !copy.retryable;
    showPanel(errorEl);
  }

  function destroyFrame() {
    currentFrame = null;
    renderedFrame = false;
    pendingRenderPayload = null;
    frameHostEl.replaceChildren();
  }

  async function renderArtifact(meta, plaintext) {
    currentMeta = meta;
    currentPlaintext = plaintext;
    pendingLocked = null;
    updateHeader(meta);
    setStageNotice("");

    let html = plaintext;
    let mermaidSource = null;
    if (meta.kind === "markdown") {
      const parsedMd = parseMarkdown(plaintext);
      if (parsedMd === null) {
        html = `<pre>${escHtml(plaintext)}</pre>`;
      } else {
        html = renderMermaidPlaceholders(renderCallouts(parsedMd));
        if (html.includes('<pre class="mermaid">')) {
          mermaidSource = await loadMermaidSource();
        }
      }
    }

    // Destroy and recreate frame on every render so prior script state cannot persist.
    destroyFrame();
    pendingRenderPayload = {
      type: "hubRender",
      kind: meta.kind,
      title: typeof meta.title === "string" ? meta.title : "Shared artifact",
      theme,
      html,
      mermaidSource,
    };

    const frame = document.createElement("iframe");
    frame.className = "open-frame";
    frame.setAttribute("sandbox", "allow-scripts");
    frame.setAttribute("title", pendingRenderPayload.title);
    const frameUrl = new URL("./frame.html", import.meta.url);
    frameUrl.searchParams.set("parent", window.location.origin);
    frame.src = frameUrl.href;
    currentFrame = frame;
    frameHostEl.appendChild(frame);
    showPanel(stageEl);
  }

  function updateGateFingerprint(meta, ciphertext) {
    const seq = ++gateSeq;
    const sizeBytes = Number.isInteger(meta.size_bytes) ? meta.size_bytes : encoder.encode(ciphertext).length;
    const sizeLabel = `${formatBytes(sizeBytes)} ciphertext`;
    gateFingerprintEl.textContent = sizeLabel;
    gateFingerprintEl.hidden = false;

    const salt = meta?.envelope?.salt;
    if (typeof salt !== "string" || !salt || !globalThis.crypto?.subtle) {
      return;
    }
    globalThis.crypto.subtle
      .digest("SHA-256", encoder.encode(salt))
      .then((digest) => {
        if (seq !== gateSeq) return;
        const hex = bytesToHex(new Uint8Array(digest));
        gateFingerprintEl.textContent = `sha256 ${hex.slice(0, 4)}..${hex.slice(-4)} \u00b7 ${sizeLabel}`;
      })
      .catch(() => {});
  }

  function showGate(meta, noticeText, ciphertext = "") {
    currentMeta = meta;
    currentPlaintext = null;
    updateHeader(meta);
    destroyFrame();
    gateCopyEl.textContent =
      `Version v${meta.version} is encrypted end to end. Enter its password to decrypt it locally in your browser. Nothing is sent anywhere.`;
    updateGateFingerprint(meta, ciphertext);
    if (noticeText) {
      gateNoticeEl.textContent = noticeText;
      gateNoticeEl.hidden = false;
    } else {
      gateNoticeEl.textContent = "";
      gateNoticeEl.hidden = true;
    }
    gateErrorEl.textContent = "";
    gateErrorEl.hidden = true;
    gatePassword.value = "";
    showPanel(gateEl);
    gatePassword.focus();
  }

  async function tryDecryptAndRender(secret, meta, ciphertext, sha256) {
    const plaintext = await decrypt(secret, meta.envelope, ciphertext);
    cachedPassword = secret;
    lastSha256 = sha256;
    await renderArtifact(meta, plaintext);
  }

  async function handleArtifactPayload(meta, bytes, sha256, isRefresh) {
    const text = decoder.decode(bytes);
    if (!meta.protected) {
      cachedPassword = null;
      lastSha256 = sha256;
      await renderArtifact(meta, text);
      if (isRefresh) setCheckNote(`Updated ${formatCheckTime(lastCheckMs)}`);
      return;
    }

    if (cachedPassword) {
      try {
        await tryDecryptAndRender(cachedPassword, meta, text, sha256);
        if (isRefresh) setCheckNote(`Updated ${formatCheckTime(lastCheckMs)}`);
        return;
      } catch (err) {
        if (err?.code === INSECURE_CONTEXT) {
          showError(INSECURE_CONTEXT);
          return;
        }
        if (err?.code === UNSUPPORTED_ENVELOPE) {
          cachedPassword = null;
          pendingLocked = { meta, ciphertext: text, sha256 };
          showGate(meta, "", text);
          gateErrorEl.textContent =
            "This artifact was encrypted with settings this viewer does not accept. Retyping the password will not open it.";
          gateErrorEl.hidden = false;
          return;
        }
        cachedPassword = null;
        pendingLocked = { meta, ciphertext: text, sha256 };
        showGate(
          meta,
          isRefresh
            ? `Version v${meta.version} could not be opened with the previous password. Enter the new password to unlock.`
            : "",
          text
        );
        return;
      }
    }

    pendingLocked = { meta, ciphertext: text, sha256 };
    showGate(meta, "", text);
  }

  async function loadShare({ isRefresh = false } = {}) {
    if (!shareUri || (isRefresh && inFlight)) return;
    if (!isRefresh && activeAbort) {
      activeAbort.abort();
    }
    const mySeq = ++loadSeq;
    const activeUri = shareUri;
    inFlight = true;
    refreshBtn.disabled = true;
    if (isRefresh) {
      setCheckNote("Checking...");
    } else {
      loadingHostEl.hidden = true;
      loadingStatusEl.textContent = "Preparing encrypted connection...";
      showPanel(loadingEl);
    }

    const abortController = new AbortController();
    activeAbort = abortController;
    let client = null;
    let vault = null;
    let session = null;

    try {
      await initTendril();
      if (mySeq !== loadSeq) return;
      let parsed;
      try {
        parsed = parseShareUri(activeUri);
      } catch {
        destroyFrame();
        showPanel(emptyEl);
        return;
      }

      updateHeader(isRefresh ? currentMeta : null, parsed.host);
      if (!isRefresh) {
        loadingHostEl.textContent = parsed.host ? `Host: ${parsed.host}` : "";
        loadingHostEl.hidden = !parsed.host;
        loadingStatusEl.textContent = "Connecting over encrypted share session...";
      }

      const opened = await openClientForAudience(parsed);
      client = opened.client;
      vault = opened.vault;
      if (mySeq !== loadSeq) return;

      session = await client.connectShare(activeUri, {
        timeoutMs: CONNECT_TIMEOUT_MS,
        ephemeralIdentity: opened.ephemeralIdentity,
        allowInsecureWs: isLoopbackHost(window.location.hostname),
        signal: abortController.signal,
      });
      if (mySeq !== loadSeq) return;

      if (!isRefresh) {
        loadingStatusEl.textContent = "Connected. Fetching artifact...";
      }

      const outcome = await fetchArtifactOverSession(
        session,
        isRefresh ? (pendingLocked?.sha256 ?? lastSha256) : null,
        (statusText) => {
          if (!isRefresh && mySeq === loadSeq) loadingStatusEl.textContent = statusText;
        },
        abortController.signal
      );
      if (mySeq !== loadSeq) return;

      lastCheckMs = Date.now();
      if (outcome.kind === "not_modified") {
        setStageNotice("");
        setCheckNote(`Up to date (${formatCheckTime(lastCheckMs)})`);
        return;
      }

      await handleArtifactPayload(outcome.meta, outcome.bytes, outcome.sha256, isRefresh);
    } catch (err) {
      if (mySeq !== loadSeq) return;
      if (abortController.signal.aborted || err?.code === "aborted") {
        if (!isRefresh) {
          showError("timeout");
          errorTitleEl.textContent = "Connection cancelled";
          errorMessageEl.textContent = "The connection was cancelled before the artifact finished loading.";
          errorCodeEl.hidden = true;
          errorRetryBtn.hidden = false;
        }
        return;
      }
      const code = typeof err?.code === "string" ? err.code : "";
      if (code === "invalid_share_uri") {
        destroyFrame();
        showPanel(emptyEl);
        return;
      }
      if (isRefresh && currentMeta && !FATAL_REFRESH_CODES.has(code)) {
        const copy = ERROR_COPY[code];
        setStageNotice(
          copy
            ? `Could not check for updates: ${copy.message}`
            : "Could not check for updates. Showing the last loaded version."
        );
        setCheckNote("Check failed");
        return;
      }
      destroyFrame();
      showError(code || "fallback");
    } finally {
      if (session) {
        try {
          await session.close(1000);
        } catch {}
      }
      if (client) {
        try {
          client.free();
        } catch {}
      }
      if (vault) {
        try {
          await vault.close();
        } catch {}
      }
      if (mySeq === loadSeq) {
        activeAbort = null;
        inFlight = false;
        refreshBtn.disabled = false;
      }
    }
  }

  window.addEventListener("message", (ev) => {
    if (!currentFrame || ev.source !== currentFrame.contentWindow) return;
    if (!ev.data || typeof ev.data !== "object") return;
    if (ev.data.type === "hubFrameReady") {
      if (!renderedFrame && pendingRenderPayload && currentFrame.contentWindow) {
        renderedFrame = true;
        // Opaque-origin sandboxed frame requires "*" targetOrigin; payload holds no secrets.
        currentFrame.contentWindow.postMessage(pendingRenderPayload, "*");
      }
      return;
    }
    if (ev.data.type === "hubFrameHeight") {
      const h = ev.data.height;
      if (typeof h !== "number" || !Number.isFinite(h)) return;
      const clamped = Math.min(Math.max(Math.round(h), MIN_FRAME_HEIGHT), MAX_FRAME_HEIGHT);
      currentFrame.style.height = `${clamped}px`;
    }
  });

  if (themeBtn) {
    themeBtn.addEventListener("click", () => {
      const next = theme === "dark" ? "light" : "dark";
      themeStore.write(next);
      applyTheme(next);
      if (currentMeta && currentPlaintext !== null && !stageEl.hidden) {
        void renderArtifact(currentMeta, currentPlaintext);
      }
    });
  }

  if (refreshBtn) {
    refreshBtn.addEventListener("click", () => {
      void loadShare({ isRefresh: true });
    });
  }

  if (loadingCancelBtn) {
    loadingCancelBtn.addEventListener("click", () => {
      activeAbort?.abort();
    });
  }

  if (errorRetryBtn) {
    errorRetryBtn.addEventListener("click", () => {
      void loadShare({ isRefresh: false });
    });
  }

  if (gateShow && gatePassword) {
    gateShow.addEventListener("change", () => {
      gatePassword.type = gateShow.checked ? "text" : "password";
    });
  }

  if (gatePassword) {
    gatePassword.addEventListener("input", () => {
      gateErrorEl.textContent = "";
      gateErrorEl.hidden = true;
    });
  }

  if (gateForm) {
    gateForm.addEventListener("submit", async (ev) => {
      ev.preventDefault();
      if (!pendingLocked) return;
      const secret = gatePassword.value;
      if (!secret) {
        gateErrorEl.textContent = "Enter the password to unlock this artifact.";
        gateErrorEl.hidden = false;
        gatePassword.focus();
        return;
      }
      gateSubmit.disabled = true;
      gateErrorEl.textContent = "";
      gateErrorEl.hidden = true;
      try {
        await tryDecryptAndRender(secret, pendingLocked.meta, pendingLocked.ciphertext, pendingLocked.sha256);
        gatePassword.value = "";
        gatePassword.blur();
      } catch (err) {
        if (err?.code === INSECURE_CONTEXT) {
          gateErrorEl.textContent =
            "Web Crypto is unavailable in this browser context. Open this viewer over HTTPS or localhost.";
        } else if (err?.code === UNSUPPORTED_ENVELOPE) {
          gateErrorEl.textContent =
            "This artifact was encrypted with settings this viewer does not accept. Retyping the password will not open it.";
        } else {
          gateErrorEl.textContent = "Wrong password. Nothing was sent anywhere.";
          gatePassword.value = "";
          gatePassword.focus();
        }
        gateErrorEl.hidden = false;
      } finally {
        gateSubmit.disabled = false;
      }
    });
  }

  document.addEventListener("visibilitychange", () => {
    if (
      document.visibilityState === "visible" &&
      !stageEl.hidden &&
      currentMeta?.live_tracking === true &&
      !inFlight &&
      Date.now() - lastCheckMs >= VISIBILITY_COOLDOWN_MS
    ) {
      void loadShare({ isRefresh: true });
    }
  });

  window.addEventListener("hashchange", () => {
    loadSeq += 1;
    gateSeq += 1;
    activeAbort?.abort();
    activeAbort = null;
    inFlight = false;
    refreshBtn.disabled = false;
    shareUri = parseShareFragment();
    cachedPassword = null;
    lastSha256 = null;
    lastCheckMs = 0;
    currentMeta = null;
    currentPlaintext = null;
    pendingLocked = null;
    destroyFrame();
    setStageNotice("");
    setCheckNote("");
    updateHeader(null, "");
    hostEl.textContent = "";
    hostEl.hidden = true;
    gateFingerprintEl.textContent = "";
    gateFingerprintEl.hidden = true;
    if (!shareUri) {
      showPanel(emptyEl);
      return;
    }
    void loadShare({ isRefresh: false });
  });

  applyTheme(theme);

  if (!shareUri) {
    showPanel(emptyEl);
    return;
  }

  void loadShare({ isRefresh: false });
}

if (document.readyState === "loading") {
  document.addEventListener("DOMContentLoaded", init);
} else {
  init();
}
