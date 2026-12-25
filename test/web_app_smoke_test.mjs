// Headless smoke test for web/app.js using a tiny fake DOM and Web Audio API.
// It exercises boot, safe-start routing, loudness/profile controls, guard UI,
// stop, and refusal to run when only a speaker output is visible.
//   node test/web_app_smoke_test.mjs
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const webDir = path.join(here, '..', 'web');
const html = fs.readFileSync(path.join(webDir, 'index.html'), 'utf8');
const css = fs.readFileSync(path.join(webDir, 'styles.css'), 'utf8');
const swSource = fs.readFileSync(path.join(webDir, 'sw.js'), 'utf8');
const appSource = fs.readFileSync(path.join(webDir, 'app.js'), 'utf8');

let failures = 0;
function check(name, ok, detail = '') {
  console.log(`${ok ? 'ok  ' : 'FAIL'}  ${name}${detail ? ' — ' + detail : ''}`);
  if (!ok) failures++;
}

class ClassList {
  constructor(el) { this.el = el; this.set = new Set(); }
  toggle(name, force) {
    const on = force === undefined ? !this.set.has(name) : !!force;
    if (on) this.set.add(name); else this.set.delete(name);
    return on;
  }
  add(name) { this.set.add(name); }
  remove(name) { this.set.delete(name); }
  contains(name) { return this.set.has(name); }
}

class Element {
  constructor(tag = 'div', id = '') {
    this.tagName = tag.toUpperCase();
    this.id = id;
    this.dataset = {};
    this.style = {};
    this.classList = new ClassList(this);
    this.hidden = false;
    this.disabled = false;
    this.checked = false;
    this.value = '';
    this.className = '';
    this.children = [];
    this.attributes = {};
    this.listeners = {};
    this._text = '';
    this._html = '';
  }
  get textContent() { return this._text; }
  set textContent(v) { this._text = String(v); }
  get innerHTML() { return this._html; }
  set innerHTML(v) {
    this._html = String(v);
    if (v === '') this.children = [];
  }
  setAttribute(k, v) { this.attributes[k] = String(v); }
  getAttribute(k) { return this.attributes[k]; }
  appendChild(child) { this.children.push(child); return child; }
  addEventListener(type, fn) {
    (this.listeners[type] ||= []).push(fn);
  }
  removeEventListener(type, fn) {
    this.listeners[type] = (this.listeners[type] || []).filter((f) => f !== fn);
  }
  dispatch(type, event = {}) {
    for (const fn of [...(this.listeners[type] || [])]) fn(event);
  }
}

/* ---- Build the fake document from index.html ids ---- */
const elements = new Map();
for (const m of html.matchAll(/id="([^"]+)"/g)) {
  const el = new Element('div', m[1]);
  if (m[1] === 'liveCard' || m[1] === 'guardPill' || m[1] === 'message' || m[1] === 'installBtn') el.hidden = true;
  if (m[1] === 'outputSelect') el.disabled = true;
  if (m[1] === 'guardToggle') el.checked = true;
  elements.set(m[1], el);
}
const checkCard = new Element('section');
checkCard.classList.add('check-card');
const profileBtns = ['GENTLE', 'CLEAR', 'STRONG'].map((name) => {
  const b = new Element('button');
  b.dataset.profile = name;
  return b;
});
const nrBtns = ['0', '1', '2'].map((nr) => {
  const b = new Element('button');
  b.dataset.nr = nr;
  return b;
});

const docListeners = {};
const document = {
  visibilityState: 'visible',
  getElementById(id) {
    if (!elements.has(id)) throw new Error('Unknown element id requested: ' + id);
    return elements.get(id);
  },
  querySelector(sel) {
    if (sel === '.check-card') return checkCard;
    throw new Error('Unexpected querySelector: ' + sel);
  },
  querySelectorAll(sel) {
    if (sel === '.profile-btn') return profileBtns;
    if (sel === '.nr-btn') return nrBtns;
    throw new Error('Unexpected querySelectorAll: ' + sel);
  },
  createElement(tag) { return new Element(tag); },
  addEventListener(type, fn) { (docListeners[type] ||= []).push(fn); }
};

/* ---- Fake devices & Web Audio ---- */
let permission = false;
let activeDevices = [
  { kind: 'audioinput', deviceId: 'mic-builtin', label: 'Phone built-in microphone' },
  { kind: 'audioinput', deviceId: 'mic-headset', label: 'Wired headset microphone' },
  { kind: 'audiooutput', deviceId: 'out-headphones', label: 'Wired Headphones' },
  { kind: 'audiooutput', deviceId: 'out-speaker', label: 'Phone Speaker' }
];
const gumCalls = [];
const mediaListeners = {};

function makeTrack(deviceId) {
  const listeners = {};
  return {
    deviceId,
    label: deviceId === 'mic-headset' ? 'Wired headset microphone' : 'Phone built-in microphone',
    readyState: 'live',
    settings: { echoCancellation: false },
    getSettings() { return { deviceId: this.deviceId, echoCancellation: false }; },
    async applyConstraints() {},
    stop() { this.readyState = 'ended'; },
    addEventListener(type, fn) { (listeners[type] ||= []).push(fn); },
    removeEventListener(type, fn) { listeners[type] = (listeners[type] || []).filter((f) => f !== fn); }
  };
}
function makeStream(track) {
  return { getAudioTracks: () => [track], getTracks: () => [track] };
}

const navigator = {
  mediaDevices: {
    async enumerateDevices() {
      return activeDevices.map((d) => ({ ...d, label: permission ? d.label : '' }));
    },
    async getUserMedia(constraints) {
      gumCalls.push(JSON.parse(JSON.stringify(constraints)));
      if (constraints.audio && constraints.audio.deviceId && constraints.audio.deviceId.exact) {
        const id = constraints.audio.deviceId.exact;
        if (id !== 'mic-builtin' && id !== 'mic-headset') {
          const err = new Error('no such device'); err.name = 'OverconstrainedError'; throw err;
        }
        permission = true;
        return makeStream(makeTrack(id));
      }
      permission = true;
      // Simulate a browser that hands over the wired headset mic by default.
      return makeStream(makeTrack('mic-headset'));
    },
    addEventListener(type, fn) { (mediaListeners[type] ||= []).push(fn); }
  }
};

class FakeParam {
  constructor(v) { this.value = v; this.calls = []; }
  setTargetAtTime(v, t, tc) { this.value = v; this.calls.push(['target', v, t, tc]); }
  setValueAtTime(v, t) { this.value = v; this.calls.push(['set', v, t]); }
}
const createdContexts = [];
class FakeAudioContext {
  constructor(opts) {
    this.opts = opts;
    this.state = 'running';
    this.sampleRate = 48000;
    this.currentTime = 0;
    this.baseLatency = 0.01;
    this.outputLatency = 0.02;
    this.destination = {};
    this.audioWorklet = { addModule: async () => {} };
    createdContexts.push(this);
  }
  createMediaStreamSource() { return { connect() {}, disconnect() {} }; }
  createBiquadFilter() { return { type: '', frequency: { value: 0 }, Q: { value: 0 }, gain: new FakeParam(0), connect() {}, disconnect() {} }; }
  createAnalyser() {
    return {
      fftSize: 0, smoothingTimeConstant: 0, connect() {}, disconnect() {},
      getFloatTimeDomainData(arr) { arr.fill(0.01); }
    };
  }
  async resume() { this.state = 'running'; }
  async close() { this.state = 'closed'; }
}
FakeAudioContext.prototype.setSinkId = async function (id) { this.sinkId = id; };

let lastProcessor = null;
class FakeAudioWorkletNode {
  constructor(ctx, name, options) {
    this.name = name;
    this.options = options;
    this.parameters = new Map();
    for (const [k, v] of Object.entries(options.parameterData || {})) this.parameters.set(k, new FakeParam(v));
    this.port = { onmessage: null };
    lastProcessor = this;
  }
  connect() {}
  disconnect() {}
}

/* ---- Sandbox ---- */
let stored = {};
const localStorage = {
  getItem(k) { return Object.prototype.hasOwnProperty.call(stored, k) ? stored[k] : null; },
  setItem(k, v) { stored[k] = String(v); }
};
const windowListeners = {};
const timers = new Set();
let nextTimer = 1;
const sandbox = {
  console,
  Math, Number, Object, Array, String, Boolean, JSON, Promise, Error, Float32Array, Date,
  performance: { now: () => 1000 },
  localStorage,
  navigator,
  document,
  location: { protocol: 'https:' },
  isSecureContext: true,
  AudioContext: FakeAudioContext,
  AudioWorkletNode: FakeAudioWorkletNode,
  URL: { createObjectURL: () => 'blob:hearnear-worklet' },
  Blob: class { constructor(parts) { this.parts = parts; } },
  setTimeout: (fn) => { fn(); return 0; },
  setInterval: () => { const id = nextTimer++; timers.add(id); return id; },
  clearInterval: (id) => { timers.delete(id); },
  addEventListener(type, fn) { (windowListeners[type] ||= []).push(fn); },
  removeEventListener() {}
};
sandbox.window = sandbox;
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(appSource, sandbox, { filename: 'web/app.js' });

const flush = async (rounds = 6) => {
  for (let i = 0; i < rounds; i++) {
    await new Promise((resolve) => setImmediate(resolve));
  }
};
const $ = (id) => elements.get(id);
const textOf = (id) => $(id).textContent;

await flush();
check('boot: default gain is +6 dB', textOf('gainValue') === '+6 dB', textOf('gainValue'));
check('boot: default profile is Clear speech', profileBtns[1].getAttribute('aria-pressed') === 'true');
check('boot: start button is ready', textOf('toggleLabel') === 'Start listening' && !$('toggleBtn').disabled);
check('boot: live card starts hidden', $('liveCard').hidden === true);
check('boot: output status starts concise', textOf('checkTitle') === 'Connect earphones' && /Wired or Bluetooth/.test(textOf('checkDetail')));
check('boot: noise reduction defaults to Light', nrBtns[1].getAttribute('aria-pressed') === 'true' && nrBtns[0].getAttribute('aria-pressed') === 'false');
check('boot: noise-reduction control explains its purpose', /Noise reduction/.test(html) && /steady background noise/i.test(html) && /Speech may still be hard/i.test(html));

// --- Start: browser hands over headset mic, app must switch to built-in mic ---
$('toggleBtn').dispatch('click');
await flush(20);
check('start: listening is running', textOf('toggleLabel') === 'Stop listening', textOf('toggleLabel'));
check('start: live card is visible', $('liveCard').hidden === false);
check('start: first request asked the browser for a clean mic signal', gumCalls[0].audio.echoCancellation === false && gumCalls[0].audio.autoGainControl === false);
check('start: app re-opened the phone built-in mic instead of headset mic',
  gumCalls.length >= 2 && gumCalls[gumCalls.length - 1].audio.deviceId?.exact === 'mic-builtin',
  JSON.stringify(gumCalls.map((c) => c.audio.deviceId || 'default')));
check('start: earphone check shows connected', textOf('checkTitle') === 'Earphones connected', textOf('checkTitle'));
check('start: worklet got Low-latency interactive context', createdContexts.length === 1 && createdContexts[0].opts.latencyHint === 'interactive');
check('start: worklet receives noise-reduction mode', lastProcessor.options.parameterData.noiseReduction === 1 && lastProcessor.parameters.has('noiseReduction'));
check('start: guard pill hidden at first', $('guardPill').hidden === true);

// Guard message from worklet
lastProcessor.port.onmessage({ data: { guard: true } });
check('guard on: pill is shown', $('guardPill').hidden === false);
check('guard on: live card stays uncluttered', $('liveCard').hidden === false);
lastProcessor.port.onmessage({ data: { guard: false } });
check('guard off: pill is hidden again', $('guardPill').hidden === true);

// Loudness and profiles
$('louderBtn').dispatch('click');
check('loudness: +1 dB step', textOf('gainValue') === '+7 dB', textOf('gainValue'));
$('softerBtn').dispatch('click');
$('softerBtn').dispatch('click');
check('loudness: -1 dB steps', textOf('gainValue') === '+5 dB', textOf('gainValue'));
profileBtns[2].dispatch('click');
check('profile: Strong resets gain to +9 dB', textOf('gainValue') === '+9 dB' && profileBtns[2].getAttribute('aria-pressed') === 'true');
for (let i = 0; i < 10; i++) $('louderBtn').dispatch('click');
check('loudness: capped at +12 dB and Louder disabled', textOf('gainValue') === '+12 dB' && $('louderBtn').disabled === true);
for (let i = 0; i < 30; i++) $('softerBtn').dispatch('click');
check('loudness: floor at -6 dB and Softer disabled', textOf('gainValue') === '-6 dB' && $('softerBtn').disabled === true);
check('settings persisted', JSON.parse(stored['hearnear-web-v1']).gainDb === -6 && JSON.parse(stored['hearnear-web-v1']).profile === 'STRONG');

// Guard toggle off/on updates parameters
$('guardToggle').checked = false;
$('guardToggle').dispatch('change');
check('guard switch off pushes parameter 0', lastProcessor.parameters.get('guard').value === 0);
$('guardToggle').checked = true;
$('guardToggle').dispatch('change');
check('guard switch on pushes parameter 1', lastProcessor.parameters.get('guard').value === 1);

// Noise reduction selector updates the worklet and persists.
nrBtns[2].dispatch('click');
check('noise reduction: Strong updates worklet parameter and pressed state',
  lastProcessor.parameters.get('noiseReduction').value === 2 && nrBtns[2].getAttribute('aria-pressed') === 'true');
check('noise reduction: saved with settings', JSON.parse(stored['hearnear-web-v1']).noiseReduction === 2);
nrBtns[0].dispatch('click');
check('noise reduction: Off updates worklet parameter 0', lastProcessor.parameters.get('noiseReduction').value === 0 && nrBtns[0].getAttribute('aria-pressed') === 'true');
nrBtns[1].dispatch('click');
check('noise reduction: Light restores parameter 1', lastProcessor.parameters.get('noiseReduction').value === 1);

// Stop
$('toggleBtn').dispatch('click');
await flush();
check('stop: button returns to Start', textOf('toggleLabel') === 'Start listening');
check('stop: live card hidden', $('liveCard').hidden === true);
check('stop: context closed', createdContexts[0].state === 'closed');
check('stop: meter timer cleared', timers.size === 0);

// --- Only a speaker visible: must refuse to start ---
activeDevices = [
  { kind: 'audioinput', deviceId: 'mic-builtin', label: 'Phone built-in microphone' },
  { kind: 'audiooutput', deviceId: 'out-speaker', label: 'Phone Speaker' }
];
// Force a device refresh, as a real devicechange would.
for (const fn of mediaListeners.devicechange || []) fn();
await flush();
$('toggleBtn').dispatch('click');
await flush(20);
check('speaker-only: start is refused', textOf('toggleLabel') === 'Start listening');
check('speaker-only: message asks for earphones', /Connect wired earphones or Bluetooth earbuds/i.test(textOf('message')), textOf('message'));
check('speaker-only: no second AudioContext created', createdContexts.length === 1);

// --- Running, then outputs changed to speaker only: app stops ---
activeDevices = [
  { kind: 'audioinput', deviceId: 'mic-builtin', label: 'Phone built-in microphone' },
  { kind: 'audiooutput', deviceId: 'out-headphones', label: 'Wired Headphones' }
];
for (const fn of mediaListeners.devicechange || []) fn();
await flush();
$('toggleBtn').dispatch('click');
await flush(20);
check('replug: starts with wired output only', textOf('toggleLabel') === 'Stop listening');
activeDevices = [
  { kind: 'audioinput', deviceId: 'mic-builtin', label: 'Phone built-in microphone' },
  { kind: 'audiooutput', deviceId: 'out-speaker', label: 'Phone Speaker' }
];
for (const fn of mediaListeners.devicechange || []) fn();
await flush(20);
check('unplug: app stops when output turns into a speaker', textOf('toggleLabel') === 'Start listening');
check('unplug: message explains why', /speaker|earphone/i.test(textOf('message')), textOf('message'));

// --- Output picker blocks choosing the speaker while stopped ---
$('outputSelect').value = 'out-speaker';
$('outputSelect').dispatch('change');
await flush(10);
check('output picker: speaker selection rejected', $('outputSelect').value === '' && /speaker/i.test(textOf('message')), textOf('message'));

// --- Bluetooth earbuds are accepted, labeled honestly, and guarded on disconnect ---
activeDevices = [
  { kind: 'audioinput', deviceId: 'mic-builtin', label: 'Phone built-in microphone' },
  { kind: 'audiooutput', deviceId: 'out-buds', label: 'Bluetooth Earbuds' },
  { kind: 'audiooutput', deviceId: 'out-speaker', label: 'Phone Speaker' }
];
for (const fn of mediaListeners.devicechange || []) fn();
await flush(10);
$('outputSelect').value = 'out-buds';
$('outputSelect').dispatch('change');
await flush(10);
check('bluetooth picker: earbud output accepted', $('outputSelect').value === 'out-buds' && $('message').hidden === true, textOf('message'));
const beforeBtStart = createdContexts.length;
$('toggleBtn').dispatch('click');
await flush(20);
check('bluetooth: start succeeds', textOf('toggleLabel') === 'Stop listening', textOf('toggleLabel'));
check('bluetooth: check card reports Bluetooth earbuds', textOf('checkTitle') === 'Bluetooth earbuds connected', textOf('checkTitle'));
check('bluetooth: delay is disclosed concisely', /Delay may be noticeable/i.test(textOf('checkDetail')), textOf('checkDetail'));
check('bluetooth: live route names earbuds and delay', /Bluetooth Earbuds/.test(textOf('liveRoute')) && /Delay may be noticeable/.test(textOf('liveRoute')), textOf('liveRoute'));
check('bluetooth: selected sink applied', createdContexts.length === beforeBtStart + 1 && createdContexts[createdContexts.length - 1].sinkId === 'out-buds');

activeDevices = [
  { kind: 'audioinput', deviceId: 'mic-builtin', label: 'Phone built-in microphone' },
  { kind: 'audiooutput', deviceId: 'out-speaker', label: 'Phone Speaker' }
];
for (const fn of mediaListeners.devicechange || []) fn();
await flush(20);
check('bluetooth disconnect: listening stops', textOf('toggleLabel') === 'Start listening', textOf('toggleLabel'));
check('bluetooth disconnect: message explains why', /disconnected|speaker/i.test(textOf('message')), textOf('message'));

// Bluetooth speaker must still be blocked.
activeDevices = [
  { kind: 'audioinput', deviceId: 'mic-builtin', label: 'Phone built-in microphone' },
  { kind: 'audiooutput', deviceId: 'out-bt-speaker', label: 'Bluetooth Speaker' }
];
for (const fn of mediaListeners.devicechange || []) fn();
await flush(10);
const beforeBtSpeakerStart = createdContexts.length;
$('toggleBtn').dispatch('click');
await flush(20);
check('bluetooth speaker: start is refused', textOf('toggleLabel') === 'Start listening');
check('bluetooth speaker: message asks for earphones', /wired earphones or Bluetooth earbuds/i.test(textOf('message')), textOf('message'));
check('bluetooth speaker: no AudioContext created', createdContexts.length === beforeBtSpeakerStart);

// --- Automatic light/dark theme (CSS + meta, no JS toggle needed) ---
check('theme: web page declares light/dark color scheme',
  /<meta name="color-scheme" content="light dark">/.test(html));
check('theme: theme-color has light and dark media variants',
  /<meta name="theme-color" media="\(prefers-color-scheme: light\)" content="#f3f5f4">/.test(html)
  && /<meta name="theme-color" media="\(prefers-color-scheme: dark\)" content="#0e1517">/.test(html));
check('theme: stylesheet follows system preference automatically',
  /@media \(prefers-color-scheme: dark\)/.test(css) && /color-scheme: light dark;/.test(css));
check('theme: dark palette overrides key surfaces',
  /--bg: #0e1517;/.test(css) && /--card: #182326;/.test(css)
  && /--ink: #e8efee;/.test(css) && /--teal: #5cc9c5;/.test(css));
check('theme: key components use palette variables instead of fixed light colors',
  /\.live-card \{[^}]*background: var\(--live-bg\)/.test(css)
  && /\.message \{[^}]*background: var\(--error-bg\)/.test(css)
  && /\.safety \{[^}]*background: var\(--amber-bg\)/.test(css)
  && /\.profile-btn\[aria-pressed="true"\] \{[^}]*var\(--teal-fill\)/.test(css));
check('theme: service worker cache version bumped for new assets', /hearnear-web-v3/.test(swSource));

console.log(failures ? `FAILED: ${failures} check(s)` : 'ALL WEB APP SMOKE CHECKS PASSED');
process.exit(failures ? 1 : 0);
