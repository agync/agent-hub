// The one control a reply or a comment is written in. Every screen that takes
// words from the reader builds this and nothing else: a question's card and the
// row it answers, an artifact's comments and their replies, and a wiki page's
// comments.
//
// It is multi-line, it keeps what was typed when the send fails, and it says
// why in the component rather than in a modal the reader has to dismiss before
// they can see their own words again. Screens build one, put it where the
// words belong, and hand it the call that sends.

import { answerOptions, esc, recMark } from "./dom.mjs";
import { glyphSvg } from "./glyphs.mjs";

let sequence = 0;

// The field grows a line at a time to this many lines and then scrolls, so a
// long answer stays in view without pushing the send control off a phone's
// screen above its keyboard.
export const MAX_LINES = 8;

// One keyboard rule everywhere. Enter is a line break, as it is in any other
// multi-line field and on a phone's own keyboard, and the platform's command
// key with Enter sends. A reply is a message in a mailbox, not a chat line, so
// the rule a reader learns on one composer holds on all of them.
const APPLE = /Mac|iPhone|iPad/.test(globalThis.navigator?.platform || "");
export const SEND_KEYS = APPLE ? "Cmd+Enter" : "Ctrl+Enter";
const TOUCH = () => Boolean(globalThis.matchMedia?.("(pointer: coarse)").matches);

// label: the field's accessible name, for a reader who cannot see what it sits
// under. placeholder: the resting line, which reads as the other way to answer
// when there are quick answers above it. action: the send control's name.
// empty: why the send control does nothing yet, shown while the field is
// blank. options: the answers the asker suggested, each sent as the body when
// pressed. numbered: whether each suggested answer answers to its number key,
// which a screen that owns the whole keyboard turns on. maxLength: the hub's own limit, when it has one. limit: a
// limit the hub refuses past rather than one the field cuts at, counted from
// nine tenths of it as the decision note's is. optional: the words are not
// required, so a blank field sends and the send control is never dimmed; the
// caller's `send` is handed an empty body. send: what to call with the body; it
// rejects with the message the reader needs to see.
export function composer({
  label,
  options = [],
  placeholder = options.length ? "Or type a reply" : "Write a reply",
  action = "Send",
  empty = "Write a reply to send it.",
  numbered = false,
  maxLength = 0,
  limit = 0,
  optional = false,
  send,
}) {
  sequence += 1;
  const hintId = `composer-hint-${sequence}`;
  const errorId = `composer-error-${sequence}`;
  const countId = `composer-count-${sequence}`;

  const form = document.createElement("form");
  form.className = "composer";
  form.noValidate = true;

  const field = document.createElement("textarea");
  field.className = "composer-field";
  field.name = "body";
  field.rows = 1;
  field.placeholder = placeholder;
  if (maxLength) field.maxLength = maxLength;
  field.setAttribute("aria-label", label);
  field.setAttribute("aria-describedby", limit ? `${hintId} ${countId} ${errorId}` : `${hintId} ${errorId}`);

  const button = document.createElement("button");
  button.type = "submit";
  button.className = "composer-send";
  button.setAttribute("aria-label", action);
  button.setAttribute("aria-describedby", hintId);
  button.setAttribute("aria-keyshortcuts", APPLE ? "Meta+Enter" : "Control+Enter");
  button.innerHTML = glyphSvg("send", { size: 18, strokeWidth: 1.8 });

  // Why the send control is dimmed, and once there is something to send, the
  // key that sends it. One line that is always there, so the field does not
  // move when it changes.
  const hint = document.createElement("p");
  hint.className = "composer-hint";
  hint.id = hintId;

  // How long the words are against the hub's limit, in its own measure:
  // characters of the trimmed text. It describes the field; crossing the
  // limit is said once, on the alert line, rather than at every key.
  const count = document.createElement("p");
  count.className = "composer-count";
  count.id = countId;
  count.hidden = true;

  const error = document.createElement("p");
  error.className = "composer-error";
  error.id = errorId;
  error.setAttribute("role", "alert");
  error.hidden = true;

  const row = document.createElement("div");
  row.className = "composer-row";
  row.append(field, button);

  // A suggested answer is sent as it reads, through the same send as a typed
  // one, so it is refused, retried and reported the same way.
  /** @type {HTMLButtonElement[]} */
  const extras = [];
  const picks = answerOptions({ options }).map((option, at) => {
    const pick = document.createElement("button");
    pick.type = "button";
    pick.className = "composer-option";
    pick.innerHTML = `<span class="composer-option-label">${esc(option.label)}</span>${option.recommended ? recMark() : ""}`;
    pick.classList.toggle("is-pick", option.recommended);
    // The key is named on the button and hidden from assistive technology, so
    // the button is named by the answer alone.
    if (numbered && at < 9) {
      pick.dataset.screenKey = String(at + 1);
      const key = document.createElement("kbd");
      key.setAttribute("aria-hidden", "true");
      key.textContent = String(at + 1);
      pick.append(key);
    }
    pick.addEventListener("click", () => submit(option.value, pick));
    return pick;
  });
  if (picks.length) {
    const group = document.createElement("div");
    group.className = "composer-options";
    group.setAttribute("role", "group");
    group.setAttribute("aria-label", "Quick answers");
    group.append(...picks);
    // Under a coarse pointer the answers are one list and its last row is the
    // field below, so the way to answer in words is as plain as the answers.
    const own = document.createElement("button");
    own.type = "button";
    own.className = "composer-option composer-own";
    own.textContent = "Reply in my own words";
    own.addEventListener("click", () => field.focus());
    group.append(own);
    extras.push(own);
    form.append(group);
  }
  form.append(row, hint);
  if (limit) form.append(count);
  form.append(error);

  // The field's height is its row count, so the stylesheet owns every length
  // and the script only counts lines. Counted from one row: counting from the
  // current height only ever grows, and deleting a paragraph would leave the
  // field the size the paragraph made it.
  function fit() {
    field.rows = 1;
    const style = getComputedStyle(field);
    const line = parseFloat(style.lineHeight);
    if (!line) return;
    const padding = parseFloat(style.paddingTop) + parseFloat(style.paddingBottom);
    const lines = Math.round((field.scrollHeight - padding) / line);
    field.rows = Math.max(1, Math.min(MAX_LINES, lines));
  }

  let wasOver = false;

  function sync() {
    const blank = !field.value.trim();
    const held = blank && !optional;
    button.setAttribute("aria-disabled", String(held));
    hint.dataset.state = held ? "empty" : "keys";
    // A touch keyboard has no key to name, so under a coarse pointer the line
    // stays, empty, and the send control is described by nothing.
    const keys = TOUCH() ? "" : `${SEND_KEYS} to ${action.toLowerCase()}`;
    hint.textContent = held ? empty : keys;
    if (limit) {
      const length = [...field.value.trim()].length;
      count.hidden = length < limit * 0.9;
      count.textContent = `${length} of ${limit} characters${length > limit ? `, ${length - limit} over the limit` : ""}`;
      const over = length > limit;
      if (over !== wasOver) {
        wasOver = over;
        error.hidden = !over;
        error.textContent = over ? `Over the ${limit} character limit.` : "";
      }
    }
    fit();
  }

  /** @param {HTMLElement} [target] */
  function fail(message, target = field) {
    error.hidden = false;
    error.textContent = message;
    target.focus();
  }

  // The one send on its way. A question is answered once, so nothing else is
  // sent until the hub has said yes or no to it. The field is held read-only
  // rather than disabled, so it keeps focus and a phone keeps its keyboard up.
  let sending = false;

  function busy(state) {
    sending = state;
    field.readOnly = state;
    button.disabled = state;
    for (const pick of [...picks, ...extras]) pick.disabled = state;
    form.setAttribute("aria-busy", String(state));
  }

  /** @param {HTMLElement} [from] */
  async function submit(body, from = field) {
    if (sending) return;
    error.hidden = true;
    error.textContent = "";
    busy(true);
    try {
      await send(body);
    } catch (problem) {
      // What was typed stays in the field: it is the reader's, and the send is
      // the only thing that failed.
      busy(false);
      fail(`Nothing was sent: ${problem.message}`, from);
      return;
    }
    busy(false);
    field.value = "";
    sync();
    // A composer that outlives its send, under a list that stays open, keeps
    // the reader where they were writing.
    if (form.isConnected) field.focus();
  }

  field.addEventListener("input", sync);

  field.addEventListener("keydown", (event) => {
    if (event.key !== "Enter" || event.isComposing) return;
    if (!(event.ctrlKey || event.metaKey)) return;
    event.preventDefault();
    form.requestSubmit();
  });

  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    if (sending) return;
    const body = field.value.trim();
    // An empty send is not an error: the line under the field already says
    // what is missing, so the press only puts the reader where to write it.
    if (!body && !optional) {
      field.focus();
      return;
    }
    await submit(body);
  });

  sync();
  // A field can be counted only once it is laid out; until then it is one row.
  globalThis.requestAnimationFrame?.(fit);

  return { element: form, field, focus: () => field.focus() };
}
