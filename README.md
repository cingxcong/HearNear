# HearNear

A private, on-device listening companion that turns a phone and **wired earphones or Bluetooth earbuds** into a simple listening aid for nearby conversations.

HearNear is made for an older parent with **mild** hearing difficulty: one large Start/Stop button, big −/+ loudness controls, three sound styles, a live input meter, and concise safety guidance. The phone's own microphone does the listening, and everything is processed on the phone. Nothing is recorded, stored, or uploaded.

> **Important:** HearNear is a personal listening aid, **not a hearing aid and not a medical device**. It does not replace a hearing test or an audiologist/ENT evaluation. See [Safety and limits](#safety-and-limits).

**Latest release:** [HearNear 1.1.0](https://github.com/cingxcong/HearNear/releases/latest) · **Repository:** [cingxcong/HearNear](https://github.com/cingxcong/HearNear)

---

## What changed in 1.1.0

- **Bluetooth earbuds are now supported** alongside wired earphones (A2DP and LE Audio outputs). The phone's built-in microphone is still used, and the phone speaker is still blocked.
- **Redesigned, minimal interface** in both the native Android app and the web PWA: output status, Start/Stop, live meter, loudness, sound style, guard, and a short safety note — no tips or footer clutter.
- **Safer routing:** the native app stays silent until Android confirms the output is on earphones (wired or Bluetooth), then opens the audio; it stops if the output disconnects or moves to the speaker.
- **Clear Bluetooth expectation:** Bluetooth output shows "Delay may be noticeable." Wired earphones remain the lowest-delay option.

---

## What is in this repository

| Path | What it is |
| --- | --- |
| `HearNear.apk` | Installable Android app, version 1.1.0 (Android 8.0+, no third-party libraries, no internet permission) |
| `web/` | Browser edition / installable PWA (Android, iPhone, computer) |
| `android/` | Java source, manifest, resources, and `build.sh` for the APK |
| `docs/RESEARCH.md` | Research notes and citations behind the design |
| `test/worklet_self_test.mjs` | Node tests for the browser DSP |
| `test/web_app_smoke_test.mjs` | Node smoke test for the web UI and routing logic |
| `android/tools/DspSelfTest.java` | JVM tests for the native DSP |

---

## Quick start on Mom's Android phone

1. **Install `HearNear.apk`.** Download it from [Releases](https://github.com/cingxcong/HearNear/releases/latest) or copy it to the phone (USB cable, email, or cloud drive) and tap it.
2. If Android asks, allow **"Install unknown apps"** for the app you opened the file with (Files, Chrome, etc.). This is a one-time permission for sideloading.
3. **Connect earphones:**
   - **Wired** (3.5 mm or USB-C) gives the lowest delay and is the best first choice.
   - **Bluetooth earbuds** (A2DP or LE Audio) work too. Pair them in Android Settings first. Bluetooth adds audio delay, so expect a slight echo or lip-sync lag; the app shows "Delay may be noticeable."
   - A wired headset without a microphone is ideal, but any wired earphones or Bluetooth earbuds work because HearNear always listens through the **phone's own microphone**.
4. Open **HearNear** and tap **Start listening**. Allow **microphone** access when asked.
5. The **Output** card shows the connected device. If both wired and Bluetooth are connected, wired is chosen automatically; tap **Change** while stopped to pick another output.
6. Hold the phone on the table or in hand, **1–2 arm's lengths** from the person speaking, with the phone's mic pointing toward them.
7. Set the **phone's media volume near half** first (HearNear lowers it automatically for a safe start if it is high). Then tap **Louder** only until speech is comfortable. Start with **Gentle** or **Clear speech**.

**To stop:** tap **Stop listening**, disconnect the earphones, or leave the app. HearNear stops automatically if the connected earbuds are disconnected, another app takes over audio, or the app goes to the background. Phone-speaker output is blocked.

### What the controls do

- **Loudness (− / +):** overall gain in 1 dB steps, from **−6 dB to +12 dB**. Most people should stay in the lower half.
- **Sound style:**
  - **Gentle** (+4 dB base): light boost for highs, least change.
  - **Clear speech** (+6 dB base): gently reduces boomy lows and lifts the 2–4 kHz range where consonants live.
  - **Strong** (+9 dB base): more lift and firmer loud-sound control; try only if Clear is too soft.
  - Switching style resets Loudness to that style's starting point.
- **Howl & loud-sound guard:** on by default. If the microphone hears sustained near-full-scale sound for ~120 ms (for example a squeal or a shout right next to the phone), HearNear lowers the output by about 12 dB for a moment and shows "Guard turned it down."
- **Live input:** shows microphone level as **Low / Good / Loud** and names the active route, for example "Phone microphone → Bluetooth earbuds · Delay may be noticeable."

### Bluetooth notes

- HearNear targets **media-style Bluetooth outputs** (A2DP and LE Audio earbuds/headsets). Classic hands-free/SCO call audio is not offered as a selectable output because it is low quality and meant for calls.
- Bluetooth delay depends on the earbuds, codec, and phone. It is often noticeable enough to make lip-reading awkward. **Use wired earphones when latency matters most**; use Bluetooth when cable-free convenience matters more.
- During start, the native app sends silence until Android confirms the sound is routed to the selected wired or Bluetooth earphones. If Android routes to the phone speaker instead, playback is stopped before any microphone audio is sent.
- The phone's built-in microphone is preferred even with Bluetooth connected. If Android insists on using an earbud microphone, HearNear refuses to start rather than risk feedback.

---

## Quick start for the browser edition

The browser version is a fallback for iPhone/iPad or a quick try-out. It has the same clean layout and controls.

- **Microphone access requires a secure page:** `https://` or `http://localhost`. It will not work from a `file://` path or a plain `http://` address.
- **Option A (free hosting):** upload the contents of `web/` to any static HTTPS host — GitHub Pages, Cloudflare Pages, Netlify Drop, or your own server. Open the link in Safari/Chrome or "Add to Home Screen".
- **Option B (local test from a computer):**

  ```bash
  cd web
  python3 -m http.server 8080
  # browse to http://localhost:8080
  ```

- Open **Devices & audio details** on the page to choose the phone's microphone and, in browsers that support output selection, the wired or Bluetooth output. The page refuses to start when the selected/only labeled output is a speaker and stops if sound moves to a speaker.
- **Limitations:** browser latency and audio routing vary widely by browser and phone; some browsers ignore the "echo cancellation off" request, and device names may be hidden until the first start. On Android, the native APK is the better choice.

---

## Safety and limits

Please read this with the rest of the family.

- **Not a medical device.** HearNear does not diagnose, treat, or cure hearing loss, and it is not a substitute for a properly fitted hearing aid. In the US, hearing aids are regulated medical devices; personal sound amplification products like this are consumer electronics intended for people with normal hearing or mild difficulty. Ask an **ENT doctor or audiologist** for a hearing test before relying on any amplifier daily.
- **Mild difficulty only.** The maximum gain is +12 dB. If Mom still says "everyone mumbles" at that setting, or needs help understanding speech even in quiet, she likely needs a real audiological evaluation and possibly hearing aids.
- **See a doctor promptly** if hearing loss is sudden, worse in one ear, or comes with ear pain, discharge, dizziness, ringing, or a feeling of pressure. Impacted earwax, infection, and other treatable causes are common in older adults.
- **Protect against loud sounds.** Start at the lowest loudness that lets her hear clearly. Long or loud listening can permanently damage hearing. The WHO safe-listening reference is roughly 80 dB for 40 hours a week (and only ~4 hours at 90 dB); treat this as an upper safety boundary, not a target. The limiter caps the digital signal near −1 dBFS, but it cannot measure the actual sound pressure at the eardrum — earphone sensitivity and system volume still control real loudness.
- **Feedback (squeal/echo):** the phone must use its **own built-in mic**, not the earphone or earbud mic, and the earphones should be worn on the ears while the phone is at arm's length. If a squeal starts, tap **Stop listening** or **Softer** immediately and move the phone farther from the earphones. Close-fitting or in-ear earphones can seal in sound and make feedback more likely; loose-fitting earbuds or open wired earphones are often easier.
- **Never use on the phone speaker** as an amplifier while holding the phone near the earphones or ears. The native app refuses to start without a wired or Bluetooth earphone output and blocks the phone speaker; the browser version blocks/rejects speaker-looking outputs where it can detect them.
- **Supervision:** set it up with Mom, show her the Stop button first, and ask her to keep listening sessions short at first (15–20 minutes) and at a comfortable level.
- **One conversation at a time.** HearNear is mono, treats both ears identically, and has no directional microphones, so it helps most in quiet one-to-one or small-group conversations with the phone close to the speaker. It struggles in restaurants, parties, and noisy streets — a limitation shared with basic amplifiers.
- **Bluetooth is a trade-off.** It frees Mom from a cable but adds variable delay and depends on earbud/phone routing. If Bluetooth feels laggy or echoey, switch to wired earphones or see an audiologist.

---

## How HearNear processes sound

### Native Android app

```
Phone built-in mic (low-latency source)
  → 80 Hz high-pass (rumble/DC removal)
  → low shelf 350 Hz, high shelf 2.2 kHz, presence 3 kHz
  → smoothed master gain (1 dB steps, −6…+12 dB, 12 ms ramp)
  → 2-band Linkwitz-Riley crossover at 1.1 kHz
      → low-band WDRC compressor
      → high-band WDRC compressor
  → howl/loud-sound guard (−12 dB, 300 ms hold, 0.8 s release)
  → 2 ms look-ahead limiter + hard ceiling at 0.89 FS (≈ −1 dBFS)
  → wired earphones or Bluetooth earbuds
```

- **WDRC (wide dynamic range compression)** gives more gain to soft speech and less to loud sounds, so the world does not become painfully loud when the overall gain is raised.
- **Frame/buffer sizes** follow Android's `PROPERTY_OUTPUT_SAMPLE_RATE` and `PROPERTY_OUTPUT_FRAMES_PER_BUFFER`; a typical phone gives 48 kHz frames of 256 samples → 5.3 ms DSP chunks, with the engine requesting low-latency performance mode and the lowest usable buffer.
- **Latency:** actual mouth-to-ear delay is hardware/OS latency plus this small processing cost and is **not directly measurable from inside the app**. Wired earphones on a phone with a good low-latency path can feel natural. Bluetooth adds codec, transport, and buffering delay on top — often well over 100 ms depending on the earbuds, codec, and phone — so Bluetooth is convenient rather than ideal for lip-reading. If Mom hears a strong echo, the delay or an earbud mic is the likely cause; stop and troubleshoot or switch to wired earphones.
- **Routing guards:**
  - Requires a wired or Bluetooth output to start; the **phone speaker is never accepted**.
  - Starts the audio track muted and sends only silence until Android confirms the actual routed output is safe (wired, A2DP, or LE Audio). If routing falls to the speaker, playback stops.
  - Keeps verifying the route periodically while running and stops if the earbuds are disconnected or the route becomes unsafe.
  - Tries to force the built-in mic (`setPreferredDevice`), then checks the actual routed input. Aborts if the active microphone is an earphone/headset/Bluetooth mic or if the output route is unsafe.
  - If both wired and Bluetooth outputs are connected, wired is preferred automatically. A **Change** button appears while stopped so another available output can be selected (the choice is remembered).
  - Holds audio focus, stops on focus loss, pauses/stops when the app is left, and keeps the screen on only while listening.
  - If the media volume is above ~65% at start, it is lowered to ~50% for startup and restored at stop unless Mom changed it herself.
- **Web edition:** same EQ and gain steps, with a single-band WDRC + guard + soft limiter inside an `AudioWorkletNode`. Output selection uses `AudioContext.setSinkId` where the browser supports it; without it, sound follows the phone's own audio route. The page blocks/rejects speaker-looking outputs it can identify, accepts wired and Bluetooth earphones, and prefers the built-in microphone. If a selected output cannot be applied, start is refused rather than silently falling back.

### Sound-style settings

| Style | Base gain | Low shelf 350 Hz | High shelf 2.2 kHz | Presence 3 kHz | Low-band comp (threshold / ratio) | High-band comp (threshold / ratio) |
| --- | --- | --- | --- | --- | --- | --- |
| Gentle | +4 dB | −1.0 dB | +4.0 dB | 0 dB | −18 dBFS / 1.5:1 | −22 dBFS / 2.0:1 |
| Clear speech | +6 dB | −2.0 dB | +5.5 dB | +2.0 dB | −20 dBFS / 1.8:1 | −26 dBFS / 2.8:1 |
| Strong | +9 dB | −2.5 dB | +6.5 dB | +2.5 dB | −22 dBFS / 2.0:1 | −28 dBFS / 3.2:1 |

These are conservative **starting points**, loosely inspired by the shape of NAL-R prescriptive gain (more gain at higher frequencies for sloping high-frequency loss), not an individualized prescription. The web worklet uses the same gain and EQ values with a full-band compressor (thresholds −18/−22/−24 dBFS, ratios 2.0/2.6/3.0).

---

## Research in brief

The full write-up with citations is in [`docs/RESEARCH.md`](docs/RESEARCH.md). Key findings that shaped HearNear:

1. **Age-related hearing loss usually starts in the highs.** Presbycusis makes soft, high-pitched sounds and consonant clarity harder to hear, especially in noise. A small high-frequency lift plus compression of the loudness range is therefore the sensible first step — not turning everything up equally.
2. **Latency is the make-or-break spec for a phone amplifier.** Eye contact and lip-reading break down when processed sound arrives roughly 20 ms or more after the direct voice. Two independent lines of research (the reviewed smartphone hearing-aid apps in *Clin Exp Otorhinolaryngol* 2022 and the Android low-latency audio guidance in the CDD) agree on a ~20 ms target for a natural experience, with many Android apps exceeding 100 ms. HearNear keeps chunks at a few milliseconds and uses the low-latency path. Wired earphones fit this best; Bluetooth is supported for convenience but adds unavoidable delay and is labeled as such.
3. **Smartphone amplifiers are not hearing aids.** Electroacoustic testing of hearing-aid apps has found inconsistent gain, high internal noise, and limited output control compared with real hearing aids. HearNear is deliberately low-gain and conservative, and the UI tells families when it is time to see an audiologist.
4. **The phone's own mic** gives the lowest, most predictable feedback margin. Earphone and earbud mics sit near the output and are a feedback risk, so HearNear prefers and verifies the built-in mic for both wired and Bluetooth outputs.
5. **Loud-sound safety is layered:** conservative gain, WDRC, a fast ducking guard, a look-ahead limiter, a digital ceiling, a startup volume cap, and plain-language safety notes, because software cannot know the real sound pressure at the eardrum.

---

## Privacy

- **No internet permission** in the Android app. It cannot upload audio or anything else.
- No analytics, no accounts, no ads, no third-party libraries.
- Settings (sound style, loudness, guard on/off, preferred output) are stored only on the device.
- The web edition processes audio in the browser; it makes no network requests once loaded (the service worker caches the shell for offline use).

---

## Build and test it yourself

### Android APK

Requirements: JDK 17+ (the build uses `-source 8 -target 8`), `aapt2`, `d8`, `apksigner`, `zip`, `keytool`, and an `android.jar` from an Android SDK platform (API 26 or newer; tested target SDK 34, built against API 35). In Termux:

```bash
pkg install openjdk-21 aapt2 d8 apksigner zip
# put an android.jar somewhere, then:
ANDROID_JAR=/path/to/android.jar ./android/build.sh
# optional: OUT=/somewhere/HearNear.apk to choose the output path
```

The full build without Gradle (resource compile → link → `javac` → `d8` → add `classes.dex` → sign → verify) takes only a few seconds on a phone. The first run creates `android/hearnear-dev.jks`; it is kept out of git, so sign future updates with the same local key so Android accepts them as upgrades.

### Native DSP self-test (desktop/server JVM)

```bash
cd android
mkdir -p build/test
javac -d build/test src/org/antigem/hearnear/DspProcessor.java \
      src/org/antigem/hearnear/HearingProfile.java tools/DspSelfTest.java
java -cp build/test org.antigem.hearnear.DspSelfTest
```

Checks unity gain, output safety for every style and extreme setting, howl-guard triggering/ducking, and that no tested input exceeds the digital ceiling.

### Browser DSP self-test and app smoke test

```bash
cd hearnear   # repository root
node test/worklet_self_test.mjs    # embedded AudioWorklet DSP
node test/web_app_smoke_test.mjs   # fake DOM + fake Web Audio flow
```

`worklet_self_test.mjs` runs the embedded AudioWorklet DSP source from `web/app.js` against synthetic signals: unity at low level, ceiling across a parameter sweep, guard trigger, ducking, and release. `web_app_smoke_test.mjs` boots `app.js` in a small fake DOM/Web Audio environment and verifies built-in mic switching, loudness/profile behaviour, the guard pill, stop cleanup, speaker-only refusal, speaker picker rejection, Bluetooth earbud acceptance with a delay notice, Bluetooth sink selection, disconnect stopping, and Bluetooth speaker blocking. Neither replaces a real phone/browser trial.

---

## Project layout

```
HearNear/
├── HearNear.apk
├── README.md
├── docs/RESEARCH.md
├── web/
│   ├── index.html
│   ├── styles.css
│   ├── app.js
│   ├── manifest.webmanifest
│   ├── sw.js
│   └── icons/
├── android/
│   ├── AndroidManifest.xml
│   ├── build.sh
│   ├── res/
│   ├── src/org/antigem/hearnear/
│   │   ├── MainActivity.java        (UI, permissions, lifecycle, audio focus)
│   │   ├── AudioEngine.java         (low-latency mic → DSP → wired/Bluetooth output)
│   │   ├── AudioRoute.java          (wired/Bluetooth output and built-in mic selection)
│   │   ├── DspProcessor.java        (pure-Java DSP chain)
│   │   └── HearingProfile.java      (sound styles)
│   └── tools/DspSelfTest.java
├── tools/make_icons.py
└── test/
    ├── worklet_self_test.mjs
    └── web_app_smoke_test.mjs
```

The APK signing key (`android/hearnear-dev.jks`) is created on first build and excluded from git. Keep your own copy safe.

---

## Known limitations

- Built and signed in a Linux/Termux environment without a physical Android device, so **on-device audio routing and real-world latency have not been measured in this repository**. The DSP algorithms, routing logic, and APK build are tested; please do a short supervised trial on Mom's actual phone and earphones before daily use.
- **Bluetooth routing and delay are device-dependent.** A2DP/LE Audio support, codec choice, and vendor audio policy vary across phones and earbuds. HearNear verifies the routed output where Android reports it and refuses unsafe routes, but it cannot measure true latency or fix vendor firmware. Classic hands-free/SCO output is not offered as a selectable option.
- English-only interface; single user; mono output (same signal to both ears); no audiogram import, no directional/noise-reduction beamforming, no tinnitus features.
- Cannot detect or prevent every feedback loop or every loud sound; the guard reacts to sustained loud microphone input, not to the actual output level at the ear.
- Android's audio stack may add device-specific latency or ignore preferred-device hints on some phones. HearNear aborts when the active route is confirmed unsafe, but some vendor routes may remain unconfirmable.
- The web edition depends on browser support for microphone access, `AudioWorklet`, and output/device selection; behavior differs across Safari, Chrome, and embedded webviews.

---

*HearNear is a family-made helper, not a medical device. If Mom's hearing difficulty affects daily conversation, please start with a hearing test.*
