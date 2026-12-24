## FILE: C:\Users\kadhi\OneDrive\Desktop\eye control\index.html

``html
<!DOCTYPE html>
<!--
  ============================================================================
  EYE CONTROL TEST — Eyebrow, Pucker, and Gaze
  Single file, runs entirely in the browser. No build tools, no backend, no key.

  RUN INSTRUCTIONS
  ----------------
    1. Open a terminal in this folder:
         python -m http.server 8080
    2. Open http://localhost:8080/index.html in Chrome or Edge.

  KEYS:  S / R = Short-form,  L = Long-form,  A = toggle AD ON SCREEN

  SMART CALIBRATION (7.5s, 5 separate steps):
    Neutral, eyebrow lift, pucker, look right, look left.
    -> Auto-saves baseline and sets thresholds below your minimal gesture.
    -> Anything at or above that minimal gesture triggers (no max ceiling).
  ============================================================================
-->
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>Eye Control Test — Eyebrow, Pucker, and Gaze</title>
<style>
  :root{
    --bg:#0b0f14; --panel:#141b24; --panel2:#1c2531; --line:#2b3644;
    --fg:#e6edf5; --muted:#8b98a9; --accent:#4ea1ff;
    --ok:#3ddc97; --warn:#ffb454; --bad:#ff6b6b;
  }
  *{box-sizing:border-box}
  html,body{margin:0;padding:0;background:var(--bg);color:var(--fg);
    font-family:ui-sans-serif,system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;font-size:14px;}
  body{padding:14px 16px 32px;max-width:1080px;margin:0 auto;}

  h1{font-size:17px;margin:0}
  h2{font-size:11px;text-transform:uppercase;letter-spacing:.12em;color:var(--muted);margin:0 0 8px}

  .topbar{display:flex;flex-wrap:wrap;gap:10px;align-items:center;justify-content:space-between;margin-bottom:12px}
  .pill{background:var(--panel2);border:1px solid var(--line);border-radius:999px;
        padding:4px 10px;font-family:ui-monospace,Menlo,Consolas,monospace;font-size:11px;color:var(--muted)}
  .pill.ok{color:var(--ok);border-color:#1e4d3a}
  .pill.bad{color:var(--bad);border-color:#5a2626}
  .pill.warn{color:var(--warn);border-color:#5a4520}

  .banner{background:#3a1414;border:1px solid #6b2323;color:#ffb3b3;
          padding:10px 12px;border-radius:8px;margin-bottom:12px;font-size:12px;white-space:pre-wrap}
  .banner.info{background:#102a43;border-color:#1f4e79;color:#bcd9f5}

  .mode-row{display:flex;gap:8px;flex-wrap:wrap;margin-bottom:12px;align-items:center}
  button{background:var(--panel2);border:1px solid var(--line);color:var(--fg);
         border-radius:8px;padding:8px 14px;font-size:13px;cursor:pointer;font-weight:500}
  button:hover{border-color:#415066}
  button.active{background:#123a5c;border-color:var(--accent);color:#d6ebff}
  button.ad-on{background:#4a2b0a;border-color:var(--warn);color:#ffd8a3}
  button.primary{background:#144a3a;border-color:var(--ok);color:#c8f7e3}
  button:disabled{opacity:.5;cursor:default}

  .decision-box{
    background:#ffffff; color:#111827; border-radius:12px; padding:12px 16px;
    margin-bottom:12px; box-shadow:0 4px 16px rgba(0,0,0,.35);
  }
  .decision-box .line1{font-size:12px;color:#4b5563;font-family:ui-monospace,Menlo,Consolas,monospace}
  .decision-box .line2{font-size:18px;font-weight:700;margin-top:4px}
  .decision-box .line3{font-size:12px;color:#6b7280;margin-top:4px}

  .stage-wrap{display:flex;justify-content:center;margin-bottom:12px}
  .stage{
    position:relative; width:100%; max-width:640px; aspect-ratio:4/3;
    background:#000; border-radius:12px; overflow:hidden; border:1px solid var(--line);
  }
  .stage video{
    width:100%; height:100%; object-fit:cover; display:block;
    transform:scaleX(-1); /* mirror preview only — logic is not mirrored */
  }

  .feature-badge{
    position:absolute; padding:6px 14px; border-radius:999px;
    background:rgba(0,0,0,.55); border:1px solid rgba(255,255,255,.25);
    color:#fff; font-size:12px; font-weight:700; letter-spacing:.04em;
    pointer-events:none; transition:all .12s ease;
  }
  .feature-badge.on{
    background:rgba(61,220,151,.88); border-color:var(--ok);
    color:#052e1e; box-shadow:0 0 16px rgba(61,220,151,.85);
  }
  #browBadge{top:14px; left:14px}
  #puckerBadge{top:14px; right:14px}
  #gazeRightBadge{bottom:58px; left:14px}
  #gazeLeftBadge{bottom:58px; right:14px}
  .feature-badge.small{padding:4px 9px;font-size:10px}
  #multiBadge{
    bottom:14px; left:50%; transform:translateX(-50%);
    background:rgba(0,0,0,.55); border:1px solid rgba(255,255,255,.2);
    color:rgba(255,255,255,.75);
  }
  #multiBadge.on{
    background:rgba(78,161,255,.9); border-color:var(--accent);
    color:#04192f; box-shadow:0 0 16px rgba(78,161,255,.85);
  }
  .calib-overlay{
    position:absolute; inset:0; background:rgba(0,0,0,.68);
    display:flex; flex-direction:column; align-items:center; justify-content:center;
    color:#fff; font-size:17px; font-weight:700; gap:8px; pointer-events:none; text-align:center; padding:20px;
  }
  .calib-overlay small{font-size:13px;font-weight:500;color:#cbd5e1}

  .legend{display:flex;gap:14px;flex-wrap:wrap;justify-content:center;
          font-size:12px;color:var(--muted);margin-bottom:16px}

  .grid2{display:grid;grid-template-columns:1fr 1fr;gap:14px;margin-top:16px}
  @media (max-width:800px){ .grid2{grid-template-columns:1fr} }
  .card{background:var(--panel);border:1px solid var(--line);border-radius:10px;padding:12px}
  .setting{display:grid;grid-template-columns:190px 1fr 68px;gap:8px;align-items:center;margin-bottom:8px}
  .setting label{color:var(--muted);font-size:12px}
  input[type=range]{width:100%;accent-color:var(--accent)}
  input[type=number],input[type=text],select{
    background:#0b1017;border:1px solid var(--line);color:var(--fg);border-radius:6px;
    padding:4px 6px;font-family:ui-monospace,Menlo,Consolas,monospace;font-size:12px;width:100%}
  .toggle{display:flex;align-items:center;gap:8px;margin-bottom:8px;font-size:13px}
  .toggle input{width:auto}
  .gesture-settings{display:grid;grid-template-columns:1fr 1fr;gap:10px;margin:12px 0}
  .gesture-settings strong{display:block;color:var(--fg);font-size:12px;margin-bottom:6px}
  @media (max-width:520px){.gesture-settings{grid-template-columns:1fr}}
  table{width:100%;border-collapse:collapse;font-size:12px}
  th,td{text-align:left;padding:4px 6px;border-bottom:1px solid #1e2632}
  th{color:var(--muted);font-weight:500;font-size:11px;text-transform:uppercase;letter-spacing:.08em}
  #log{list-style:none;margin:0;padding:0;max-height:260px;overflow:auto;
       font-family:ui-monospace,Menlo,Consolas,monospace;font-size:12px}
  #log li{padding:4px 0;border-bottom:1px solid #1a212b;display:flex;gap:8px;flex-wrap:wrap}
  .ts{color:var(--muted)}
  .logstatus{color:var(--muted)}
  .logstatus.ok{color:var(--ok)}
  .logstatus.bad{color:var(--bad)}
  .btnrow{display:flex;gap:8px;flex-wrap:wrap;margin-bottom:8px}
  .hint{color:var(--muted);font-size:11px;margin-top:8px}

  .hidden{display:none !important}
</style>
</head>
<body>

<div id="banner" class="banner hidden"></div>

<header class="topbar">
  <h1>Eye Control Test — Eyebrow · Pucker · Gaze</h1>
  <div style="display:flex;gap:6px;flex-wrap:wrap">
    <span class="pill" id="camPill">camera: starting…</span>
    <span class="pill" id="modelPill">model: starting…</span>
    <span class="pill" id="fpsPill">FPS: —</span>
  </div>
</header>

<div class="mode-row">
  <button id="shortBtn" class="active">S · Short-form</button>
  <button id="longBtn">L · Long-form</button>
  <button id="adBtn">A · AD ON SCREEN: OFF</button>
  <button id="calibBtn" class="primary">Smart Calibrate (7.5s · 5 steps)</button>
  <button id="saveDefaultBtn">Save Current as Defaults</button>
</div>

<section class="decision-box" id="decisionBox">
  <div class="line1" id="decMeta">MODE: SHORT-FORM · AD: OFF</div>
  <div class="line2" id="decMain">DECISION: WAITING</div>
  <div class="line3" id="decTriggers">Active: none</div>
</section>

<div class="stage-wrap">
  <div class="stage" id="stage">
    <video id="video" autoplay playsinline muted></video>
    <div class="feature-badge" id="browBadge">EYEBROW</div>
    <div class="feature-badge" id="puckerBadge">PUCKER</div>
    <div class="feature-badge small" id="gazeRightBadge">G-R</div>
    <div class="feature-badge small" id="gazeLeftBadge">G-L</div>
    <div class="feature-badge" id="multiBadge">MULTI</div>
    <div class="calib-overlay hidden" id="calibOverlay"></div>
  </div>
</div>

<div class="legend">
  <span><b>Short-form:</b> Eyebrow/Gaze Right → swipe up · Pucker/Gaze Left → swipe down</span>
  <span><b>Long-form:</b> xN → ±N×10s</span>
  <span><b>AD:</b> → Skip</span>
</div>

<div class="grid2">
  <section class="card">
    <h2>Settings &amp; Server</h2>
    <div id="settingsBox"></div>

    <div style="height:1px;background:var(--line);margin:10px 0"></div>

    <div class="gesture-settings">
      <div>
        <strong>Forward (NEXT / +10s)</strong>
        <label class="toggle"><input type="checkbox" id="forwardBrow"> Eyebrow Up</label>
        <label class="toggle"><input type="checkbox" id="forwardGazeRight"> Gaze Right</label>
      </div>
      <div>
        <strong>Backward (BACK / -10s)</strong>
        <label class="toggle"><input type="checkbox" id="backwardPucker"> Mouth Pucker</label>
        <label class="toggle"><input type="checkbox" id="backwardGazeLeft"> Gaze Left</label>
      </div>
    </div>

    <label class="toggle"><input type="checkbox" id="sendEnabled"> Send commands to server (off by default)</label>
    <div class="setting">
      <label for="serverBase">Server URL base</label>
      <input type="text" id="serverBase" style="grid-column:2 / span 2;">
    </div>
    <div class="hint">Paths: <code>/next</code>, <code>/back</code>, <code>/skip</code>,
      <code>/seek?amount=10</code> and multi-step amounts — sent with
      <code>fetch(..., {mode:"no-cors"})</code>.</div>
  </section>

  <section class="card">
    <h2>Event Log</h2>
    <ol id="log"></ol>
  </section>
</div>

<script type="module">
const LIB_CANDIDATES = [
  "https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@0.10.14",
  "https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@0.10"
];
const MODEL_URL =
  "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task";

let FaceLandmarker = null;
let FilesetResolver = null;

async function loadLib() {
  let lastErr = null;
  for (const base of LIB_CANDIDATES) {
    try {
      const mod = await import(base);
      return { mod, base };
    } catch (e) { lastErr = e; }
  }
  throw new Error("Could not load MediaPipe Tasks Vision: " + (lastErr?.message || ""));
}

/* ---------------- Settings (keep the v7 key to preserve saved brow tuning) ---------------- */
const LS_KEY = "eyeControlTest.v7.browSmile";
const LS_DEFAULTS_KEY = "eyeControlTest.v7.userDefaults";

const BASE_DEFAULTS = {
  browThreshold: 0.55,
  puckerThreshold: 0.55,
  gazeThreshold: 0.55,
  gazeRightThreshold: 0.55,
  gazeLeftThreshold: 0.55,
  browMinHoldMs: 65,
  browMaxHoldMs: 1000,
  multiWindowMs: 900,
  puckerHoldMs: 140,
  puckerMinHoldMs: 120,
  gazeHoldMs: 550,
  cooldownMs: 610,
  sendEnabled: false,
  serverBase: "http://192.168.1.5:8080",
  contentMode: "short",     // "short" | "long"
  adMode: false,
  autoTuneOnCalib: true,
  forwardGestures: { brow: true, gazeRight: true },
  backwardGestures: { pucker: true, gazeLeft: true },
  baseline: { brow: 0, pucker: 0, gazeRight: 0, gazeLeft: 0 }
};

function getMergedDefaults() {
  const d = JSON.parse(JSON.stringify(BASE_DEFAULTS));
  try {
    const raw = localStorage.getItem(LS_DEFAULTS_KEY);
    if (raw) {
      const saved = JSON.parse(raw);
      for (const k of Object.keys(BASE_DEFAULTS)) {
        if (k === "forwardGestures" || k === "backwardGestures" || k === "baseline") continue;
        if (saved[k] !== undefined) d[k] = saved[k];
      }
      if (saved.forwardGestures) {
        d.forwardGestures = Object.assign({}, BASE_DEFAULTS.forwardGestures, saved.forwardGestures);
      }
      if (saved.backwardGestures) {
        d.backwardGestures = Object.assign({}, BASE_DEFAULTS.backwardGestures, saved.backwardGestures);
      }
      if (saved.gazeThreshold !== undefined) {
        if (saved.gazeRightThreshold === undefined) d.gazeRightThreshold = saved.gazeThreshold;
        if (saved.gazeLeftThreshold === undefined) d.gazeLeftThreshold = saved.gazeThreshold;
      }
    }
  } catch (e) {}
  return d;
}

function loadSettings() {
  const s = getMergedDefaults();
  try {
    const raw = localStorage.getItem(LS_KEY);
    if (raw) {
      const p = JSON.parse(raw);
      for (const k of Object.keys(BASE_DEFAULTS)) {
        if (k === "forwardGestures" || k === "backwardGestures" || k === "baseline") continue;
        if (p[k] !== undefined) s[k] = p[k];
      }
      if (p.forwardGestures) {
        s.forwardGestures = Object.assign({}, s.forwardGestures, p.forwardGestures);
      }
      if (p.backwardGestures) {
        s.backwardGestures = Object.assign({}, s.backwardGestures, p.backwardGestures);
      }
      if (p.baseline) s.baseline = Object.assign({}, BASE_DEFAULTS.baseline, p.baseline);
      if (p.gazeThreshold !== undefined) {
        if (p.gazeRightThreshold === undefined) s.gazeRightThreshold = p.gazeThreshold;
        if (p.gazeLeftThreshold === undefined) s.gazeLeftThreshold = p.gazeThreshold;
      }
      if (p.serverBase === "http://localhost:8000") {
        s.serverBase = BASE_DEFAULTS.serverBase;
      }
    }
  } catch (e) { console.warn("settings load failed", e); }
  return s;
}
let S = loadSettings();
function save() { try { localStorage.setItem(LS_KEY, JSON.stringify(S)); } catch (e) {} }

/* ---------------- Helpers ---------------- */
const $ = (id) => document.getElementById(id);
const clamp01 = v => v < 0 ? 0 : (v > 1 ? 1 : v);
const clamp = (v, a, b) => v < a ? a : (v > b ? b : v);
const DIRECTION_RELEASE_DEBOUNCE_MS = 120;

function banner(msg, info = false){
  const b = $("banner");
  b.textContent = msg;
  b.className = "banner" + (info ? " info" : "");
  b.classList.remove("hidden");
}
function setCamStatus(t, cls){ $("camPill").textContent = "camera: " + t; $("camPill").className = "pill " + (cls||""); }
function setModelStatus(t, cls){ $("modelPill").textContent = "model: " + t; $("modelPill").className = "pill " + (cls||""); }

/* ---------------- Runtime ---------------- */
const RT = {
  lastVideoTime: -1,
  lastDomUpdate: -Infinity,
  pendingFaceUI: null,
  pendingDecisionBox: false,
  pendingActiveLabels: [],
  lastDecisionText: null,
  pendingCalibText: null,
  pendingFpsText: null,
  fpsFrames: 0, fpsLast: performance.now(), fps: 0,
  calibRunning: false,
  calibStart: 0,
  calibEnd: 0,
  calibPhase: 1,
  calibN: 0,
  calibSum: { brow: 0, pucker: 0, gazeRight: 0, gazeLeft: 0 },
  calibMax: { brow: 0, pucker: 0, gazeRight: 0, gazeLeft: 0 },
  calibPeak: { brow: 0, pucker: 0, gazeRight: 0, gazeLeft: 0 },
  detectErrorShown: false,
  forwardLatched: false,
  forwardReleaseStarted: null,
  lastForwardTime: -1e9,
  forwardBurstCount: 0,
  backwardLatched: false,
  backwardReleaseStarted: null,
  lastBackwardTime: -1e9,
  backwardBurstCount: 0,
  multiFlashUntil: 0
};

const browState = { state: "idle", start: 0, active: false };
const puckerState = { active: false, start: 0, fired: false };
const gazeRightState = { state: "idle", start: 0, fired: false };
const gazeLeftState = { state: "idle", start: 0, fired: false };

const video = $("video");
const logEl = $("log");

/* ---------------- Logging ---------------- */
function addLog(text, cmd, note) {
  const li = document.createElement("li");
  const ts = document.createElement("span");
  ts.className = "ts";
  ts.textContent = new Date().toLocaleTimeString("en-GB", { hour12: false });
  const ev = document.createElement("span");
  ev.textContent = text;
  li.append(ts, ev);

  if (note) {
    const n = document.createElement("span");
    n.className = "logstatus";
    n.textContent = note;
    li.append(n);
  }

  if (cmd && cmd !== "NONE") {
    if (S.sendEnabled) {
      const st = document.createElement("span");
      st.className = "logstatus";
      st.textContent = "sending…";
      li.append(st);
      const url = S.serverBase.replace(/\/+$/, "") + cmd;
      const controller = new AbortController();
      const timeoutId = setTimeout(() => controller.abort(), 1500);
      fetch(url, { mode: "no-cors", signal: controller.signal })
        .then(() => {
          clearTimeout(timeoutId);
          st.textContent = "sent";
          st.classList.add("ok");
        })
        .catch((error) => {
          clearTimeout(timeoutId);
          if (error && error.name === "AbortError") {
            st.textContent = "sent (timeout)";
            st.classList.add("ok");
          } else {
            st.textContent = "failed (server not running)";
            st.classList.add("bad");
          }
        });
    } else {
      const st = document.createElement("span");
      st.className = "logstatus";
      st.textContent = "(sending off)";
      li.append(st);
    }
  }
  logEl.prepend(li);
  while (logEl.children.length > 150) logEl.removeChild(logEl.lastChild);
}

function updateDecisionBox(activeLabels, lastDecision) {
  RT.pendingActiveLabels = activeLabels.slice();
  if (lastDecision) RT.lastDecisionText = lastDecision;
  RT.pendingDecisionBox = true;
}

function renderPendingDom(now) {
  if (now - RT.lastDomUpdate < 80) return;
  const faceUI = RT.pendingFaceUI;
  if (
    !faceUI &&
    !RT.pendingDecisionBox &&
    RT.pendingCalibText === null &&
    RT.pendingFpsText === null
  ) return;

  if (faceUI) {
    for (const [id, active] of Object.entries(faceUI)) {
      const badge = $(id);
      if (badge.classList.contains("on") !== active) {
        badge.classList.toggle("on", active);
      }
    }
    RT.pendingFaceUI = null;
  }

  if (RT.pendingDecisionBox) {
    const modeText = "MODE: " +
      (S.contentMode === "short" ? "SHORT-FORM" : "LONG-FORM") +
      " · AD: " + (S.adMode ? "ON" : "OFF");
    const triggerText = "Active: " +
      (RT.pendingActiveLabels.length ? RT.pendingActiveLabels.join(" + ") : "none");
    const meta = $("decMeta");
    const main = $("decMain");
    const triggers = $("decTriggers");
    if (meta.textContent !== modeText) meta.textContent = modeText;
    if (RT.lastDecisionText) {
      const decisionText = "DECISION: " + RT.lastDecisionText;
      if (main.textContent !== decisionText) main.textContent = decisionText;
    }
    if (triggers.textContent !== triggerText) triggers.textContent = triggerText;
    RT.pendingDecisionBox = false;
  }
  if (RT.pendingCalibText !== null) {
    const overlay = $("calibOverlay");
    if (overlay.dataset.lastText !== RT.pendingCalibText) {
      overlay.innerHTML = RT.pendingCalibText;
      overlay.dataset.lastText = RT.pendingCalibText;
    }
    RT.pendingCalibText = null;
  }
  if (RT.pendingFpsText !== null) {
    const fpsPill = $("fpsPill");
    if (fpsPill.textContent !== RT.pendingFpsText) {
      fpsPill.textContent = RT.pendingFpsText;
    }
    RT.pendingFpsText = null;
  }
  RT.lastDomUpdate = now;
}

/* ---------------- Ad skip / cross click ---------------- */
function findSkipOrCrossButton(root = document) {
  const nodes = root.querySelectorAll('button, [role="button"], a, div, span');
  const skipRe = /\b(skip|skip ad|skip ad[s]?|close|close ad|dismiss|cross)\b/i;
  const crossSymbols = ["×", "✕", "✖", "╳"];

  for (const el of nodes) {
    if (!el) continue;
    const rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
    if (rect && (rect.width === 0 || rect.height === 0)) continue;
    if (el.offsetParent === null && getComputedStyle(el).position !== "fixed") continue;

    const text = (el.textContent || "").trim();
    const aria = (el.getAttribute("aria-label") || "").trim();
    const title = (el.getAttribute("title") || "").trim();
    const cls = typeof el.className === "string" ? el.className : "";
    const id = el.id || "";
    const testId = el.getAttribute("data-testid") || "";

    const combined = `${text} ${aria} ${title} ${cls} ${id} ${testId}`;
    const isCross = crossSymbols.includes(text) || crossSymbols.some(s => text === s);
    const isSkipOrClose = skipRe.test(combined);

    if (isCross || isSkipOrClose) {
      if (rect && rect.width > window.innerWidth * 0.9 && rect.height > window.innerHeight * 0.9) continue;
      return el;
    }
  }
  return null;
}

function clickSkipOrCross() {
  let btn = findSkipOrCrossButton(document);
  if (!btn) {
    const iframes = document.querySelectorAll("iframe");
    for (const frame of iframes) {
      try {
        if (frame.contentDocument) {
          btn = findSkipOrCrossButton(frame.contentDocument);
          if (btn) break;
        }
      } catch (e) {}
    }
  }
  if (btn) {
    try { btn.click(); return true; } catch (e) {}
  }
  return false;
}

/* ---------------- Firing logic ---------------- */
function fireDirection(direction, triggerLabel, now) {
  if (RT.calibRunning) return;
  const isForward = direction === "forward";
  const latchKey = isForward ? "forwardLatched" : "backwardLatched";
  if (RT[latchKey]) return false;
  RT[latchKey] = true;
  RT[isForward ? "forwardReleaseStarted" : "backwardReleaseStarted"] = null;

  const countKey = isForward ? "forwardBurstCount" : "backwardBurstCount";
  const timeKey = isForward ? "lastForwardTime" : "lastBackwardTime";
  const withinWindow = now - RT[timeKey] <= S.multiWindowMs;
  RT[countKey] = withinWindow ? RT[countKey] + 1 : 1;
  RT[timeKey] = now;
  const count = RT[countKey];
  const burstLabel = count > 1
    ? `${triggerLabel.replace(" LIFT", "")} x${count}`
    : triggerLabel;
  if (count > 1) RT.multiFlashUntil = now + 650;

  if (S.adMode) {
    const clicked = clickSkipOrCross();
    const text = clicked
      ? `${burstLabel} (AD) → CLICKED SKIP/CROSS`
      : `${burstLabel} (AD) → SKIP`;
    addLog(text, "/skip");
    updateDecisionBox([burstLabel], text);
  } else if (S.contentMode === "short") {
    const path = isForward ? "/next" : "/back";
    const text = `${burstLabel} → ${isForward ? "NEXT / SWIPE UP" : "BACK / SWIPE DOWN"}`;
    addLog(text, path);
    updateDecisionBox([burstLabel], text);
  } else {
    const amount = (isForward ? 1 : -1) * count * 10;
    const path = `/seek?amount=${amount}`;
    const text = `${burstLabel} → SEEK ${amount > 0 ? "+" : ""}${amount}s`;
    addLog(text, path);
    updateDecisionBox([burstLabel], text);
  }
  return true;
}

function updateDirectionLatch(direction, anyEnabledGestureOn, now) {
  const isForward = direction === "forward";
  const latchKey = isForward ? "forwardLatched" : "backwardLatched";
  const releaseKey = isForward ? "forwardReleaseStarted" : "backwardReleaseStarted";
  if (!RT[latchKey]) return;
  if (anyEnabledGestureOn) {
    RT[releaseKey] = null;
    return;
  }
  if (RT[releaseKey] === null) {
    RT[releaseKey] = now;
  } else if (now - RT[releaseKey] >= DIRECTION_RELEASE_DEBOUNCE_MS) {
    RT[latchKey] = false;
    RT[releaseKey] = null;
  }
}

function resetGestureStates() {
  browState.state = "idle";
  browState.start = 0;
  browState.active = false;
  puckerState.active = false;
  puckerState.start = 0;
  puckerState.fired = false;
  for (const state of [gazeRightState, gazeLeftState]) {
    state.state = "idle";
    state.start = 0;
    state.fired = false;
  }
}

function updateReleaseGesture(state, isOn, minHoldMs, maxHoldMs, direction, label, now) {
  if (state.state === "idle") {
    if (isOn) { state.state = "holding"; state.start = now; }
  } else if (state.state === "holding") {
    if (!isOn) {
      const duration = now - state.start;
      state.state = "idle";
      state.start = 0;
      if (duration >= minHoldMs && duration <= maxHoldMs) {
        fireDirection(direction, label, now);
      }
    } else if (now - state.start > maxHoldMs) {
      state.state = "toolong";
    }
  } else if (!isOn) {
    state.state = "idle";
    state.start = 0;
  }
}

function updateGazeGesture(state, isOn, direction, label, now) {
  if (state.state === "idle") {
    if (isOn) { state.state = "holding"; state.start = now; state.fired = false; }
  } else if (!isOn) {
    state.state = "idle";
    state.start = 0;
    state.fired = false;
  } else if (!state.fired && now - state.start >= S.gazeHoldMs) {
    state.fired = true;
    fireDirection(direction, label, now);
  }
}

/* ---------------- 5-Phase Smart Guided Calibration (7.5s) ---------------- */
const CALIBRATION_PROMPTS = [
  "Keep face neutral<small>Relax eyebrows, lips, and eyes</small>",
  "Raise eyebrows minimally<small>Just enough to trigger</small>",
  "Pucker lips minimally<small>Just enough to trigger</small>",
  "Look right minimally<small>Keep your head centered</small>",
  "Look left minimally<small>Keep your head centered</small>"
];

function startCalibration() {
  if (RT.calibRunning) return;
  RT.calibRunning = true;
  RT.calibStart = performance.now();
  RT.calibEnd = RT.calibStart + 7500;
  RT.calibPhase = 1;
  RT.calibN = 0;
  RT.calibSum = { brow: 0, pucker: 0, gazeRight: 0, gazeLeft: 0 };
  RT.calibMax = { brow: 0, pucker: 0, gazeRight: 0, gazeLeft: 0 };
  RT.calibPeak = { brow: 0, pucker: 0, gazeRight: 0, gazeLeft: 0 };

  $("calibBtn").disabled = true;
  $("calibOverlay").classList.remove("hidden");
  $("calibOverlay").innerHTML = `Step 1/5 · ${CALIBRATION_PROMPTS[0]}`;
  resetGestureStates();
  RT.forwardBurstCount = 0;
  RT.backwardBurstCount = 0;
  RT.lastForwardTime = -1e9;
  RT.lastBackwardTime = -1e9;
  RT.forwardLatched = false;
  RT.backwardLatched = false;
  RT.forwardReleaseStarted = null;
  RT.backwardReleaseStarted = null;
}

function updateCalibOverlay(now) {
  const elapsed = now - RT.calibStart;
  const phase = Math.min(4, Math.floor(elapsed / 1500));
  RT.calibPhase = phase + 1;
  const secondsLeft = Math.max(0, Math.ceil(((phase + 1) * 1500 - elapsed) / 1000));
  RT.pendingCalibText = `Step ${phase + 1}/5 · ${CALIBRATION_PROMPTS[phase]} (${secondsLeft}s)`;
}

function finishCalibration() {
  RT.calibRunning = false;
  $("calibBtn").disabled = false;
  $("calibBtn").textContent = "Smart Calibrate (7.5s · 5 steps)";
  $("calibOverlay").classList.add("hidden");
  resetGestureStates();

  if (RT.calibN === 0) {
    banner("Calibration ended: no face detected during neutral phase. Thresholds unchanged.", true);
    addLog("CALIBRATION CANCELLED (no face)", null, "");
    return;
  }

  const baseline = Object.fromEntries(
    Object.keys(RT.calibSum).map(key => [key, RT.calibSum[key] / RT.calibN])
  );
  S.baseline = baseline;

  let tunedNote = "baseline only";
  if (S.autoTuneOnCalib) {
    const noise = {};
    const peak = {};
    for (const key of Object.keys(baseline)) {
      noise[key] = Math.max(0, RT.calibMax[key] - baseline[key]);
      peak[key] = Math.max(0, RT.calibPeak[key] - baseline[key]);
    }

    const tuned = [];
    if (peak.brow >= noise.brow + 0.03) {
      S.browThreshold = Number(clamp(
        Math.max(noise.brow + 0.02, peak.brow * 0.85), 0.40, 0.95
      ).toFixed(2));
      tuned.push("EYEBROW");
    }
    if (peak.pucker >= noise.pucker + 0.03) {
      S.puckerThreshold = Number(clamp(
        Math.max(noise.pucker + 0.02, peak.pucker * 0.85), 0.45, 0.95
      ).toFixed(2));
      tuned.push("PUCKER");
    }
    if (peak.gazeRight >= noise.gazeRight + 0.03) {
      S.gazeRightThreshold = Number(clamp(
        Math.max(noise.gazeRight + 0.03, peak.gazeRight * 0.82), 0.35, 0.90
      ).toFixed(2));
      tuned.push("GAZE RIGHT");
    }
    if (peak.gazeLeft >= noise.gazeLeft + 0.03) {
      S.gazeLeftThreshold = Number(clamp(
        Math.max(noise.gazeLeft + 0.03, peak.gazeLeft * 0.82), 0.35, 0.90
      ).toFixed(2));
      tuned.push("GAZE LEFT");
    }
    S.gazeThreshold = Number(((S.gazeRightThreshold + S.gazeLeftThreshold) / 2).toFixed(2));
    tunedNote = tuned.length ? `auto-tuned ${tuned.join(", ")}` : "no gesture peak detected — kept thresholds";
  }

  save();
  syncSlidersFromSettings();
  const thresholdSummary =
    `brow=${S.browThreshold.toFixed(2)} pucker=${S.puckerThreshold.toFixed(2)} ` +
    `gaze R/L=${S.gazeRightThreshold.toFixed(2)}/${S.gazeLeftThreshold.toFixed(2)}`;
  banner(`Calibration saved (${tunedNote}).\nThresholds: ${thresholdSummary}`, true);
  addLog("SMART CALIBRATION SAVED", null, thresholdSummary);
}

/* ---------------- Per-frame ---------------- */
function updateFromResult(res, now) {
  const face = res?.faceBlendshapes?.[0];
  if (!face) {
    resetGestureStates();
    RT.pendingFaceUI = {
      browBadge: false,
      puckerBadge: false,
      gazeRightBadge: false,
      gazeLeftBadge: false,
      multiBadge: false
    };
    updateDirectionLatch("forward", false, now);
    updateDirectionLatch("backward", false, now);
    updateDecisionBox([], null);
    return;
  }

  const m = Object.create(null);
  for (const c of face.categories) m[c.categoryName] = c.score;

  const rawBrow = ((m.browInnerUp ?? 0) + (m.browOuterUpLeft ?? 0) + (m.browOuterUpRight ?? 0)) / 3;
  const rawPucker = m.mouthPucker ?? 0;
  const rawGazeRight = ((m.eyeLookInLeft ?? 0) + (m.eyeLookOutRight ?? 0)) / 2;
  const rawGazeLeft = ((m.eyeLookOutLeft ?? 0) + (m.eyeLookInRight ?? 0)) / 2;
  const rawEyeDown = ((m.eyeLookDownLeft ?? 0) + (m.eyeLookDownRight ?? 0)) / 2;

  if (RT.calibRunning) {
    if (RT.calibPhase === 1) {
      RT.calibN++;
      for (const [key, value] of Object.entries({
        brow: rawBrow, pucker: rawPucker, gazeRight: rawGazeRight, gazeLeft: rawGazeLeft
      })) {
        RT.calibSum[key] += value;
        RT.calibMax[key] = Math.max(RT.calibMax[key], value);
      }
    } else if (RT.calibPhase === 2) {
      RT.calibPeak.brow = Math.max(RT.calibPeak.brow, rawBrow);
    } else if (RT.calibPhase === 3) {
      RT.calibPeak.pucker = Math.max(RT.calibPeak.pucker, rawPucker);
    } else if (RT.calibPhase === 4) {
      RT.calibPeak.gazeRight = Math.max(RT.calibPeak.gazeRight, rawGazeRight);
    } else if (RT.calibPhase === 5) {
      RT.calibPeak.gazeLeft = Math.max(RT.calibPeak.gazeLeft, rawGazeLeft);
    }
  }

  const browScore = clamp01(rawBrow - S.baseline.brow);
  const puckerScore = clamp01(rawPucker - S.baseline.pucker);
  const gazeRight = clamp01(rawGazeRight - S.baseline.gazeRight);
  const gazeLeft = clamp01(rawGazeLeft - S.baseline.gazeLeft);
  const landmarks = res?.faceLandmarks?.[0];
  const leftEye = landmarks?.[33];
  const rightEye = landmarks?.[263];
  const nose = landmarks?.[1];
  const chin = landmarks?.[152];
  const eyeMidY = leftEye && rightEye ? (leftEye.y + rightEye.y) / 2 : NaN;
  const eyeMidX = leftEye && rightEye ? (leftEye.x + rightEye.x) / 2 : NaN;
  const faceHeight = chin && Number.isFinite(eyeMidY) ? chin.y - eyeMidY : NaN;
  const noseToFaceRatio = nose && faceHeight > 0
    ? (nose.y - eyeMidY) / faceHeight
    : NaN;
  const eyeWidth = leftEye && rightEye ? Math.abs(leftEye.x - rightEye.x) : NaN;
  const noseOffsetRatio = nose && eyeWidth > 0
    ? Math.abs(nose.x - eyeMidX) / eyeWidth
    : NaN;
  const headLookingDown = Number.isFinite(noseToFaceRatio) && noseToFaceRatio > 0.58;
  const lookingDown = rawEyeDown > 0.28 || headLookingDown;
  const headCentered = !Number.isFinite(noseOffsetRatio) || noseOffsetRatio < 0.20;

  if (lookingDown) {
    browState.state = "idle";
    browState.start = 0;
    browState.active = false;
  } else {
    browState.active = browState.active
      ? browScore >= S.browThreshold * 0.65
      : browScore >= S.browThreshold;
  }
  const browOn = browState.active;
  const puckerOn = puckerState.active
    ? puckerScore >= S.puckerThreshold * 0.65
    : puckerScore >= S.puckerThreshold;
  if (puckerOn && !puckerState.active) {
    puckerState.start = now;
    puckerState.fired = false;
  } else if (!puckerOn) {
    puckerState.start = 0;
    puckerState.fired = false;
  }
  puckerState.active = puckerOn;
  const gazeRightOn = gazeRight >= S.gazeRightThreshold && headCentered;
  const gazeLeftOn = gazeLeft >= S.gazeLeftThreshold &&
    headCentered && browScore < S.browThreshold * 0.75;

  RT.pendingFaceUI = {
    browBadge: browOn,
    puckerBadge: puckerOn,
    gazeRightBadge: gazeRightOn,
    gazeLeftBadge: gazeLeftOn,
    multiBadge: now < RT.multiFlashUntil
  };

  const active = [];
  if (browOn) active.push("Eyebrow Up");
  if (puckerOn) active.push("Mouth Pucker");
  if (gazeRightOn) active.push("Gaze Right");
  if (gazeLeftOn) active.push("Gaze Left");
  updateDecisionBox(active, null);
  if (RT.calibRunning) return;

  const forwardActive =
    (S.forwardGestures.brow && browOn) ||
    (S.forwardGestures.gazeRight && gazeRightOn);
  const backwardActive =
    (S.backwardGestures.pucker && puckerOn) ||
    (S.backwardGestures.gazeLeft && gazeLeftOn);
  updateDirectionLatch("forward", forwardActive, now);
  updateDirectionLatch("backward", backwardActive, now);

  updateReleaseGesture(
    browState,
    S.forwardGestures.brow && browOn,
    S.browMinHoldMs,
    S.browMaxHoldMs,
    "forward",
    "EYEBROW LIFT",
    now
  );
  if (
    S.backwardGestures.pucker &&
    puckerOn &&
    !puckerState.fired &&
    now - puckerState.start >= Math.max(120, S.puckerHoldMs, 100, S.puckerMinHoldMs)
  ) {
    puckerState.fired = true;
    fireDirection("backward", "PUCKER", now);
  }
  updateGazeGesture(
    gazeRightState,
    S.forwardGestures.gazeRight && gazeRightOn,
    "forward",
    "GAZE RIGHT",
    now
  );
  updateGazeGesture(
    gazeLeftState,
    S.backwardGestures.gazeLeft && gazeLeftOn,
    "backward",
    "GAZE LEFT",
    now
  );
}

/* ---------------- Main Loop ---------------- */
let landmarker = null;
let modelReady = false;

function frameLoop() {
  requestAnimationFrame(frameLoop);
  const now = performance.now();

  if (RT.calibRunning) {
    if (now >= RT.calibEnd) {
      finishCalibration();
    } else {
      updateCalibOverlay(now);
    }
  }

  renderPendingDom(now);
  if (!modelReady || !landmarker || !video.srcObject || video.readyState < 2) return;
  if (video.currentTime === RT.lastVideoTime) return;
  RT.lastVideoTime = video.currentTime;

  let res;
  try {
    res = landmarker.detectForVideo(video, now);
  } catch (err) {
    if (!RT.detectErrorShown) {
      RT.detectErrorShown = true;
      setModelStatus("detect error", "bad");
      banner("Detection error: " + (err?.message || err));
    }
    return;
  }

  RT.fpsFrames++;
  if (now - RT.fpsLast >= 500) {
    RT.fps = Math.round((RT.fpsFrames * 1000) / (now - RT.fpsLast));
    RT.fpsFrames = 0;
    RT.fpsLast = now;
    RT.pendingFpsText = "FPS: " + RT.fps;
  }

  updateFromResult(res, now);
}

/* ---------------- Camera & Model ---------------- */
async function startCamera() {
  if (!navigator.mediaDevices?.getUserMedia) {
    setCamStatus("unavailable", "bad");
    banner("Camera API unavailable. Serve over http://localhost:8080 in Chrome/Edge.");
    return;
  }
  try {
    setCamStatus("requesting…", "warn");
    const stream = await navigator.mediaDevices.getUserMedia({
      video: { width: 640, height: 480, facingMode: "user" }
    });
    video.srcObject = stream;
    await video.play().catch(() => {});
    setCamStatus("running", "ok");
  } catch (err) {
    setCamStatus("ERROR", "bad");
    banner("Camera unavailable: " + (err?.message || err));
  }
}

async function initModel() {
  try {
    setModelStatus("loading…", "warn");
    const { mod, base } = await loadLib();
    FaceLandmarker = mod.FaceLandmarker;
    FilesetResolver = mod.FilesetResolver;
    const fileset = await FilesetResolver.forVisionTasks(base + "/wasm");
    const opts = (delegate) => ({
      baseOptions: { modelAssetPath: MODEL_URL, delegate },
      outputFaceBlendshapes: true,
      outputFacialTransformationMatrixes: false,
      runningMode: "VIDEO",
      numFaces: 1
    });
    let lm;
    try { lm = await FaceLandmarker.createFromOptions(fileset, opts("GPU")); }
    catch { lm = await FaceLandmarker.createFromOptions(fileset, opts("CPU")); }
    landmarker = lm;
    modelReady = true;
    setModelStatus("ready", "ok");
  } catch (err) {
    setModelStatus("ERROR", "bad");
    banner("Model failed to load: " + (err?.message || err));
  }
}

/* ---------------- UI ---------------- */
const NUM_SETTINGS = [
  ["browThreshold",  "Eyebrow lift threshold", 0.05, 1.0, 0.01],
  ["puckerThreshold", "Pucker threshold",      0.05, 1.0, 0.01],
  ["gazeThreshold",  "Gaze threshold",         0.10, 1.0, 0.01],
  ["browMinHoldMs",  "Eyebrow min hold (ms)",  20,  500,  5],
  ["browMaxHoldMs",  "Eyebrow max hold (ms)",  200, 2500, 10],
  ["multiWindowMs",  "Multi window (ms)",      200, 2000, 10],
  ["puckerHoldMs",   "Pucker hold (ms)",       30,  1000,  5],
  ["gazeHoldMs",     "Gaze hold (ms)",        100, 2000, 10],
  ["cooldownMs",     "Cooldown (ms)",          0,   2000, 10]
];

function syncSlidersFromSettings() {
  for (const [key] of NUM_SETTINGS) {
    const r = $(key + "_r");
    const n = $(key + "_n");
    if (r) r.value = S[key];
    if (n) n.value = S[key];
  }
}

function buildSettings() {
  const box = $("settingsBox");
  box.innerHTML = "";
  for (const [key, label, min, max, step] of NUM_SETTINGS) {
    const row = document.createElement("div");
    row.className = "setting";
    const lab = document.createElement("label");
    lab.textContent = label;
    const range = document.createElement("input");
    range.type = "range"; range.id = key + "_r"; range.min = min; range.max = max; range.step = step;
    const num = document.createElement("input");
    num.type = "number"; num.id = key + "_n"; num.min = min; num.max = max; num.step = step;
    row.append(lab, range, num);
    box.appendChild(row);

    const apply = (v, src) => {
      let n = Number(v); if (!isFinite(n)) return;
      n = clamp(n, min, max); S[key] = n;
      if (key === "gazeThreshold" && src !== null) {
        S.gazeRightThreshold = n;
        S.gazeLeftThreshold = n;
      }
      if (src !== "r") range.value = n;
      if (src !== "n") num.value = n;
      save();
    };
    range.addEventListener("input", () => apply(range.value, "r"));
    num.addEventListener("input", () => apply(num.value, "n"));
    apply(S[key], null);
  }
}

function refreshModeUI() {
  $("shortBtn").classList.toggle("active", S.contentMode === "short");
  $("longBtn").classList.toggle("active", S.contentMode === "long");
  $("adBtn").classList.toggle("ad-on", S.adMode);
  $("adBtn").textContent = "A · AD ON SCREEN: " + (S.adMode ? "ON" : "OFF");
  $("decMeta").textContent = "MODE: " + (S.contentMode === "short" ? "SHORT-FORM" : "LONG-FORM") + " · AD: " + (S.adMode ? "ON" : "OFF");
}

function setMode(mode) { S.contentMode = mode; save(); refreshModeUI(); }

function wireUI() {
  buildSettings();
  const gestureToggles = [
    ["forwardBrow", S.forwardGestures, "brow"],
    ["forwardGazeRight", S.forwardGestures, "gazeRight"],
    ["backwardPucker", S.backwardGestures, "pucker"],
    ["backwardGazeLeft", S.backwardGestures, "gazeLeft"]
  ];
  for (const [id, settings, key] of gestureToggles) {
    const checkbox = $(id);
    checkbox.checked = settings[key];
    checkbox.addEventListener("change", () => {
      settings[key] = checkbox.checked;
      save();
    });
  }

  $("sendEnabled").checked = S.sendEnabled;
  $("sendEnabled").addEventListener("change", e => { S.sendEnabled = e.target.checked; save(); });
  $("serverBase").value = S.serverBase;
  $("serverBase").addEventListener("change", e => {
    S.serverBase = e.target.value.trim() || "http://192.168.1.5:8080";
    e.target.value = S.serverBase; save();
  });

  $("calibBtn").addEventListener("click", startCalibration);

  $("saveDefaultBtn").addEventListener("click", () => {
    const userDefaults = {
      browThreshold: S.browThreshold,
      puckerThreshold: S.puckerThreshold,
      gazeThreshold: S.gazeThreshold,
      gazeRightThreshold: S.gazeRightThreshold,
      gazeLeftThreshold: S.gazeLeftThreshold,
      browMinHoldMs: S.browMinHoldMs,
      browMaxHoldMs: S.browMaxHoldMs,
      multiWindowMs: S.multiWindowMs,
      puckerHoldMs: S.puckerHoldMs,
      puckerMinHoldMs: S.puckerMinHoldMs,
      gazeHoldMs: S.gazeHoldMs,
      cooldownMs: S.cooldownMs,
      forwardGestures: Object.assign({}, S.forwardGestures),
      backwardGestures: Object.assign({}, S.backwardGestures)
    };
    try { localStorage.setItem(LS_DEFAULTS_KEY, JSON.stringify(userDefaults)); } catch (e) {}
    addLog("SAVED CURRENT VALUES AS DEFAULTS", null,
      `brow=${S.browThreshold.toFixed(2)} pucker=${S.puckerThreshold.toFixed(2)} gaze=${S.gazeThreshold.toFixed(2)}`);
    banner("Current slider values are now your saved defaults for future calibrations/resets.", true);
  });

  $("shortBtn").addEventListener("click", () => setMode("short"));
  $("longBtn").addEventListener("click", () => setMode("long"));
  $("adBtn").addEventListener("click", () => { S.adMode = !S.adMode; save(); refreshModeUI(); });

  window.addEventListener("keydown", (e) => {
    const t = e.target;
    if (t && t.matches && t.matches("input, select, textarea")) return;
    if (e.ctrlKey || e.metaKey || e.altKey) return;
    const k = e.key.toLowerCase();
    if (k === "s" || k === "r") { setMode("short"); e.preventDefault(); }
    else if (k === "l") { setMode("long"); e.preventDefault(); }
    else if (k === "a") { S.adMode = !S.adMode; save(); refreshModeUI(); e.preventDefault(); }
  });
  refreshModeUI();
}

async function boot() {
  wireUI();
  setCamStatus("starting…", "warn");
  setModelStatus("starting…", "warn");
  requestAnimationFrame(frameLoop);
  startCamera();
  initModel();
}

boot().catch(err => {
  banner("Startup error: " + (err?.message || err));
  console.error(err);
});
</script>
</body>
</html>
``

## FILE: android-app/app/src/main/java/com/dreamcolor/swipe/MainActivity.kt

``kotlin
package com.dreamcolor.swipe

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_name)
        requestNotificationPermissionIfNeeded()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        val heading = TextView(this).apply {
            text = "Doom Scroller Pro Max"
            textSize = 22f
        }
        layout.addView(
            heading,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 16
            }
        )
        val address = TextView(this).apply {
            text = "Wi-Fi IP address: ${findIpv4Address()}:8080"
            textSize = 18f
        }
        layout.addView(
            address,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 24
            }
        )
        layout.addView(createButton("Open Accessibility Settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        layout.addView(createButton("Start Listener Service") {
            val serviceIntent = Intent(this, SwipeServerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        })
        layout.addView(createButton("Stop Listener Service") {
            stopService(Intent(this, SwipeServerService::class.java))
        })
        setContentView(layout)
    }

    private fun createButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }

    private fun requestNotificationPermissionIfNeeded() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                NOTIFICATION_PERMISSION_REQUEST
            )
        }
    }

    private fun findIpv4Address(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) {
                    continue
                }
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        val hostAddress = address.hostAddress
                        if (hostAddress != null) {
                            return hostAddress
                        }
                    }
                }
            }
            "Unavailable"
        } catch (exception: Exception) {
            Log.e(TAG, "Unable to determine device IPv4 address", exception)
            "Unavailable"
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val NOTIFICATION_PERMISSION_REQUEST = 1
    }
}

``

## FILE: android-app/app/src/main/java/com/dreamcolor/swipe/SwipeAccessibilityService.kt

``kotlin
package com.dreamcolor.swipe

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SwipeAccessibilityService : AccessibilityService() {
    private data class TraversalBudget(var visitedNodes: Int = 0)

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var autoSkipHandler: Handler? = null

    private var autoSkipThread: HandlerThread? = null

    @Volatile
    private var seekInProgress = false

    @Volatile
    private var autoSkipEnabled = true

    @Volatile
    var autoSkipCount = 0
        private set

    @Volatile
    private var lastAutoSkipTime = 0L

    @Volatile
    private var lastSkipScanTime = 0L

    @Volatile
    private var autoSkipClickInProgress = false

    @Volatile
    private var skipScanInProgress = false

    @Volatile
    var lastAutoSkipResult = "never"
        private set

    @Volatile
    var lastSeekAction = "none"
        private set

    @Volatile
    var lastSeekSteps = 0
        private set

    @Volatile
    var lastSeekMethod = "none"
        private set

    @Volatile
    var lastSeekCompleted = false
        private set

    @Volatile
    var lastSeekReason = "none"
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (autoSkipThread == null) {
            val thread = HandlerThread("AutoSkip").apply { start() }
            autoSkipThread = thread
            autoSkipHandler = Handler(thread.looper)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val accessibilityEvent = event ?: return
        if (
            !autoSkipEnabled ||
            accessibilityEvent.packageName?.toString() != YOUTUBE_PACKAGE ||
            (
                accessibilityEvent.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                    accessibilityEvent.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                ) ||
            seekInProgress
        ) {
            return
        }
        requestSkipScan(force = false) {}
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        mainHandler.removeCallbacksAndMessages(null)
        seekInProgress = false
        autoSkipHandler?.removeCallbacksAndMessages(null)
        autoSkipThread?.quitSafely()
        autoSkipHandler = null
        autoSkipThread = null
        super.onDestroy()
    }

    fun swipeUp() {
        if (!mainHandler.post {
                if (!isShortFormActive()) {
                    Log.i(TAG, "IGNORED: active screen is not Shorts/Reels")
                } else {
                    dispatchSwipe(startAtBottom = true)
                }
            }
        ) {
            Log.e(TAG, "Unable to schedule swipe-up gesture")
        }
    }

    fun swipeDown() {
        if (!mainHandler.post {
                if (!isShortFormActive()) {
                    Log.i(TAG, "IGNORED: active screen is not Shorts/Reels")
                } else {
                    dispatchSwipe(startAtBottom = false)
                }
            }
        ) {
            Log.e(TAG, "Unable to schedule swipe-down gesture")
        }
    }

    private fun getActiveRoot(): AccessibilityNodeInfo? = rootInActiveWindow

    fun isShortFormActive(): Boolean {
        val root = getActiveRoot() ?: return false
        val packageName = root.packageName?.toString() ?: return false
        return packageName in SHORT_FORM_PACKAGES &&
            containsAnyMarker(root, SHORT_FORM_MARKERS)
    }

    fun isLongFormVideoActive(): Boolean {
        val root = getActiveRoot() ?: return false
        val packageName = root.packageName?.toString() ?: return false
        return packageName in LONG_FORM_PACKAGES && !isShortFormActive()
    }

    fun doubleTapSeek(forward: Boolean): Boolean =
        mainHandler.post { startSeekSequence(forward, 1) }

    fun doubleTapSeekSteps(forward: Boolean, steps: Int) {
        if (!mainHandler.post { startSeekSequence(forward, maxOf(1, steps)) }) {
            Log.e(TAG, "Unable to schedule multi-step seek")
        }
    }

    private fun startSeekSequence(forward: Boolean, steps: Int) {
        if (seekInProgress) {
            Log.i(TAG, "IGNORED seek: another seek is in progress")
            return
        }
        lastSeekAction = if (forward) "forward" else "backward"
        lastSeekSteps = steps
        lastSeekMethod = "none"
        lastSeekCompleted = false
        lastSeekReason = "in_progress"
        if (!isLongFormVideoActive()) {
            Log.i(TAG, "IGNORED seek: not in long-form player")
            lastSeekReason = "not_long_form"
            return
        }

        seekInProgress = true
        val ratio = if (forward) FORWARD_SEEK_RATIO else BACKWARD_SEEK_RATIO
        var completedSteps = 0
        var usedMediaKey = false

        fun dispatchNextStep() {
            if (!isLongFormVideoActive()) {
                Log.i(TAG, "IGNORED seek step: no longer in a long-form player")
                finishSeekSequence(completed = false, reason = "not_long_form")
                return
            }
            val metrics = resources.displayMetrics
            val bounds = findPlayerBounds() ?: Rect(
                0,
                (metrics.heightPixels * FALLBACK_TOP_RATIO).toInt(),
                metrics.widthPixels,
                (metrics.heightPixels * FALLBACK_BOTTOM_RATIO).toInt()
            )
            val x = bounds.left + bounds.width() * ratio
            val y = bounds.centerY().toFloat()
            dispatchSeekDoubleTap(x, y, forward) { method, completed, reason ->
                if (method == "mediaKey") {
                    usedMediaKey = true
                }
                lastSeekMethod = if (usedMediaKey) "mediaKey" else method
                if (!completed) {
                    finishSeekSequence(completed = false, reason = reason)
                    return@dispatchSeekDoubleTap
                }

                completedSteps++
                if (completedSteps >= steps) {
                    finishSeekSequence(completed = true, reason = reason)
                } else if (!mainHandler.postDelayed(
                        { dispatchNextStep() },
                        SEEK_STEP_SPACING_MS
                    )
                ) {
                    finishSeekSequence(completed = false, reason = "step_schedule_failed")
                }
            }
        }

        dispatchNextStep()
    }

    fun triggerAutoSkipNow(): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return requestSkipScan(force = true) {}
        }

        val completed = CountDownLatch(1)
        val result = AtomicBoolean(false)
        if (!mainHandler.post {
                val accepted = requestSkipScan(force = true) { clicked ->
                    result.set(clicked)
                    completed.countDown()
                }
                if (!accepted) {
                    completed.countDown()
                }
            }
        ) {
            Log.e(TAG, "Unable to schedule an immediate YouTube skip scan")
            lastAutoSkipResult = "scan_unavailable"
            return false
        }
        if (!completed.await(SKIP_REQUEST_WAIT_MS, TimeUnit.MILLISECONDS)) {
            lastAutoSkipResult = "scan_timeout"
            return false
        }
        return result.get()
    }

    fun playerBoundsText(): String =
        findPlayerBounds()?.let {
            "${it.left},${it.top},${it.right},${it.bottom}"
        } ?: "none"

    fun statusText(): String {
        val packageName = getActiveRoot()?.packageName?.toString() ?: "unknown"
        return "OK shortForm=${isShortFormActive()} " +
            "longForm=${isLongFormVideoActive()} pkg=$packageName " +
            "playerBounds=${playerBoundsText()} lastSeek=$lastSeekAction " +
            "steps=$lastSeekSteps method=$lastSeekMethod " +
            "completed=$lastSeekCompleted reason=$lastSeekReason " +
            "autoSkips=$autoSkipCount"
    }

    private fun requestSkipScan(
        force: Boolean,
        onComplete: (Boolean) -> Unit
    ): Boolean {
        if (seekInProgress) {
            lastAutoSkipResult = "seek_in_progress"
            onComplete(false)
            return false
        }
        if (skipScanInProgress || autoSkipClickInProgress) {
            onComplete(false)
            return false
        }
        val now = SystemClock.uptimeMillis()
        if (
            !force &&
            lastSkipScanTime > 0L &&
            now - lastSkipScanTime < SKIP_SCAN_INTERVAL_MS
        ) {
            onComplete(false)
            return false
        }

        val root = getActiveRoot()
        if (root == null) {
            lastAutoSkipResult = "window_unavailable"
            onComplete(false)
            return false
        }
        if (root.packageName?.toString() != YOUTUBE_PACKAGE) {
            lastAutoSkipResult = "not_youtube"
            root.recycle()
            onComplete(false)
            return false
        }
        val handler = autoSkipHandler
        if (handler == null) {
            root.recycle()
            lastAutoSkipResult = "scan_unavailable"
            onComplete(false)
            return false
        }
        lastSkipScanTime = now
        skipScanInProgress = true
        if (!handler.post {
                var clicked = false
                try {
                    clicked = scanForSkip(root)
                } catch (exception: Exception) {
                    Log.e(TAG, "YouTube auto-skip scan failed", exception)
                    autoSkipClickInProgress = false
                    lastAutoSkipResult = "scan_failed"
                } finally {
                    root.recycle()
                    skipScanInProgress = false
                }
                onComplete(clicked)
            }
        ) {
            root.recycle()
            skipScanInProgress = false
            lastAutoSkipResult = "scan_unavailable"
            onComplete(false)
            return false
        }
        return true
    }

    private fun scanForSkip(root: AccessibilityNodeInfo): Boolean {
        if (seekInProgress) {
            lastAutoSkipResult = "seek_in_progress"
            return false
        }
        if (autoSkipClickInProgress) {
            return false
        }
        if (lastAutoSkipTime > 0L && SystemClock.uptimeMillis() - lastAutoSkipTime <
            AUTO_SKIP_COOLDOWN_MS
        ) {
            lastAutoSkipResult = "cooldown"
            return false
        }
        if (root.packageName?.toString() != YOUTUBE_PACKAGE) {
            lastAutoSkipResult = "not_youtube"
            return false
        }
        val clicked = findAndClickSkip(root, 0)
        if (!clicked && !autoSkipClickInProgress) {
            lastAutoSkipResult = "not_found"
        }
        return clicked
    }

    private fun findAndClickSkip(root: AccessibilityNodeInfo, depth: Int): Boolean =
        findAndClickSkip(root, depth, TraversalBudget())

    private fun findAndClickSkip(
        node: AccessibilityNodeInfo,
        depth: Int,
        budget: TraversalBudget
    ): Boolean {
        if (depth > MAX_SKIP_SCAN_DEPTH || budget.visitedNodes >= MAX_SKIP_SCAN_NODES) {
            return false
        }
        budget.visitedNodes++

        val nodeBounds = Rect()
        node.getBoundsInScreen(nodeBounds)
        if (
            node.isVisibleToUser &&
            nodeBounds.width() > 0 &&
            nodeBounds.height() > 0 &&
            !isHugeContainer(nodeBounds) &&
            matchesSkipNode(node)
        ) {
            if (!autoSkipClickInProgress) {
                autoSkipClickInProgress = true
                val clickableNode = findClickableSkipAncestor(node)
                if (clickableNode != null) {
                    val clicked = try {
                        clickableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    } catch (exception: Exception) {
                        Log.e(TAG, "Unable to click YouTube skip node", exception)
                        false
                    } finally {
                        if (clickableNode !== node) {
                            clickableNode.recycle()
                        }
                    }
                    if (clicked) {
                        recordAutoSkip()
                        return true
                    }
                }
                autoSkipClickInProgress = true
                if (dispatchSkipTap(nodeBounds)) {
                    return true
                }
                autoSkipClickInProgress = false
            }
        }

        for (index in 0 until node.childCount) {
            if (budget.visitedNodes >= MAX_SKIP_SCAN_NODES) {
                break
            }
            val child = node.getChild(index) ?: continue
            try {
                if (findAndClickSkip(child, depth + 1, budget)) {
                    return true
                }
            } finally {
                child.recycle()
            }
        }
        return false
    }

    private fun findClickableSkipAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var candidate: AccessibilityNodeInfo? = node
        var ownsCandidate = false
        repeat(MAX_CLICK_ANCESTOR_DEPTH) {
            val current = candidate ?: return null
            val bounds = Rect()
            current.getBoundsInScreen(bounds)
            if (
                current.isVisibleToUser &&
                current.isClickable &&
                bounds.width() > 0 &&
                bounds.height() > 0 &&
                !isHugeContainer(bounds)
            ) {
                return current
            }
            val parent = current.parent
            if (ownsCandidate) {
                current.recycle()
            }
            candidate = parent
            ownsCandidate = parent != null
        }
        if (ownsCandidate) {
            candidate?.recycle()
        }
        return null
    }

    private fun matchesSkipNode(node: AccessibilityNodeInfo): Boolean {
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        if (viewId.contains("skip_ad") || viewId.contains("skip_button")) {
            return true
        }

        return listOf(node.text?.toString(), node.contentDescription?.toString())
            .filterNotNull()
            .any { value ->
                val normalized = value.trim().replace(WHITESPACE_REGEX, " ")
                normalized.equals("skip", ignoreCase = true) ||
                    SKIP_LABEL_REGEX.containsMatchIn(normalized)
            }
    }

    private fun isHugeContainer(bounds: Rect): Boolean {
        val metrics = resources.displayMetrics
        return bounds.width() >= metrics.widthPixels * MAX_SKIP_CONTAINER_WIDTH_RATIO &&
            bounds.height() >= metrics.heightPixels * MAX_SKIP_CONTAINER_HEIGHT_RATIO
    }

    private fun dispatchSkipTap(bounds: Rect): Boolean {
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    Path().apply {
                        moveTo(x, y)
                        lineTo(x, y)
                    },
                    0L,
                    SKIP_TAP_DURATION_MS
                )
            )
            .build()
        val completed = CountDownLatch(1)
        val clicked = AtomicBoolean(false)
        return if (!mainHandler.post {
                if (seekInProgress) {
                    autoSkipClickInProgress = false
                    completed.countDown()
                    return@post
                }
                try {
                    val accepted = dispatchGesture(
                        gesture,
                        object : AccessibilityService.GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription) {
                                clicked.set(true)
                                recordAutoSkip()
                                completed.countDown()
                            }

                            override fun onCancelled(gestureDescription: GestureDescription) {
                                Log.w(TAG, "YouTube skip fallback tap was cancelled")
                                autoSkipClickInProgress = false
                                completed.countDown()
                            }
                        },
                        mainHandler
                    )
                    if (!accepted) {
                        autoSkipClickInProgress = false
                        completed.countDown()
                    }
                } catch (exception: Exception) {
                    Log.e(TAG, "Unable to dispatch YouTube skip tap", exception)
                    autoSkipClickInProgress = false
                    completed.countDown()
                }
            }
        ) {
            autoSkipClickInProgress = false
            false
        } else {
            if (!completed.await(SKIP_TAP_WAIT_MS, TimeUnit.MILLISECONDS)) {
                lastAutoSkipResult = "tap_timeout"
                autoSkipClickInProgress = false
            }
            clicked.get()
        }
    }

    private fun recordAutoSkip() {
        lastAutoSkipTime = SystemClock.uptimeMillis()
        autoSkipCount++
        autoSkipClickInProgress = false
        lastAutoSkipResult = "clicked"
        Log.i(TAG, "AutoSkip clicked")
    }

    private fun dispatchSwipe(startAtBottom: Boolean) {
        val metrics = resources.displayMetrics
        val centerX = metrics.widthPixels * 0.5f
        val upperY = metrics.heightPixels * 0.25f
        val lowerY = metrics.heightPixels * 0.75f
        val path = Path().apply {
            moveTo(centerX, if (startAtBottom) lowerY else upperY)
            lineTo(centerX, if (startAtBottom) upperY else lowerY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 250))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun dispatchSeekDoubleTap(
        x: Float,
        y: Float,
        forward: Boolean,
        onDone: (method: String, completed: Boolean, reason: String) -> Unit
    ) {
        var finished = false

        fun complete(method: String, completed: Boolean, reason: String) {
            if (!finished) {
                finished = true
                onDone(method, completed, reason)
            }
        }

        fun fallback(reason: String) {
            val completed = dispatchMediaKeyFallback(forward)
            complete(
                "mediaKey",
                completed,
                if (completed) "ok" else "${reason}_mediaKey_failed"
            )
        }

        fun dispatchTap(isSecondTap: Boolean) {
            if (finished) {
                return
            }
            val gesture = GestureDescription.Builder()
                .addStroke(
                    GestureDescription.StrokeDescription(
                        Path().apply {
                            moveTo(x, y)
                            lineTo(x, y)
                        },
                        0L,
                        TAP_DURATION_MS
                    )
                )
                .build()
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) {
                    if (finished) {
                        return
                    }
                    if (isSecondTap) {
                        complete("doubleTap", completed = true, reason = "ok")
                    } else if (!mainHandler.postDelayed(
                            { dispatchTap(isSecondTap = true) },
                            TAP_GAP_MS
                        )
                    ) {
                        complete("none", completed = false, reason = "tap_schedule_failed")
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription) {
                    if (!finished) {
                        Log.w(TAG, "Seek tap was cancelled")
                        fallback("tap_cancelled")
                    }
                }
            }
            try {
                if (!dispatchGesture(gesture, callback, mainHandler)) {
                    Log.w(TAG, "Seek tap was rejected")
                    fallback("tap_rejected")
                }
            } catch (exception: Exception) {
                Log.e(TAG, "Unable to dispatch seek tap", exception)
                complete("none", completed = false, reason = "tap_dispatch_failed")
            }
        }

        dispatchTap(isSecondTap = false)
    }

    private fun dispatchMediaKeyFallback(forward: Boolean): Boolean {
        val keyCode = if (forward) {
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        } else {
            KeyEvent.KEYCODE_MEDIA_REWIND
        }
        var dispatchFailed = false
        try {
            val audioManager = getSystemService(AudioManager::class.java)
                ?: throw IllegalStateException("AudioManager is unavailable")
            try {
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            } catch (exception: Exception) {
                dispatchFailed = true
                Log.e(TAG, "Unable to dispatch media key down event", exception)
            }
            try {
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            } catch (exception: Exception) {
                dispatchFailed = true
                Log.e(TAG, "Unable to dispatch media key up event", exception)
            }
        } catch (exception: Exception) {
            dispatchFailed = true
            Log.e(TAG, "Unable to access AudioManager for seek fallback", exception)
        }
        return !dispatchFailed
    }

    private fun finishSeekSequence(completed: Boolean, reason: String) {
        seekInProgress = false
        lastSeekCompleted = completed
        lastSeekReason = reason
    }

    private fun findPlayerBounds(): Rect? {
        val root = getActiveRoot() ?: return null
        val metrics = resources.displayMetrics
        var bestNamedPlayerBounds: Rect? = null
        var largestFallbackPlayerBounds: Rect? = null

        fun scan(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_NODE_DEPTH) {
                return
            }

            if (node.isVisibleToUser) {
                val viewId = node.viewIdResourceName?.lowercase().orEmpty()
                val className = node.className?.toString()?.lowercase().orEmpty()
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val isNamedPlayerNode = PLAYER_BOUNDS_MARKERS.any {
                    viewId.contains(it) || className.contains(it)
                } || PLAYER_BOUNDS_VIEW_ID_MARKERS.any { viewId.contains(it) }
                val meetsMinimumSize =
                    bounds.width() >= metrics.widthPixels * PLAYER_MIN_WIDTH_RATIO &&
                        bounds.height() >= metrics.heightPixels * PLAYER_MIN_HEIGHT_RATIO

                if (
                    isNamedPlayerNode &&
                    meetsMinimumSize &&
                    (bestNamedPlayerBounds == null || bounds.width() * bounds.height() >
                        bestNamedPlayerBounds!!.width() * bestNamedPlayerBounds!!.height())
                ) {
                    bestNamedPlayerBounds = Rect(bounds)
                }

                if (
                    PLAYER_VIEW_CLASSES.contains(className) &&
                    meetsMinimumSize &&
                    (largestFallbackPlayerBounds == null || bounds.width() * bounds.height() >
                        largestFallbackPlayerBounds!!.width() *
                        largestFallbackPlayerBounds!!.height())
                ) {
                    largestFallbackPlayerBounds = Rect(bounds)
                }
            }

            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                scan(child, depth + 1)
            }
        }

        scan(root, 0)
        return bestNamedPlayerBounds ?: largestFallbackPlayerBounds
    }

    private fun containsAnyMarker(
        node: AccessibilityNodeInfo,
        markers: Set<String>,
        depth: Int = 0
    ): Boolean {
        if (depth > MAX_NODE_DEPTH) {
            return false
        }

        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        val className = node.className?.toString()?.lowercase().orEmpty()
        if (markers.any { viewId.contains(it) || className.contains(it) }) {
            return true
        }

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            if (containsAnyMarker(child, markers, depth + 1)) {
                return true
            }
        }
        return false
    }

    companion object {
        private const val TAG = "SwipeAccessibilityService"
        private const val MAX_NODE_DEPTH = 20
        private const val MAX_SKIP_SCAN_DEPTH = 25
        private const val MAX_SKIP_SCAN_NODES = 500
        private const val TAP_DURATION_MS = 40L
        private const val TAP_GAP_MS = 100L
        private const val SEEK_STEP_SPACING_MS = 600L
        private const val SKIP_TAP_DURATION_MS = 45L
        private const val SKIP_SCAN_INTERVAL_MS = 500L
        private const val AUTO_SKIP_COOLDOWN_MS = 1500L
        private const val SKIP_REQUEST_WAIT_MS = 2500L
        private const val SKIP_TAP_WAIT_MS = 1500L
        private const val MAX_CLICK_ANCESTOR_DEPTH = 8
        private const val MAX_SKIP_CONTAINER_WIDTH_RATIO = 0.85f
        private const val MAX_SKIP_CONTAINER_HEIGHT_RATIO = 0.70f
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SKIP_LABEL_REGEX = Regex(
            "(?i)(skip ads?|skip video|skip in \\d+s?)"
        )
        private const val FORWARD_SEEK_RATIO = 0.75f
        private const val BACKWARD_SEEK_RATIO = 0.25f
        private const val FALLBACK_TOP_RATIO = 0.25
        private const val FALLBACK_BOTTOM_RATIO = 0.75
        private const val PLAYER_MIN_WIDTH_RATIO = 0.35f
        private const val PLAYER_MIN_HEIGHT_RATIO = 0.20f
        private val SHORT_FORM_PACKAGES = setOf(
            "com.google.android.youtube",
            "com.instagram.android",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill"
        )
        private val LONG_FORM_PACKAGES = setOf(
            "com.google.android.youtube",
            "com.instagram.android",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "in.startv.hotstar",
            "com.jiostar.android"
        )
        private val SHORT_FORM_MARKERS = setOf(
            "reel",
            "shorts",
            "short_form",
            "clips",
            "reel_watch",
            "reel_recycler",
            "clips_viewer",
            "reel_player"
        )
        private val PLAYER_BOUNDS_MARKERS = setOf(
            "player_view",
            "watch_player",
            "video_view",
            "player_controls",
            "player_fragment"
        )
        private val LONG_FORM_VIEW_ID_MARKERS = setOf("surfaceview", "textureview")
        private val PLAYER_BOUNDS_VIEW_ID_MARKERS = LONG_FORM_VIEW_ID_MARKERS
        private val PLAYER_VIEW_CLASSES = setOf(
            "android.view.surfaceview",
            "android.view.textureview",
            "androidx.media3.ui.playerview",
            "com.google.android.exoplayer2.ui.playerview",
            "android.widget.videoview"
        )
        var instance: SwipeAccessibilityService? = null
            private set
    }
}

``

## FILE: android-app/app/src/main/java/com/dreamcolor/swipe/SwipeServerService.kt

``kotlin
package com.dreamcolor.swipe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

class SwipeServerService : Service() {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Swipe command listener is running on port 8080")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        Thread(::serveRequests, "SwipeServer").apply {
            isDaemon = true
            start()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        START_STICKY

    override fun onDestroy() {
        stopping = true
        try {
            serverSocket?.close()
        } catch (exception: Exception) {
            Log.e(TAG, "Failed to close the swipe server socket", exception)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Swipe listener",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun serveRequests() {
        try {
            ServerSocket(PORT).use { socket ->
                serverSocket = socket
                while (!stopping) {
                    try {
                        socket.accept().use(::handleClient)
                    } catch (exception: Exception) {
                        if (!stopping) {
                            Log.e(TAG, "Failed to handle swipe server connection", exception)
                        }
                    }
                }
            }
        } catch (exception: Exception) {
            if (!stopping) {
                Log.e(TAG, "Failed to start swipe server on port $PORT", exception)
                stopSelf()
            }
        } finally {
            serverSocket = null
        }
    }

    private fun handleClient(client: Socket) {
        try {
            val requestLine = BufferedReader(InputStreamReader(client.getInputStream())).readLine()
            if (requestLine == null) {
                return
            }

            val requestParts = requestLine.split(' ', limit = 3)
            val method = requestParts.getOrNull(0).orEmpty()
            val path = requestParts.getOrNull(1).orEmpty()
            Log.i(TAG, "Received request path: $path")
            var statusLine = "HTTP/1.1 200 OK"
            val responseBody = if (method == "GET") {
                when (path.substringBefore('?')) {
                    "/next" -> {
                        SwipeAccessibilityService.instance?.swipeUp()
                        "OK"
                    }
                    "/back" -> {
                        SwipeAccessibilityService.instance?.swipeDown()
                        "OK"
                    }
                    "/seek" -> {
                        val amount = parseIntQueryParameter(path, "amount")
                        if (amount == null || amount == 0) {
                            statusLine = "HTTP/1.1 400 Bad Request"
                            Log.w(TAG, "Invalid seek amount in request path: $path")
                            "Invalid seek amount"
                        } else {
                            val steps = maxOf(1, (kotlin.math.abs(amount.toLong()) / 10L).toInt())
                            SwipeAccessibilityService.instance
                                ?.doubleTapSeekSteps(amount > 0, steps)
                            "OK"
                        }
                    }
                    "/skip" -> {
                        SwipeAccessibilityService.instance?.triggerAutoSkipNow()
                        "OK"
                    }
                    "/ping" -> SwipeAccessibilityService.instance?.statusText()
                        ?: "OK shortForm=false longForm=false pkg=unknown " +
                        "playerBounds=none lastSeek=none steps=0 method=none " +
                        "completed=false reason=service_unavailable autoSkips=0"
                    else -> "OK"
                }
            } else {
                "OK"
            }

            val body = responseBody.toByteArray(Charsets.UTF_8)
            val responseHeaders = "$statusLine\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Connection: close\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n\r\n"
            client.getOutputStream().apply {
                write(responseHeaders.toByteArray(Charsets.UTF_8))
                write(body)
                flush()
            }
        } catch (exception: Exception) {
            Log.e(TAG, "Failed to handle swipe server request", exception)
        } finally {
            try {
                client.close()
            } catch (exception: Exception) {
                Log.e(TAG, "Failed to close swipe server client socket", exception)
            }
        }
    }

    private fun parseIntQueryParameter(path: String, name: String): Int? =
        path.substringAfter('?', missingDelimiterValue = "")
            .split('&')
            .firstOrNull {
                decodeQueryComponent(it.substringBefore('=')) == name
            }
            ?.substringAfter('=', missingDelimiterValue = "")
            ?.let(::decodeQueryComponent)
            ?.trim()
            ?.toIntOrNull()

    private fun decodeQueryComponent(value: String): String? =
        try {
            URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        } catch (exception: IllegalArgumentException) {
            Log.w(TAG, "Invalid URL-encoded query component", exception)
            null
        }

    companion object {
        private const val TAG = "SwipeServerService"
        private const val CHANNEL_ID = "swipe_server"
        private const val NOTIFICATION_ID = 1
        private const val PORT = 8080
    }
}

``

## FILE: android-app/app/src/main/AndroidManifest.xml

``xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

    <application
        android:allowBackup="false"
        android:icon="@mipmap/ic_launcher"
        android:label="@string/app_name"
        android:roundIcon="@mipmap/ic_launcher"
        android:supportsRtl="true">
        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <service
            android:name=".SwipeServerService"
            android:exported="false"
            android:foregroundServiceType="specialUse">
            <property
                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="Provides a local HTTP server for swipe commands." />
        </service>

        <service
            android:name=".SwipeAccessibilityService"
            android:exported="true"
            android:label="@string/app_name"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data
                android:name="android.accessibilityservice"
                android:resource="@xml/accessibility_service_config" />
        </service>
    </application>
</manifest>

``

## FILE: android-app/app/src/main/res/xml/accessibility_service_config.xml

``xml
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:accessibilityEventTypes="typeWindowStateChanged|typeWindowContentChanged|typeViewTextChanged|typeViewClicked|typeWindowsChanged"
    android:accessibilityFlags="flagReportViewIds|flagRetrieveInteractiveWindows|flagIncludeNotImportantViews"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:canRetrieveWindowContent="true"
    android:canPerformGestures="true"
    android:notificationTimeout="100" />

``

## FILE: android-app/app/build.gradle.kts

``kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dreamcolor.swipe"
    compileSdk = 34

    signingConfigs {
        create("persistent") {
            storeFile = rootProject.file("signing.p12")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            storeType = "pkcs12"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    defaultConfig {
        applicationId = "com.dreamcolor.swipe"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("persistent")
        }
    }
}

``

## FILE: android-app/app/src/main/res/values/strings.xml

``xml
<resources>
    <string name="app_name">Doom Scroller Pro Max</string>
</resources>

``
