/* HearNear browser edition — everything stays on this device. */
(() => {
  'use strict';

  const STORAGE_KEY = 'hearnear-web-v1';
  const MIN_GAIN = -6;
  const MAX_GAIN = 12;
  const PROFILES = {
    GENTLE: {
      label: 'Gentle',
      baseGainDb: 4,
      lowShelfDb: -1.0,
      highShelfDb: 4.0,
      presenceDb: 0.0,
      thresholdDb: -18,
      ratio: 2.0,
      description: 'A light lift for highs. Least amount of change.'
    },
    CLEAR: {
      label: 'Clear speech',
      baseGainDb: 6,
      lowShelfDb: -2.0,
      highShelfDb: 5.5,
      presenceDb: 2.0,
      thresholdDb: -22,
      ratio: 2.6,
      description: 'Eases boomy lows and lifts the 2–4 kHz range where consonants live.'
    },
    STRONG: {
      label: 'Strong',
      baseGainDb: 9,
      lowShelfDb: -2.5,
      highShelfDb: 6.5,
      presenceDb: 2.5,
      thresholdDb: -24,
      ratio: 3.0,
      description: 'More lift and firmer loud-sound control. Try only if Clear is too soft.'
    }
  };

  const $ = (id) => document.getElementById(id);
  const el = {
    installBtn: $('installBtn'),
    checkCard: document.querySelector('.check-card'),
    checkTitle: $('checkTitle'),
    checkDetail: $('checkDetail'),
    message: $('message'),
    toggleBtn: $('toggleBtn'),
    toggleLabel: $('toggleLabel'),
    toggleIcon: $('toggleIcon'),
    liveCard: $('liveCard'),
    guardPill: $('guardPill'),
    levelMeter: $('levelMeter'),
    levelFill: $('levelFill'),
    liveRoute: $('liveRoute'),
    gainValue: $('gainValue'),
    softerBtn: $('softerBtn'),
    louderBtn: $('louderBtn'),
    guardToggle: $('guardToggle'),
    micSelect: $('micSelect'),
    outputSelect: $('outputSelect'),
    outputHint: $('outputHint'),
    techInfo: $('techInfo')
  };

  const profileButtons = Array.from(document.querySelectorAll('.profile-btn'));
  const noiseButtons = Array.from(document.querySelectorAll('.nr-btn'));
  const DEFAULT_CHECK = {
    title: 'Connect earphones',
    detail: 'Wired or Bluetooth · Phone speaker blocked.'
  };

  let state = loadState();
  let running = false;
  let busy = false;
  let runtime = null;       // audio graph and stream while listening
  let meterTimer = null;
  let workletUrl = null;
  let deferredInstallPrompt = null;
  let lastMeterUpdate = 0;
  let lastKnownOutputs = [];

  /* ---------- tiny helpers ---------- */
  function clamp(v, lo, hi) { return Math.min(hi, Math.max(lo, v)); }
  function dbToLin(db) { return Math.pow(10, db / 20); }
  function formatDb(db) { return `${db > 0 ? '+' : ''}${Math.round(db)} dB`; }
  function sleep(ms) { return new Promise((resolve) => setTimeout(resolve, ms)); }

  function safeStorageGet() {
    try { return JSON.parse(localStorage.getItem(STORAGE_KEY) || 'null'); } catch (_) { return null; }
  }
  function safeStorageSet(value) {
    try { localStorage.setItem(STORAGE_KEY, JSON.stringify(value)); } catch (_) { /* private mode / sandbox */ }
  }

  function loadState() {
    const saved = safeStorageGet() || {};
    const profile = Object.prototype.hasOwnProperty.call(PROFILES, saved.profile) ? saved.profile : 'CLEAR';
    let gainDb = Number.isFinite(Number(saved.gainDb)) ? Math.round(Number(saved.gainDb)) : PROFILES.CLEAR.baseGainDb;
    gainDb = clamp(gainDb, MIN_GAIN, MAX_GAIN);
    const savedMode = Number(saved.noiseReduction);
    const noiseReduction = Number.isInteger(savedMode) && savedMode >= 0 && savedMode <= 2 ? savedMode : 1;
    return {
      profile,
      gainDb,
      guard: saved.guard !== false,
      noiseReduction,
      micId: typeof saved.micId === 'string' ? saved.micId : '',
      outputId: typeof saved.outputId === 'string' ? saved.outputId : ''
    };
  }
  function saveState() {
    safeStorageSet({
      profile: state.profile,
      gainDb: state.gainDb,
      guard: state.guard,
      noiseReduction: state.noiseReduction,
      micId: state.micId,
      outputId: state.outputId
    });
  }

  /* ---------- capability checks ---------- */
  function supportsMic() {
    return !!(navigator.mediaDevices && navigator.mediaDevices.getUserMedia);
  }
  function supportsWorklet() {
    return typeof AudioContext !== 'undefined' && typeof AudioWorkletNode !== 'undefined';
  }
  function supportsSinkSelection() {
    return typeof AudioContext !== 'undefined' && typeof AudioContext.prototype.setSinkId === 'function';
  }
  function audioSupportError() {
    if (!window.isSecureContext) {
      return 'Microphone access needs a secure page (HTTPS or localhost). Open the hosted HearNear page instead of a plain HTTP link.';
    }
    if (!supportsMic()) {
      return 'This browser or embedded preview blocks microphone access. Open HearNear in a current Chrome, Edge, or Safari browser — or use the native Android app.';
    }
    if (!supportsWorklet()) {
      return 'This browser is missing modern audio processing. Please open HearNear in a current Chrome, Edge, or Safari browser, or use the native Android app.';
    }
    return '';
  }

  /* ---------- UI rendering ---------- */
  function setCheckCard(kind, title, detail) {
    el.checkCard.classList.toggle('warn', kind === 'warn');
    el.checkTitle.textContent = title;
    el.checkDetail.textContent = detail;
  }
  function resetCheckCard() {
    setCheckCard('ok', DEFAULT_CHECK.title, DEFAULT_CHECK.detail);
  }

  function showMessage(text, kind) {
    el.message.hidden = false;
    el.message.className = `message${kind === 'info' ? ' info' : ''}`;
    el.message.textContent = text;
  }
  function hideMessage() {
    el.message.hidden = true;
    el.message.textContent = '';
  }

  function updateGainUi() {
    el.gainValue.textContent = formatDb(state.gainDb);
    el.softerBtn.disabled = state.gainDb <= MIN_GAIN;
    el.louderBtn.disabled = state.gainDb >= MAX_GAIN;
  }

  function updateControlsUi() {
    profileButtons.forEach((btn) => {
      btn.setAttribute('aria-pressed', btn.dataset.profile === state.profile ? 'true' : 'false');
    });
    noiseButtons.forEach((btn) => {
      btn.setAttribute('aria-pressed', Number(btn.dataset.nr) === state.noiseReduction ? 'true' : 'false');
    });
    el.guardToggle.checked = state.guard;
    updateGainUi();
  }

  function updateToggleUi() {
    el.toggleBtn.classList.toggle('running', running);
    el.toggleBtn.classList.toggle('busy', busy);
    el.toggleBtn.setAttribute('aria-pressed', running ? 'true' : 'false');
    el.toggleBtn.disabled = busy;
    el.toggleLabel.textContent = busy ? 'Starting…' : (running ? 'Stop listening' : 'Start listening');
    el.toggleIcon.innerHTML = running
      ? '<rect x="6" y="6" width="12" height="12" rx="2.4" fill="currentColor"/>'
      : '<path d="M8 5.2v13.6a.7.7 0 0 0 1.07.6l10.3-6.8a.7.7 0 0 0 0-1.2L9.07 4.6A.7.7 0 0 0 8 5.2Z" fill="currentColor"/>';
  }

  function resetLiveUi() {
    el.liveCard.hidden = true;
    el.guardPill.hidden = true;
    el.levelFill.style.transform = 'scaleX(0)';
    el.levelMeter.setAttribute('aria-label', 'Input level');
    el.liveRoute.textContent = '';
  }

  /* ---------- device list / output safety ---------- */
  function labelOf(device, fallback) {
    return (device && device.label && device.label.trim()) || fallback;
  }

  function findBuiltInMic(inputs) {
    const builtIn = /built.?in|internal|phone|on.?board|primary/i;
    const headset = /headset|earphone|earbud|headphone|wired|usb|bluetooth|wireless|airpods/i;
    return inputs.find((d) => builtIn.test(d.label) && !headset.test(d.label)) || null;
  }

  function outputVerdict(outputs) {
    const personalRe = /headphone|headset|earphone|earbud|wired|usb|line.?out|audio.?out|jack|type.?c|external|bluetooth|wireless|airpods|buds/i;
    const wirelessRe = /bluetooth|wireless|airpods|earbuds|buds/i;
    const speakerRe = /speaker|internal|built.?in|macbook|realtek|hdmi|display|monitor|\btv\b/i;
    const verdictFor = (label) => {
      if (speakerRe.test(label)) return { blocked: true, accepted: false, wireless: false, label };
      if (personalRe.test(label)) {
        return { blocked: false, accepted: true, wireless: wirelessRe.test(label), label };
      }
      return { blocked: false, accepted: false, wireless: false, label };
    };
    if (state.outputId) {
      const chosen = outputs.find((d) => d.deviceId === state.outputId);
      if (chosen && chosen.label) return verdictFor(chosen.label);
    }
    const labeled = outputs.filter((d) => d.label && d.label.trim());
    if (!labeled.length) return { blocked: false, accepted: false, wireless: false, label: '' };
    const personal = labeled.find((d) => personalRe.test(d.label) && !speakerRe.test(d.label));
    if (personal) {
      return { blocked: false, accepted: true, wireless: wirelessRe.test(personal.label), label: personal.label };
    }
    const anySpeaker = labeled.some((d) => speakerRe.test(d.label));
    if (anySpeaker) return { blocked: true, accepted: false, wireless: false, label: '' };
    return { blocked: false, accepted: false, wireless: false, label: '' };
  }

  function liveRouteText(verdict) {
    if (!verdict || !verdict.accepted || !verdict.label) return 'Phone mic → phone audio route';
    return `Phone mic → ${verdict.label}${verdict.wireless ? ' · Delay may be noticeable' : ''}`;
  }

  async function refreshDevices() {
    if (!navigator.mediaDevices || typeof navigator.mediaDevices.enumerateDevices !== 'function') {
      el.micSelect.disabled = true;
      el.outputSelect.disabled = true;
      return;
    }
    let devices = [];
    try { devices = await navigator.mediaDevices.enumerateDevices(); } catch (_) { devices = []; }
    const inputs = devices.filter((d) => d.kind === 'audioinput');
    const outputs = devices.filter((d) => d.kind === 'audiooutput');
    const labeledInputs = inputs.some((d) => d.label && d.label.trim());
    lastKnownOutputs = outputs;

    // Prefer the phone's built-in microphone when the browser exposes labels.
    if (labeledInputs) {
      if (state.micId && !inputs.some((d) => d.deviceId === state.micId)) {
        state.micId = '';
        saveState();
      }
      if (!state.micId) {
        const builtIn = findBuiltInMic(inputs);
        if (builtIn) { state.micId = builtIn.deviceId; saveState(); }
      }
    }
    el.micSelect.innerHTML = '';
    const defaultMic = document.createElement('option');
    defaultMic.value = '';
    defaultMic.textContent = labeledInputs ? 'Default microphone' : 'Default microphone (unlock names after starting once)';
    el.micSelect.appendChild(defaultMic);
    inputs.forEach((d, i) => {
      const opt = document.createElement('option');
      opt.value = d.deviceId;
      opt.textContent = labelOf(d, `Microphone ${i + 1}`);
      el.micSelect.appendChild(opt);
    });
    el.micSelect.value = state.micId;
    el.micSelect.disabled = !labeledInputs;

    const labeledOutputs = outputs.some((d) => d.label && d.label.trim());
    const sinkOk = supportsSinkSelection();
    if (labeledOutputs && state.outputId && !outputs.some((d) => d.deviceId === state.outputId)) {
      state.outputId = '';
      saveState();
    }
    el.outputSelect.innerHTML = '';
    const defaultOut = document.createElement('option');
    defaultOut.value = '';
    defaultOut.textContent = 'Follow the phone’s audio route';
    el.outputSelect.appendChild(defaultOut);
    outputs.forEach((d, i) => {
      const opt = document.createElement('option');
      opt.value = d.deviceId;
      opt.textContent = labelOf(d, `Output ${i + 1}`);
      el.outputSelect.appendChild(opt);
    });
    el.outputSelect.value = state.outputId;
    el.outputSelect.disabled = !sinkOk || !labeledOutputs;
    if (!sinkOk) {
      el.outputHint.textContent = 'Output selection is not supported in this browser.';
    } else if (!labeledOutputs) {
      el.outputHint.textContent = 'Start once to show device names.';
    } else {
      el.outputHint.textContent = 'Wired and Bluetooth earphones are supported. Speakers are blocked.';
    }
  }

  /* ---------- AudioWorklet source (embedded so the page also works offline) ---------- */
  const WORKLET_SOURCE = `
class SpectralNoiseReducer {
  constructor(sr) {
    this.sr = sr;
    const target = Math.round(sr * 0.005333);
    let n = 128;
    while (n < target && n < 1024) n <<= 1;
    this.n = n;
    this.hop = n >> 1;
    this.bins = (n >> 1) + 1;
    this.hopSec = this.hop / sr;

    this.window = new Float64Array(n);
    for (let i = 0; i < n; i++) this.window[i] = Math.sqrt(0.5 - 0.5 * Math.cos(2 * Math.PI * i / n));
    this.cosTable = new Float64Array(n >> 1);
    this.sinTable = new Float64Array(n >> 1);
    for (let i = 0; i < (n >> 1); i++) {
      const a = 2 * Math.PI * i / n;
      this.cosTable[i] = Math.cos(a);
      this.sinTable[i] = Math.sin(a);
    }

    this.inFrame = new Float64Array(n);
    this.ola = new Float64Array(n);
    this.fifo = new Float64Array(n);
    this.re = new Float64Array(n);
    this.im = new Float64Array(n);
    this.power = new Float64Array(this.bins);
    this.smoothPower = new Float64Array(this.bins);
    this.min1 = new Float64Array(this.bins);
    this.min2 = new Float64Array(this.bins);
    this.noisePsd = new Float64Array(this.bins);
    this.prevClean = new Float64Array(this.bins);
    this.rawGain = new Float64Array(this.bins);
    this.smoothGain = new Float64Array(this.bins);

    this.alphaSmooth = Math.exp(-this.hopSec / 0.05);
    this.alphaNoiseDown = Math.exp(-this.hopSec / 0.18);
    this.alphaNoiseUp = Math.exp(-this.hopSec / 0.75);
    this.alphaMode = 1 - Math.exp(-this.hopSec / 0.08);
    this.subWindowFrames = Math.max(8, Math.round(0.5 / this.hopSec));
    this.eps = 1e-12;
    this.alphaDD = 0.95;
    this.xiMin = 0.002;
    this.xiMax = 1000;
    this.noiseBias = 1.6;
    this.reset();
  }

  reset() {
    this.inFrame.fill(0);
    this.ola.fill(0);
    this.fifo.fill(0);
    this.fifoHead = 0;
    this.fifoTail = 0;
    this.fifoCount = 0;
    this.inFill = 0;
    this.re.fill(0);
    this.im.fill(0);
    this.power.fill(0);
    this.smoothPower.fill(0);
    this.min1.fill(Infinity);
    this.min2.fill(Infinity);
    this.noisePsd.fill(0);
    this.prevClean.fill(0);
    this.rawGain.fill(1);
    this.smoothGain.fill(1);
    this.noiseInitialized = false;
    this.modeInitialized = false;
    this.subWindowCounter = 0;
    this.frameCount = 0;
    this.currentMaxAttenDb = 0;
    this.targetMaxAttenDb = 0;
  }

  processSample(x, mode) {
    if (mode < 0 || mode > 2) mode = 0;
    this.targetMaxAttenDb = mode === 2 ? 12 : (mode === 1 ? 8 : 0);
    if (!this.modeInitialized) {
      this.currentMaxAttenDb = this.targetMaxAttenDb;
      this.modeInitialized = true;
    }
    this.inFrame[this.inFill++] = x;
    if (this.inFill === this.n) {
      this.processFrame();
      this.inFrame.copyWithin(0, this.hop);
      this.inFill = this.hop;
    }
    if (this.fifoCount > 0) {
      const y = this.fifo[this.fifoHead];
      this.fifoHead++;
      if (this.fifoHead >= this.fifo.length) this.fifoHead = 0;
      this.fifoCount--;
      return y;
    }
    return 0;
  }

  processFrame() {
    const n = this.n;
    const hop = this.hop;
    const bins = this.bins;
    const re = this.re;
    const im = this.im;
    const win = this.window;
    const power = this.power;

    for (let i = 0; i < n; i++) {
      re[i] = this.inFrame[i] * win[i];
      im[i] = 0;
    }
    this.fft(false);
    for (let k = 0; k < bins; k++) power[k] = re[k] * re[k] + im[k] * im[k] + this.eps;

    if (!this.noiseInitialized) {
      for (let k = 0; k < bins; k++) {
        this.smoothPower[k] = power[k];
        this.min1[k] = power[k];
        this.min2[k] = power[k];
        this.noisePsd[k] = power[k] * this.noiseBias;
        this.prevClean[k] = power[k];
      }
      this.noiseInitialized = true;
      this.subWindowCounter = 0;
    } else {
      for (let k = 0; k < bins; k++) {
        const sp = this.alphaSmooth * this.smoothPower[k] + (1 - this.alphaSmooth) * power[k];
        this.smoothPower[k] = sp;
        if (sp < this.min1[k]) this.min1[k] = sp;
        const target = Math.min(this.min1[k], this.min2[k]) * this.noiseBias;
        const coeff = target < this.noisePsd[k] ? this.alphaNoiseDown : this.alphaNoiseUp;
        const updated = this.noisePsd[k] + (1 - coeff) * (target - this.noisePsd[k]);
        this.noisePsd[k] = updated > this.eps ? updated : this.eps;
      }
      this.subWindowCounter++;
      if (this.subWindowCounter >= this.subWindowFrames) {
        this.min2.set(this.min1);
        this.min1.set(this.smoothPower);
        this.subWindowCounter = 0;
      }
    }

    this.frameCount++;
    this.currentMaxAttenDb += (this.targetMaxAttenDb - this.currentMaxAttenDb) * this.alphaMode;
    const floorDb = this.currentMaxAttenDb;
    const floor = floorDb < 0.01 ? 1 : Math.pow(10, -floorDb / 20);
    const warmup = Math.min(1, (this.frameCount - 1) * this.hopSec / 0.5);

    for (let k = 0; k < bins; k++) {
      const npsd = this.noisePsd[k] + this.eps;
      const gamma = power[k] / npsd;
      let xi = this.alphaDD * (this.prevClean[k] / npsd)
        + (1 - this.alphaDD) * Math.max(gamma - 1, 0);
      if (xi < this.xiMin) xi = this.xiMin;
      else if (xi > this.xiMax) xi = this.xiMax;
      let g = Math.sqrt(xi / (1 + xi));
      if (g < floor) g = floor;
      else if (g > 1) g = 1;
      this.rawGain[k] = g;
    }

    for (let k = 0; k < bins; k++) {
      let g;
      if (k === 0) g = 0.75 * this.rawGain[0] + 0.25 * this.rawGain[1];
      else if (k === bins - 1) g = 0.25 * this.rawGain[k - 1] + 0.75 * this.rawGain[k];
      else g = 0.25 * this.rawGain[k - 1] + 0.5 * this.rawGain[k] + 0.25 * this.rawGain[k + 1];
      if (g < floor) g = floor;
      else if (g > 1) g = 1;
      const gOut = 1 - warmup * (1 - g);
      this.smoothGain[k] = gOut;
      this.prevClean[k] = gOut * gOut * power[k];
    }

    for (let k = 0; k < bins; k++) {
      re[k] *= this.smoothGain[k];
      im[k] *= this.smoothGain[k];
    }
    for (let k = 1; k < (n >> 1); k++) {
      re[n - k] = re[k];
      im[n - k] = -im[k];
    }
    im[0] = 0;
    im[n >> 1] = 0;
    this.fft(true);

    for (let i = 0; i < n; i++) this.ola[i] += re[i] * win[i];
    for (let i = 0; i < hop; i++) {
      this.fifo[this.fifoTail] = this.ola[i];
      this.fifoTail++;
      if (this.fifoTail >= this.fifo.length) this.fifoTail = 0;
      this.fifoCount++;
    }
    this.ola.copyWithin(0, hop);
    this.ola.fill(0, n - hop);
  }

  fft(inverse) {
    const n = this.n;
    const re = this.re;
    const im = this.im;
    for (let i = 1, j = 0; i < n; i++) {
      let bit = n >> 1;
      while ((j & bit) !== 0) {
        j ^= bit;
        bit >>= 1;
      }
      j ^= bit;
      if (i < j) {
        const tr = re[i]; re[i] = re[j]; re[j] = tr;
        const ti = im[i]; im[i] = im[j]; im[j] = ti;
      }
    }
    for (let len = 2; len <= n; len <<= 1) {
      const half = len >> 1;
      const step = n / len;
      for (let i = 0; i < n; i += len) {
        for (let j = 0; j < half; j++) {
          const idx = j * step;
          const wr = this.cosTable[idx];
          const wi = inverse ? this.sinTable[idx] : -this.sinTable[idx];
          const u = i + j;
          const v = u + half;
          const vr = re[v] * wr - im[v] * wi;
          const vi = re[v] * wi + im[v] * wr;
          re[v] = re[u] - vr;
          im[v] = im[u] - vi;
          re[u] += vr;
          im[u] += vi;
        }
      }
    }
    if (inverse) {
      for (let i = 0; i < n; i++) {
        re[i] /= n;
        im[i] /= n;
      }
    }
  }
}

class HearNearProcessor extends AudioWorkletProcessor {
  static get parameterDescriptors() {
    return [
      { name: 'gain', defaultValue: 1, minValue: 0.05, maxValue: 8, automationRate: 'k-rate' },
      { name: 'threshold', defaultValue: -22, minValue: -80, maxValue: 0, automationRate: 'k-rate' },
      { name: 'ratio', defaultValue: 2.6, minValue: 1, maxValue: 20, automationRate: 'k-rate' },
      { name: 'guard', defaultValue: 1, minValue: 0, maxValue: 1, automationRate: 'k-rate' },
      { name: 'noiseReduction', defaultValue: 1, minValue: 0, maxValue: 2, automationRate: 'k-rate' }
    ];
  }

  constructor() {
    super();
    this.sr = sampleRate;
    this.nr = new SpectralNoiseReducer(this.sr);
    this.rmsPower = 1e-12;
    this.compGain = 1;
    this.mainGain = 1;
    this.guardGain = 1;
    this.guardTarget = 1;
    this.loudMs = 0;
    this.holdMs = 0;
    this.guardActive = false;
    this.reportedGuard = false;

    this.gainCoeff = 1 - Math.exp(-1 / (0.015 * this.sr));
    this.rmsCoeff = 1 - Math.exp(-1 / (0.015 * this.sr));
    this.attackCoeff = 1 - Math.exp(-1 / (0.005 * this.sr));
    this.releaseCoeff = 1 - Math.exp(-1 / (0.12 * this.sr));
    this.guardAttackCoeff = 1 - Math.exp(-1 / (0.0015 * this.sr));
    this.guardReleaseCoeff = 1 - Math.exp(-1 / (0.8 * this.sr));

    this.kneeDb = 8;
    this.guardDuckGain = 0.251;   // about -12 dB
    this.ceil = 0.89;             // about -1 dBFS absolute ceiling
    this.softKnee = 0.58;
  }

  softLimit(x) {
    const ax = Math.abs(x);
    if (ax <= this.softKnee) return x;
    const room = this.ceil - this.softKnee;
    const mapped = this.softKnee + room * Math.tanh((ax - this.softKnee) / room);
    return x < 0 ? -mapped : mapped;
  }

  process(inputs, outputs, parameters) {
    const input = inputs[0];
    const output = outputs[0];
    if (!output || output.length === 0) return true;
    const out = output[0];
    const src = input && input.length ? input[0] : null;
    const n = out.length;

    const gainTarget = parameters.gain[0];
    const thresholdDb = parameters.threshold[0];
    const ratio = Math.max(1, parameters.ratio[0]);
    const guardOn = parameters.guard[0] >= 0.5;
    const nrMode = Math.round(parameters.noiseReduction ? parameters.noiseReduction[0] : 0);
    const slope = 1 - 1 / ratio;
    const halfKnee = this.kneeDb / 2;

    // Howl / very-loud-sound guard: sustained raw microphone level near full scale.
    let rawSq = 0;
    if (src) {
      for (let i = 0; i < n; i++) rawSq += src[i] * src[i];
    }
    const rawDb = 10 * Math.log10(rawSq / n + 1e-12);
    const blockMs = (n * 1000) / this.sr;
    if (!guardOn) {
      this.loudMs = 0;
      this.holdMs = 0;
      this.guardTarget = 1;
      this.guardActive = false;
    } else {
      if (rawDb > -7) this.loudMs += blockMs;
      else this.loudMs = Math.max(0, this.loudMs - 2 * blockMs);
      if (this.loudMs >= 120) {
        this.loudMs = 0;
        this.holdMs = 300;
      }
      if (this.holdMs > 0) {
        this.guardTarget = this.guardDuckGain;
        this.holdMs = Math.max(0, this.holdMs - blockMs);
        this.guardActive = true;
      } else {
        this.guardTarget = 1;
        this.guardActive = false;
      }
    }
    if (this.guardActive !== this.reportedGuard) {
      this.reportedGuard = this.guardActive;
      this.port.postMessage({ guard: this.guardActive });
    }

    for (let i = 0; i < n; i++) {
      const raw = src ? src[i] : 0;
      let x = this.nr.processSample(raw, nrMode);

      this.mainGain += (gainTarget - this.mainGain) * this.gainCoeff;
      x *= this.mainGain;

      // Wide-dynamic-range compression: more gain for soft sounds, less for loud ones.
      this.rmsPower += this.rmsCoeff * (x * x - this.rmsPower);
      const levelDb = 10 * Math.log10(this.rmsPower + 1e-12);
      const over = levelDb - thresholdDb;
      let reductionDb = 0;
      if (over >= halfKnee) {
        reductionDb = slope * over;
      } else if (over > -halfKnee) {
        const t = over + halfKnee;
        reductionDb = slope * t * t / (2 * this.kneeDb);
      }
      const target = Math.pow(10, -reductionDb / 20);
      this.compGain += (target - this.compGain) * (target < this.compGain ? this.attackCoeff : this.releaseCoeff);
      x *= this.compGain;

      this.guardGain += (this.guardTarget - this.guardGain) * (this.guardTarget < this.guardGain ? this.guardAttackCoeff : this.guardReleaseCoeff);
      x *= this.guardGain;

      out[i] = this.softLimit(x);
    }
    return true;
  }
}
registerProcessor('hearnear-processor', HearNearProcessor);
`;

  function getWorkletUrl() {
    if (!workletUrl) {
      workletUrl = URL.createObjectURL(new Blob([WORKLET_SOURCE], { type: 'application/javascript' }));
    }
    return workletUrl;
  }

  /* ---------- audio graph ---------- */
  async function openMicrophone() {
    const base = {
      echoCancellation: false,
      noiseSuppression: false,
      autoGainControl: false,
      channelCount: { ideal: 1 }
    };
    if (state.micId) {
      try {
        return await navigator.mediaDevices.getUserMedia({
          audio: Object.assign({}, base, { deviceId: { exact: state.micId } }),
          video: false
        });
      } catch (err) {
        // The remembered microphone may have been unplugged; fall back to default.
        if (err && (err.name === 'OverconstrainedError' || err.name === 'NotFoundError')) {
          state.micId = '';
          saveState();
          return navigator.mediaDevices.getUserMedia({ audio: base, video: false });
        }
        throw err;
      }
    }
    return navigator.mediaDevices.getUserMedia({ audio: base, video: false });
  }

  async function buildGraph(ctx, stream) {
    await ctx.audioWorklet.addModule(getWorkletUrl());
    const p = PROFILES[state.profile];

    const source = ctx.createMediaStreamSource(stream);

    const highpass = ctx.createBiquadFilter();
    highpass.type = 'highpass';
    highpass.frequency.value = 80;
    highpass.Q.value = 0.7071;

    const lowShelf = ctx.createBiquadFilter();
    lowShelf.type = 'lowshelf';
    lowShelf.frequency.value = 350;
    lowShelf.gain.value = p.lowShelfDb;

    const highShelf = ctx.createBiquadFilter();
    highShelf.type = 'highshelf';
    highShelf.frequency.value = 2200;
    highShelf.gain.value = p.highShelfDb;

    const presence = ctx.createBiquadFilter();
    presence.type = 'peaking';
    presence.frequency.value = 3000;
    presence.Q.value = 1.0;
    presence.gain.value = p.presenceDb;

    const processor = new AudioWorkletNode(ctx, 'hearnear-processor', {
      numberOfInputs: 1,
      numberOfOutputs: 1,
      outputChannelCount: [1],
      channelCount: 1,
      channelCountMode: 'explicit',
      channelInterpretation: 'speakers',
      parameterData: {
        gain: dbToLin(state.gainDb),
        threshold: p.thresholdDb,
        ratio: p.ratio,
        guard: state.guard ? 1 : 0,
        noiseReduction: state.noiseReduction
      }
    });

    const analyser = ctx.createAnalyser();
    analyser.fftSize = 1024;
    analyser.smoothingTimeConstant = 0;

    source.connect(highpass);
    highpass.connect(lowShelf);
    lowShelf.connect(highShelf);
    highShelf.connect(presence);
    presence.connect(processor);
    processor.connect(ctx.destination);
    source.connect(analyser);

    const nodes = { source, highpass, lowShelf, highShelf, presence, processor, analyser };
    processor.port.onmessage = (event) => {
      if (!runtime || runtime.nodes.processor !== processor) return;
      if (event.data && typeof event.data.guard === 'boolean') {
        runtime.guardActive = event.data.guard;
        el.guardPill.hidden = !event.data.guard;
      }
    };
    return nodes;
  }

  function applyAudioParams() {
    if (!runtime) return;
    const p = PROFILES[state.profile];
    const now = runtime.ctx.currentTime;
    const n = runtime.nodes;
    const tc = 0.035;
    n.lowShelf.gain.setTargetAtTime(p.lowShelfDb, now, tc);
    n.highShelf.gain.setTargetAtTime(p.highShelfDb, now, tc);
    n.presence.gain.setTargetAtTime(p.presenceDb, now, tc);
    n.processor.parameters.get('gain').setTargetAtTime(dbToLin(state.gainDb), now, 0.02);
    n.processor.parameters.get('threshold').setTargetAtTime(p.thresholdDb, now, tc);
    n.processor.parameters.get('ratio').setTargetAtTime(p.ratio, now, tc);
    n.processor.parameters.get('guard').setValueAtTime(state.guard ? 1 : 0, now);
    if (n.processor.parameters.has('noiseReduction')) {
      n.processor.parameters.get('noiseReduction').setValueAtTime(state.noiseReduction, now);
    }
    if (!state.guard) {
      el.guardPill.hidden = true;
      runtime.guardActive = false;
    }
  }

  async function applyOutput(ctx) {
    if (!state.outputId || typeof ctx.setSinkId !== 'function') return true;
    try {
      await ctx.setSinkId(state.outputId);
      return true;
    } catch (_) {
      return false;
    }
  }

  function updateTechInfo(ctx, stream, sinkOk, addedDelayMs) {
    const track = stream.getAudioTracks()[0];
    const s = (track && track.getSettings) ? track.getSettings() : {};
    const rate = ctx.sampleRate ? (ctx.sampleRate / 1000).toFixed(1) + ' kHz' : 'unknown rate';
    const base = Number.isFinite(ctx.baseLatency) ? ctx.baseLatency : null;
    const out = Number.isFinite(ctx.outputLatency) ? ctx.outputLatency : null;
    const nrLabels = ['off', 'light', 'strong'];
    const parts = [`${rate} · custom WDRC + NR ${nrLabels[state.noiseReduction] || 'light'} + soft limiter`];
    if (base !== null) parts.push(`engine base ${Math.round(base * 1000)} ms${out !== null ? ` + output ${Math.round(out * 1000)} ms` : ''} (phone hardware adds more)`);
    parts.push(`mic: ${labelOf(track, 'default')}`);
    parts.push(`echo cancellation ${s.echoCancellation === false ? 'off' : 'requested off'}`);
    if (addedDelayMs > 40) parts.push(`setup took ${Math.round(addedDelayMs)} ms`);
    if (state.outputId && !sinkOk) parts.push('selected output was not applied by this browser');
    el.techInfo.textContent = 'Audio engine: ' + parts.join(' · ');
  }

  function startMeter() {
    stopMeter();
    lastMeterUpdate = performance.now();
    meterTimer = window.setInterval(() => {
      if (!running || !runtime) return;
      const now = performance.now();
      const dt = Math.min(250, Math.max(0, now - lastMeterUpdate));
      lastMeterUpdate = now;
      try {
        const data = new Float32Array(runtime.nodes.analyser.fftSize);
        runtime.nodes.analyser.getFloatTimeDomainData(data);
        let sum = 0;
        for (let i = 0; i < data.length; i++) sum += data[i] * data[i];
        const rms = Math.sqrt(sum / data.length);
        const db = 20 * Math.log10(rms + 1e-9);
        const norm = clamp((db + 58) / 50, 0, 1);
        el.levelFill.style.transform = `scaleX(${norm.toFixed(3)})`;
        el.levelMeter.setAttribute('aria-label', `Input level ${Math.round(db)} dBFS`);
        if (runtime.guardActive && dt > 0) {
          // Guard state itself is driven inside the audio worklet; nothing else needed here.
        }
      } catch (_) { /* meter is cosmetic; never break audio for it */ }
    }, 55);
  }
  function stopMeter() {
    if (meterTimer !== null) {
      clearInterval(meterTimer);
      meterTimer = null;
    }
  }

  /* ---------- start / stop ---------- */
  function describeError(err) {
    const name = err && err.name ? err.name : '';
    if (err && err.message && String(err.message).startsWith('HN:')) {
      const code = String(err.message).slice(3);
      if (code === 'speaker') {
        return 'Connect wired earphones or Bluetooth earbuds first. Phone speaker output is blocked to prevent feedback.';
      }
      if (code === 'output') {
        return 'The selected earphone output could not be used. Reconnect it and tap Start again.';
      }
      if (code === 'suspended') {
        return 'The browser paused audio before it could start. Tap “Start listening” again, and keep the page in the foreground.';
      }
      if (code === 'worklet') {
        return 'This browser blocked the audio processor. Try a current Chrome, Edge, or Safari, or use the native Android app.';
      }
    }
    if (name === 'NotAllowedError' || name === 'SecurityError') {
      return 'Microphone permission was blocked. Allow microphone access for this page in your browser settings, then tap Start again.';
    }
    if (name === 'NotFoundError' || name === 'DevicesNotFoundError') {
      return 'No microphone was found on this device.';
    }
    if (name === 'NotReadableError' || name === 'TrackStartError') {
      return 'The microphone is busy in another app. Close other recording or call apps and try again.';
    }
    if (name === 'OverconstrainedError' || name === 'ConstraintNotSatisfiedError') {
      return 'The selected microphone is unavailable. Tap Start again to use the default microphone.';
    }
    return 'Could not start listening. ' + (err && err.message ? err.message : 'Please close other audio apps and try again.');
  }

  function setBusy(value) {
    busy = value;
    updateToggleUi();
  }

  async function start() {
    if (running || busy) return;
    hideMessage();
    const supportError = audioSupportError();
    if (supportError) {
      showMessage(supportError, 'error');
      return;
    }

    setBusy(true);
    const startedAt = performance.now();
    let stream = null;
    let ctx = null;
    let nodes = null;
    let sinkOk = true;

    try {
      const requestedMicId = state.micId;
      stream = await openMicrophone();
      let track = stream.getAudioTracks()[0];
      if (!track) {
        const e = new Error('No audio track'); e.name = 'NotFoundError'; throw e;
      }
      const requestCleanInput = async (t) => {
        // Ask the browser to turn off call-style processing; some browsers ignore this.
        try {
          await t.applyConstraints({ echoCancellation: false, noiseSuppression: false, autoGainControl: false });
        } catch (_) { /* optional */ }
      };
      await requestCleanInput(track);

      await refreshDevices();

      // First permission often reveals the device names. If HearNear has just
      // discovered which microphone is the phone's built-in one, but the browser
      // handed us a different (possibly earphone) microphone, switch before any
      // sound is played — an earphone mic right next to the earphones feeds back.
      const newlySelected = !!state.micId && state.micId !== requestedMicId;
      if (newlySelected) {
        let settings = {};
        try { settings = track.getSettings ? track.getSettings() : {}; } catch (_) {}
        const trackId = settings.deviceId || '';
        const label = track.label || '';
        const looksLikeHeadset = /headset|earphone|earbud|wired|usb|bluetooth/i.test(label)
          && !/built.?in|internal|phone/i.test(label);
        const wrongDevice = !!trackId && trackId !== state.micId;
        if (wrongDevice || looksLikeHeadset || !trackId) {
          try {
            const replacement = await openMicrophone();
            const replacementTrack = replacement.getAudioTracks()[0];
            if (replacementTrack) {
              try { stream.getTracks().forEach((t) => t.stop()); } catch (_) {}
              stream = replacement;
              track = replacementTrack;
              await requestCleanInput(track);
              await refreshDevices();
            } else {
              replacement.getTracks().forEach((t) => t.stop());
            }
          } catch (_) { /* keep the original stream */ }
        }
      }

      const verdict = outputVerdict(lastKnownOutputs);
      if (verdict.blocked) {
        const e = new Error('HN:speaker'); throw e;
      }
      if (verdict.accepted) markCheckReady(verdict);

      ctx = new AudioContext({ latencyHint: 'interactive' });
      if (state.outputId) {
        sinkOk = await applyOutput(ctx);
        if (!sinkOk) {
          const e = new Error('HN:output'); throw e;
        }
      }
      try {
        nodes = await buildGraph(ctx, stream);
      } catch (e) {
        const err = new Error('HN:worklet'); err.name = 'NotSupportedError'; throw err;
      }
      if (ctx.state === 'suspended') {
        try { await ctx.resume(); } catch (_) { /* handled below */ }
      }
      if (ctx.state !== 'running') {
        const e = new Error('HN:suspended'); throw e;
      }

      runtime = {
        ctx,
        stream,
        nodes,
        guardActive: false,
        startedAt,
        track,
        outputId: state.outputId
      };
      track.addEventListener('ended', () => {
        if (running && runtime && runtime.track === track) {
          stop('The microphone stopped, so listening was stopped.', 'error');
        }
      });

      running = true;
      setBusy(false);
      updateToggleUi();
      el.liveCard.hidden = false;
      el.levelFill.style.transform = 'scaleX(0)';
      el.liveRoute.textContent = liveRouteText(verdict);
      startMeter();
      updateTechInfo(ctx, stream, sinkOk, performance.now() - startedAt);
      hideMessage();
    } catch (err) {
      // Clean up anything partially created.
      if (nodes) {
        try { nodes.source.disconnect(); } catch (_) {}
        try { nodes.processor.disconnect(); } catch (_) {}
      }
      if (stream) {
        try { stream.getTracks().forEach((t) => t.stop()); } catch (_) {}
      }
      if (ctx) {
        try { ctx.close(); } catch (_) {}
      }
      resetCheckCard();
      setBusy(false);
      showMessage(describeError(err), 'error');
    }
  }

  function markCheckReady(verdict) {
    const title = verdict.wireless ? 'Bluetooth earbuds connected' : 'Earphones connected';
    const detail = verdict.wireless
      ? `${verdict.label} · Delay may be noticeable`
      : `${verdict.label} selected`;
    setCheckCard('ok', title, detail);
  }

  function stop(message, kind) {
    stopMeter();
    const rt = runtime;
    runtime = null;
    running = false;
    busy = false;

    if (rt) {
      try { rt.track.removeEventListener('ended', () => {}); } catch (_) {}
      try { rt.stream.getTracks().forEach((t) => t.stop()); } catch (_) {}
      try { rt.nodes.source.disconnect(); } catch (_) {}
      try { rt.nodes.processor.disconnect(); } catch (_) {}
      try { rt.nodes.processor.port.onmessage = null; } catch (_) {}
      try { rt.nodes.analyser.disconnect(); } catch (_) {}
      try { rt.ctx.close(); } catch (_) {}
    }

    resetLiveUi();
    resetCheckCard();
    updateToggleUi();
    refreshDevices();
    if (message) showMessage(message, kind || 'info');
  }

  /* ---------- control handlers ---------- */
  function changeGain(delta) {
    const next = clamp(state.gainDb + delta, MIN_GAIN, MAX_GAIN);
    if (next === state.gainDb) return;
    state.gainDb = next;
    saveState();
    updateGainUi();
    applyAudioParams();
  }

  function chooseProfile(name) {
    if (!PROFILES[name]) return;
    state.profile = name;
    state.gainDb = PROFILES[name].baseGainDb;
    saveState();
    updateControlsUi();
    applyAudioParams();
  }

  function onGuardToggle() {
    state.guard = el.guardToggle.checked;
    saveState();
    applyAudioParams();
  }

  function chooseNoiseReduction(mode) {
    if (mode < 0 || mode > 2 || mode === state.noiseReduction) return;
    state.noiseReduction = mode;
    saveState();
    updateControlsUi();
    applyAudioParams();
    if (running && runtime) {
      const nrLabels = ['off', 'light', 'strong'];
      el.techInfo.textContent = el.techInfo.textContent.replace(/NR (off|light|strong)/, `NR ${nrLabels[mode]}`);
    }
  }

  async function onMicChange() {
    const wasRunning = running;
    state.micId = el.micSelect.value || '';
    saveState();
    if (wasRunning) {
      stop();
      await start();
      if (running) showMessage('Microphone changed. Listening restarted.', 'info');
    }
  }

  async function onOutputChange() {
    const previous = state.outputId;
    const next = el.outputSelect.value || '';
    hideMessage();
    if (next) {
      const savedOutput = state.outputId;
      state.outputId = next;
      const verdict = outputVerdict(lastKnownOutputs);
      state.outputId = savedOutput;
      if (verdict.blocked) {
        el.outputSelect.value = previous;
        showMessage('That output is a speaker. Choose earphones to prevent feedback.', 'error');
        return;
      }
    }
    state.outputId = next;
    saveState();
    if (!runtime) return;
    const verdict = outputVerdict(lastKnownOutputs);
    if (!state.outputId) {
      // Let the browser return to its default route, if it supports sink selection.
      if (typeof runtime.ctx.setSinkId === 'function') {
        try { await runtime.ctx.setSinkId(''); } catch (_) {}
      }
      runtime.outputId = '';
      el.liveRoute.textContent = liveRouteText(verdict);
      return;
    }
    const ok = await applyOutput(runtime.ctx);
    if (ok) {
      runtime.outputId = state.outputId;
      el.liveRoute.textContent = liveRouteText(verdict);
      return;
    }
    state.outputId = previous;
    el.outputSelect.value = previous;
    saveState();
    showMessage('This browser could not switch the output. Sound is still following the previous audio route.', 'info');
  }

  function bindEvents() {
    el.toggleBtn.addEventListener('click', () => {
      if (running) stop(); else start();
    });
    el.softerBtn.addEventListener('click', () => changeGain(-1));
    el.louderBtn.addEventListener('click', () => changeGain(+1));
    profileButtons.forEach((btn) => {
      btn.addEventListener('click', () => chooseProfile(btn.dataset.profile));
    });
    noiseButtons.forEach((btn) => {
      btn.addEventListener('click', () => chooseNoiseReduction(Number(btn.dataset.nr)));
    });
    el.guardToggle.addEventListener('change', onGuardToggle);
    el.micSelect.addEventListener('change', onMicChange);
    el.outputSelect.addEventListener('change', onOutputChange);

    if (navigator.mediaDevices && navigator.mediaDevices.addEventListener) {
      navigator.mediaDevices.addEventListener('devicechange', () => {
        refreshDevices().then(() => {
          if (!running || !runtime) return;
          const track = runtime.track;
          if (track && track.readyState === 'ended') {
            stop('The selected microphone was disconnected.', 'error');
            return;
          }
          if (runtime.outputId && state.outputId !== runtime.outputId) {
            stop('The earphone output was disconnected, so listening stopped. Reconnect and tap Start again.', 'error');
            return;
          }
          const verdict = outputVerdict(lastKnownOutputs);
          if (verdict.blocked) {
            stop('Sound moved to a phone speaker, so listening stopped to prevent feedback. Connect earphones and tap Start again.', 'error');
          }
        });
      });
    }

    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'hidden' && running) {
        stop('Listening stopped when this page went to the background. Tap Start to listen again.', 'info');
      }
    });

    window.addEventListener('pagehide', () => {
      if (running) stop();
    });
  }

  /* ---------- install prompt + service worker ---------- */
  function setupInstall() {
    window.addEventListener('beforeinstallprompt', (event) => {
      event.preventDefault();
      deferredInstallPrompt = event;
      el.installBtn.hidden = false;
    });
    el.installBtn.addEventListener('click', async () => {
      if (!deferredInstallPrompt) return;
      deferredInstallPrompt.prompt();
      try { await deferredInstallPrompt.userChoice; } catch (_) {}
      deferredInstallPrompt = null;
      el.installBtn.hidden = true;
    });
    window.addEventListener('appinstalled', () => {
      deferredInstallPrompt = null;
      el.installBtn.hidden = true;
    });
  }

  function registerServiceWorker() {
    if (!('serviceWorker' in navigator)) return;
    if (!/^https?:$/.test(location.protocol)) return;
    window.addEventListener('load', () => {
      navigator.serviceWorker.register('sw.js').catch(() => { /* offline support is optional */ });
    });
  }

  /* ---------- boot ---------- */
  function init() {
    resetCheckCard();
    resetLiveUi();
    updateControlsUi();
    updateToggleUi();
    bindEvents();
    setupInstall();
    registerServiceWorker();
    refreshDevices();
    if (!window.isSecureContext || !supportsMic() || !supportsWorklet()) {
      // Keep the page inspectable, but explain when the person tries to start.
      el.techInfo.textContent = 'Audio engine: waiting to start. ' + (audioSupportError() ? 'Microphone is unavailable in this preview.' : '');
    }
  }

  init();
})();
