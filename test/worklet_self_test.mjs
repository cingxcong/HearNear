// Runs the browser AudioWorklet DSP source in Node with a minimal Web Audio
// shim. No dependencies:  node test/worklet_self_test.mjs
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const appSource = fs.readFileSync(path.join(here, '..', 'web', 'app.js'), 'utf8');
const match = appSource.match(/const WORKLET_SOURCE = `([\s\S]*?)`;/);
if (!match) throw new Error('WORKLET_SOURCE not found in app.js');
const workletSource = match[1];

const SR = 48000;
let ProcessorClass = null;
const sandbox = {
  sampleRate: SR,
  AudioWorkletProcessor: class {
    constructor() { this.port = { postMessage: (msg) => this._messages.push(msg), onmessage: null }; this._messages = []; }
  },
  registerProcessor(name, cls) { if (name !== 'hearnear-processor') throw new Error('unexpected processor name'); ProcessorClass = cls; },
  Math, Number, Object
};
vm.runInNewContext(workletSource, sandbox, { filename: 'hearnear-worklet.js' });
if (!ProcessorClass) throw new Error('processor did not register');

function makeProcessor(params) {
  const proc = new ProcessorClass();
  proc._params = {
    gain: [params.gain ?? 1],
    threshold: [params.threshold ?? -22],
    ratio: [params.ratio ?? 2.6],
    guard: [params.guard ?? 0],
    noiseReduction: [params.noiseReduction ?? 0]
  };
  return proc;
}

function run(proc, input, params) {
  const out = new Float32Array(input.length);
  for (let pos = 0; pos < input.length; pos += 128) {
    const n = Math.min(128, input.length - pos);
    const inBlock = [[new Float32Array(n)]];
    const outBlock = [[new Float32Array(n)]];
    for (let i = 0; i < n; i++) inBlock[0][0][i] = input[pos + i];
    proc.process(inBlock, outBlock, proc._params);
    for (let i = 0; i < n; i++) out[pos + i] = outBlock[0][0][i];
  }
  return out;
}

function sine(freq, amp, seconds) {
  const n = Math.round(SR * seconds);
  const x = new Float32Array(n);
  for (let i = 0; i < n; i++) x[i] = amp * Math.sin(2 * Math.PI * freq * i / SR);
  return x;
}

// Deterministic broadband noise for repeatable noise-reduction checks.
function lcgNoise(seconds, rmsDbfs) {
  const n = Math.round(SR * seconds);
  const x = new Float32Array(n);
  let seed = 0x12345678;
  for (let i = 0; i < n; i++) {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
    x[i] = seed / 2147483648 - 1;
  }
  let sum = 0;
  for (let i = 0; i < n; i++) sum += x[i] * x[i];
  const gain = Math.pow(10, rmsDbfs / 20) / Math.sqrt(sum / n);
  for (let i = 0; i < n; i++) x[i] *= gain;
  return x;
}

// Syllable-like harmonic bursts separated by gaps, so speech and noise-only
// sections can be measured independently.
function speechLike(seconds, rmsDbfs) {
  const n = Math.round(SR * seconds);
  const x = new Float32Array(n);
  const starts = [0.35, 0.85, 1.35, 1.85, 2.35];
  for (let i = 0; i < n; i++) {
    const t = i / SR;
    let env = 0;
    for (const st of starts) {
      const d = t - st;
      if (d > 0 && d < 0.32) env = Math.max(env, Math.sin(Math.PI * d / 0.32));
    }
    if (env <= 0) continue;
    let v = 0;
    for (let h = 1; h <= 24; h++) {
      const f = h * 130;
      const w = 0.25
        + Math.exp(-Math.pow((f - 650) / 280, 2))
        + 0.7 * Math.exp(-Math.pow((f - 1700) / 380, 2))
        + 0.45 * Math.exp(-Math.pow((f - 2700) / 420, 2));
      v += w * Math.sin(2 * Math.PI * f * t + h * 0.6);
    }
    x[i] = env * v;
  }
  let sum = 0;
  for (let i = 0; i < n; i++) sum += x[i] * x[i];
  const gain = Math.pow(10, rmsDbfs / 20) / Math.sqrt(sum / n);
  for (let i = 0; i < n; i++) x[i] *= gain;
  return x;
}

const rms = (arr, from = 0, to = arr.length) => {
  let s = 0;
  for (let i = from; i < to; i++) s += arr[i] * arr[i];
  return Math.sqrt(s / (to - from));
};
const toDb = (v) => 20 * Math.log10(v + 1e-15);
function segmentRms(arr, segments) {
  let power = 0;
  for (const [a, b] of segments) {
    const r = rms(arr, Math.round(a * SR), Math.round(b * SR));
    power += r * r;
  }
  return Math.sqrt(power / segments.length);
}

const rmsDb = (arr, from = 0, to = arr.length) => {
  let s = 0;
  for (let i = from; i < to; i++) s += arr[i] * arr[i];
  return 10 * Math.log10(s / (to - from) + 1e-15);
};
const peak = (arr) => arr.reduce((m, v) => Math.max(m, Math.abs(v)), 0);

let failures = 0;
function check(name, ok, detail) {
  console.log(`${ok ? 'ok  ' : 'FAIL'}  ${name}${detail ? ' — ' + detail : ''}`);
  if (!ok) failures++;
}

// 1. Low-level transparency when there is no gain and no compression.
{
  const proc = makeProcessor({ gain: 1, threshold: 0, ratio: 1, guard: 0 });
  const x = sine(1000, 0.05, 0.6);
  const y = run(proc, x);
  const delta = rmsDb(y, 14400) - rmsDb(x, 14400);
  check('quiet signal passes at unity gain', Math.abs(delta) < 0.35, `${delta.toFixed(2)} dB`);
}

// 1b. Spectral noise reduction is conservative: steady noise is attenuated by
// a bounded amount, Off is transparent, and speech-like bursts in noise gain SNR.
{
  const neutral = { gain: 1, threshold: 0, ratio: 1, guard: 0 };
  const noise = lcgNoise(3, -30);
  const noiseDb = toDb(rms(noise, SR * 1.5, SR * 2.8));
  const noiseDelta = {};
  for (const mode of [0, 1, 2]) {
    const y = run(makeProcessor({ ...neutral, noiseReduction: mode }), noise);
    noiseDelta[mode] = toDb(rms(y, SR * 1.5, SR * 2.8)) - noiseDb;
  }
  check('noise reduction: Off leaves steady noise unchanged',
    Math.abs(noiseDelta[0]) < 0.25, `${noiseDelta[0].toFixed(2)} dB`);
  check('noise reduction: Light attenuates steady noise without boosting',
    noiseDelta[1] < -3.0 && noiseDelta[1] > -9.0, `${noiseDelta[1].toFixed(2)} dB`);
  check('noise reduction: Strong attenuates more than Light, within the 12 dB floor',
    noiseDelta[2] < noiseDelta[1] - 0.8 && noiseDelta[2] > -12.5, `${noiseDelta[2].toFixed(2)} dB`);

  const noise2 = lcgNoise(3, -32);
  const speech = speechLike(3, -25);
  const mix = new Float32Array(noise2.length);
  for (let i = 0; i < mix.length; i++) mix[i] = noise2[i] + speech[i];
  const speechSegs = [[0.35, 0.67], [0.85, 1.17], [1.35, 1.67], [1.85, 2.17], [2.35, 2.67]];
  const gapSegs = [[0.75, 0.83], [1.25, 1.33], [1.75, 1.83], [2.25, 2.33], [2.75, 2.9]];
  const speechInDb = toDb(segmentRms(mix, speechSegs));
  const noiseInDb = toDb(segmentRms(mix, gapSegs));
  const snrGain = {};
  const speechDelta = {};
  let gapsBoosted = false;
  for (const mode of [1, 2]) {
    const y = run(makeProcessor({ ...neutral, noiseReduction: mode }), mix);
    const speechOutDb = toDb(segmentRms(y, speechSegs));
    const noiseOutDb = toDb(segmentRms(y, gapSegs));
    speechDelta[mode] = speechOutDb - speechInDb;
    const gapDelta = noiseOutDb - noiseInDb;
    snrGain[mode] = (speechOutDb - noiseOutDb) - (speechInDb - noiseInDb);
    if (gapDelta > 0.2) gapsBoosted = true;
  }
  check('noise reduction: Light improves speech-to-noise ratio in steady noise',
    snrGain[1] > 2.5 && snrGain[1] < 10.0, `+${snrGain[1].toFixed(2)} dB SNR`);
  check('noise reduction: Strong improves SNR more than Light',
    snrGain[2] > snrGain[1] + 0.5 && snrGain[2] < 12.0, `+${snrGain[2].toFixed(2)} dB SNR`);
  check('noise reduction: speech-like bursts are largely preserved',
    speechDelta[1] > -3.0 && speechDelta[2] > -3.0,
    `Light ${speechDelta[1].toFixed(2)} dB, Strong ${speechDelta[2].toFixed(2)} dB`);
  check('noise reduction: never boosts noise-only gaps', !gapsBoosted);
}

// 2. Every setting stays inside the digital ceiling and stays finite.
{
  let worst = 0, bad = false;
  const freqs = [120, 1000, 3000, 7000];
  const amps = [0.02, 0.2, 0.69, 0.99];
  for (const gain of [0.5, 1, 2, 3.98]) {
    for (const threshold of [-30, -22, -14]) {
      for (const ratio of [1, 2.6, 8]) {
        for (const guard of [0, 1]) {
          for (const f of freqs) {
            for (const amp of amps) {
              const proc = makeProcessor({ gain, threshold, ratio, guard });
              const y = run(proc, sine(f, amp, 0.22));
              const p = peak(y);
              worst = Math.max(worst, p);
              if (!Number.isFinite(p) || p > 0.89 + 1e-6) bad = true;
            }
          }
        }
      }
    }
  }
  check('ceiling holds across gain/compressor/guard/frequency sweep', !bad, `worst peak ${worst.toFixed(4)} (limit 0.89)`);
}

// 3. Howl guard engages after sustained near-full-scale input and ducks the output.
{
  const loud = sine(1000, 0.7, 0.5);
  const base = { gain: 3.98, threshold: -24, ratio: 3, guard: 1 };
  const guarded = makeProcessor(base);
  const unguarded = makeProcessor({ ...base, guard: 0 });
  const yg = run(guarded, loud);
  const yu = run(unguarded, loud);
  const guardMsgs = guarded._messages.filter((m) => m.guard === true).length;
  const at = (sec) => Math.round(sec * SR);
  const ducked = rmsDb(yg, at(0.42), at(0.5)) - rmsDb(yu, at(0.42), at(0.5));
  check('guard posts active message', guardMsgs >= 1, `${guardMsgs} message(s)`);
  check('guard ducks loud input after ~120 ms', ducked < -6, `${ducked.toFixed(1)} dB after 420 ms`);
  check('guard still respects ceiling', peak(yg) <= 0.89 + 1e-6, `peak ${peak(yg).toFixed(4)}`);

  // Release: quiet input after the 300 ms hold should recover toward unity.
  const quiet = sine(1000, 0.01, 1.3);
  const yq = run(guarded, quiet);
  const releaseMsgs = guarded._messages.filter((m) => m.guard === false).length;
  const early = rmsDb(yq, 0, at(0.1));
  const late = rmsDb(yq, at(1.0), at(1.3));
  check('guard releases after a quiet second', releaseMsgs >= 1 && late - early > 5, `early ${early.toFixed(1)} dB -> late ${late.toFixed(1)} dB, ${releaseMsgs} release message(s)`);
}

console.log(failures ? `FAILED: ${failures} check(s)` : 'ALL WORKLET CHECKS PASSED');
process.exit(failures ? 1 : 0);
