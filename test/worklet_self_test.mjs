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
    guard: [params.guard ?? 0]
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
