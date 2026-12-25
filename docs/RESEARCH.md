# HearNear — research notes

These notes record what the evidence says about using a phone + earphones as a hearing helper, and how each finding shaped HearNear. They are written for a family decision, not as a clinical guideline. Citations are listed at the end.

## 1. Starting point

**Question:** can a smartphone microphone and earphones help a parent with mild hearing difficulty follow nearby conversation, built safely by a small family/AI project?

**Hard constraints:**

- The user is an older adult, likely with age-related hearing loss, who may not be comfortable with complex apps.
- Safety and honesty matter more than maximum amplification: this is not a hearing aid and must never discourage a proper audiological evaluation.
- The best-understood design is **phone built-in microphone → on-device DSP → earphones**. Wired earphones are the lowest-latency baseline; Bluetooth earbuds (A2DP / LE Audio) were added in v1.1 for convenience, with delay disclosed and an explicit preference for wired when latency matters. v1.2 adds Android foreground-service listening (background and screen off) and automatic system light/dark theme.
- No cloud processing, no recording, no tracking.

## 2. What age-related hearing loss is like

Age-related hearing loss (presbycusis) is gradual and typically affects both ears. In the US, about one in three adults aged 65–74 and nearly half of those older than 75 have difficulty hearing. Common complaints are that other people "mumble", that women's and children's voices are hard to follow, and that background noise makes conversation exhausting. This pattern reflects loss of sensitivity to soft, high-frequency sounds and reduced clarity of consonants (s, f, th, t, k), which carry much of speech intelligibility even though vowels carry most of the energy.

NIDCD's practical advice for families includes: face the listener, speak louder but do not shout, slow down a little, cut background noise, and choose quieter seating. These cost nothing and remain the most reliable everyday adjustments.

**Design consequences:**

- Small high-frequency lift is more useful than boosting everything equally.
- Low-frequency gain should not be increased: vowels and room rumble are often already loud, and a boomy signal can mask consonants and trigger feedback.
- The helper should be framed for **mild** difficulty; a +12 dB ceiling is deliberately far below typical moderate–severe hearing-aid prescriptions.
- Hearing loss should be evaluated by an audiologist/ENT. Sudden loss, one-sided loss, pain, discharge, dizziness, or ringing need medical attention.

## 3. What a phone app legally and technically is

In the US, the FDA distinguishes **hearing aids** (medical devices intended to compensate for hearing loss; since 2022 a category of over-the-counter hearing aids exists for adults with perceived mild-to-moderate loss) from **personal sound amplification products (PSAPs)**, which are consumer electronics intended for people with normal hearing to amplify sounds in specific situations. PSAPs "are not alternatives to hearing aids".

Electroacoustic evaluation of hearing-aid smartphone apps reinforces the caution. Nguyen et al. (2022) tested 14 apps on an iPhone 8 and Galaxy S8 with standard wired earbuds, wireless earbuds, and a real hearing aid. The hearing aid had the best amplification and sound quality. High-end apps were closer to the hearing aid than low-end apps, but the authors concluded that "most of the apps showed relatively poor electroacoustic performance in comparison with hearing aids" and that generalization is hard with no fixed reliability standard. Many apps exceeded recommended processing delay; several had unacceptable equivalent input noise; only a few improved the signal-to-noise ratio in a head-and-torso simulator; frequency-specific gain was hard to control.

**Design consequences:**

- Call HearNear a **listening companion**, not a hearing aid. Say clearly that it is not a medical device.
- Keep gain conservative, document limits, and tell families when it is time for a hearing test or real hearing aids.
- Do not imitate medical-device marketing or imply an individualized prescription. The three styles are starting points, not audiogram fits.

## 4. Latency: the decisive constraint

When a person hears a voice through earphones while also hearing it directly (or watching lips), even modest delay creates an echo or a lip-sync mismatch that makes conversation harder, not easier. Ni & Kehtarnavaz state that for typical hearing-improvement smartphone apps "the latency needs to remain below 20 ms … in order not [to] cause a mismatch between hearing the voice(s) and seeing lip movements". This ~20 ms figure traces back to delay-tolerance studies such as Stone & Moore (1999) and Goehring et al. (2018), and it is the target adopted by the Android ecosystem for low-latency audio.

**Platform evidence:**

- The Android Compatibility Definition Document (CDD, §5.6 Audio Latency) sets demanding targets for devices claiming low-latency and pro-audio capability: handhelds reporting `android.hardware.audio.low_latency` must have continuous round-trip latency of 25 ms or less over at least one supported path; Pro Audio targets are tighter (~20 ms), and a 3.5 mm jack path is expected to achieve 20 ms or less on compliant devices. CDD requirements are not guarantees for every budget phone.
- Nguyen et al. measured app processing delays and found that **all tested Android apps** exceeded the recommended processing-delay level on their Galaxy S8 setup, with only Petralex and Sound Amplifier relatively short (36.3 ms and 88.6 ms in their summary); five of seven Android apps had delays over 100 ms. Their capture used Galaxy S8 wired earbuds, and they note that more processing features generally cost more delay.
- Bluetooth added so much delay in their tests that wired earbuds had a delay advantage of at least ~100 ms. Bluetooth also often switches to low-quality hands-free modes for microphone use.
- Ni & Kehtarnavaz show a low-latency real-time path is feasible on Android: 48 kHz sampling, 256-sample frames (≈5.3 ms), frame processing around 1 ms, with WDRC and noise reduction built from a filter bank rather than heavy block processing.

**What HearNear does about it:**

- Supports **wired earphones and Bluetooth earbuds (A2DP / LE Audio)**, with wired preferred automatically when both are connected. Bluetooth output shows "Delay may be noticeable"; classic hands-free/SCO call audio is not offered as a selectable output.
- The native app requires a safe earphone output to start, **never accepts the phone speaker**, and stays muted (sending only silence) until Android confirms the actual routed output is wired or Bluetooth. It stops if the output disconnects, moves to the speaker, or the route becomes unsafe.
- Writes a single audio thread using blocking `AudioRecord` → DSP → `AudioTrack` with **device-native sample rate and frames-per-buffer** (`PROPERTY_OUTPUT_SAMPLE_RATE`, `PROPERTY_OUTPUT_FRAMES_PER_BUFFER`), **low-latency performance mode** on `AudioTrack`, and buffer sizes that start just above the minimum and are shrunk toward the audio-engine capacity where supported.
- Captures with `VOICE_RECOGNITION` (fallback `MIC`), which Android describes as a microphone source tuned for voice recognition; it avoids adding call-style signal processing that would add delay and alter the signal.
- Uses `setPreferredDevice` for the **built-in microphone** and the chosen output, then verifies `getRoutedDevice()` after start: aborts if the active mic is an earphone/headset/Bluetooth mic, or if output is a speaker/unsafe device.
- The processing chain itself adds only a 2 ms look-ahead limiter and a 1.1 kHz two-band crossover; EQ and gain are simple biquads. Typical DSP cost is well under 1 ms per frame in Java.
- **Honest limitation:** end-to-end latency = audio HAL + hardware + app buffering (+ Bluetooth codec/transport when wireless), and is not measurable inside the app. Wired earphones on a phone with a good low-latency path can feel natural; Bluetooth commonly adds well over 100 ms and is a convenience trade-off. Budget phones or Bluetooth earbuds with poor implementations may still produce 40–80 ms or more delay; if echo is noticeable, use wired earphones, use the app with eyes closed / one talker only, or consider a proper hearing aid or assistive listening device.

## 5. Why the browser version is a fallback, not the default

Web Audio adds an audio-thread hop through the browser's media pipeline, and both input and output routing depend on the browser and OS. `AudioContext.baseLatency` / `outputLatency` in Chrome are only estimates, Safari/Firefox vary, and device labels are often hidden until microphone permission is granted. `setSinkId` for choosing an output is not universally available. Several mobile browsers still show echo and latency problems that native apps avoid, and mobile browsers suspend microphone capture and audio for hidden pages, so the PWA cannot reliably listen with the screen off. The PWA is useful because it needs no installation, works on iPhone/iPad, follows the system light/dark theme automatically, and can be hosted anywhere; it is not the primary recommendation for Android.

## 6. Signal processing choices

### 6.1 Frequency shaping and NAL-R as a sanity check

The NAL-R prescription (Byrne & Dillon, 1986) selects real-ear insertion gain from pure-tone thresholds. In its simplified form, gain at each frequency is

> gain(f) = X + 0.31 × HTL(f) + K(f), where X = 0.15 × (three-frequency average hearing loss).

Gain therefore rises roughly 0.31 dB for each 1 dB increase in hearing threshold at a frequency, and adds more for higher-frequency loss where thresholds are typically worse in presbycusis. HearNear has no audiogram; its three styles use modest shelves and a presence peak with the same **shape logic**: cut lows slightly, lift highs, and lift the 2–4 kHz consonant region.

| Style | Low shelf 350 Hz | High shelf 2.2 kHz | Presence 3 kHz (Q 1) | Approx. behaviour |
| --- | --- | --- | --- | --- |
| Gentle | −1.0 dB | +4.0 dB | 0 dB | mild high-frequency lift |
| Clear speech | −2.0 dB | +5.5 dB | +2.0 dB | reduced boom, clearer consonants |
| Strong | −2.5 dB | +6.5 dB | +2.5 dB | maximum conservative lift, more compression |

A 3 kHz presence peak must stay modest: peaking the frequency response can color sound quality (and sharp peaks can ring), which is one reason Strong's presence boost is only +2.5 dB.

### 6.2 Wide dynamic range compression (WDRC)

WDRC applies more gain to soft sounds and less to loud ones, mapping a wide listening range into a narrower one. This is the core of modern hearing-aid amplification. Ni & Kehtarnavaz implemented WDRC with a VAD/SPL decision and filter bank; the underlying principle is that soft speech needs more gain than loud speech so that raising soft sounds does not make loud sounds unbearable.

HearNear's native DSP splits the signal at 1.1 kHz into two bands using fourth-order Linkwitz-Riley filters (two cascaded Butterworth sections per band; the bands sum back to nearly flat magnitude) and runs an independent RMS-based feed-forward compressor on each band. A two-band design is a deliberate simplification versus the five or nine bands used in hearing aids: it targets the dominant low-frequency vowel energy vs high-frequency consonant region, keeps code and latency trivial, and avoids per-band artefacts from aggressive multi-band processing. Compressors use 6–14 ms attack, 70–100 ms release and an 8 dB soft knee, configured slightly more strongly in the high band (higher threshold offset, higher ratio) to protect loudness while preserving consonant lift.

The browser version uses the same EQ and gain with a single full-band WDRC stage in an AudioWorklet (thresholds −18/−22/−24 dBFS, ratios 2.0/2.6/3.0, 5 ms attack, 120 ms release, 8 dB knee, 15 ms RMS detector). It is simpler than the native version and therefore a slightly different sound; this is stated in the README.

**Why not an aggressive noise-reduction (NR) or "AI speech enhancement" stage?** The evidence is mixed: in Nguyen et al., NR improved SNR for only some apps and produced no improvement for others (e.g., Sound Amplifier and Fennex on Android), and the authors note NR's main effect is often comfort rather than intelligibility. Deep-learning denoisers can sound unnatural, introduce artefacts for hearing-impaired listeners, and are difficult to validate without real listener tests. For v1 the most reliable SNR improvement is physical: **put the phone close to the talker**. Heavy NR is left as a possible future enhancement only if supervised listening tests justify it.

### 6.3 Gain limits

Overall gain is adjustable from **−6 dB to +12 dB** in 1 dB steps. Even Strong's +9 dB plus the high shelf (+6.5 dB) and presence (+2.5 dB) and compression makeup remains modest: for loud sounds the compressors reduce gain substantially, and the output ceiling caps the digital signal near −1 dBFS. A +12 dB overall cap plus EQ cannot serve moderate or severe loss, which is intentional: it keeps the tool in the "mild difficulty" space and avoids giving false confidence.

### 6.4 Howl/loud-sound guard

Acoustic feedback (howling) happens when output from earphones leaks back into the microphone. A phone's built-in mic is on the opposite end of the device from the earphones, which reduces coupling, but holding the phone close to the earphones or using a very loud setting can still start a loop. A loop or a sudden very loud sound near the mic drives the input toward full scale.

HearNear's guard watches the **raw microphone level** (before gain/EQ): if RMS stays above **−7 dBFS for 120 ms**, it lowers the output by ~12 dB for 300 ms (1.5 ms attack) and then recovers slowly (~0.8 s time constant). The guard can be switched off for troubleshooting, but is on by default. The guard is not a medical "acoustic trauma" protection guarantee; it is a fast, comprehensible automatic "turn it down" reaction. The UI shows a "Guard turned it down" pill and asks the user to lower Loudness.

### 6.5 Limiter and ceiling

After compression and the guard, a **2 ms look-ahead peak limiter** (400 µs attack, 150 ms release) plus a hard ceiling at **0.89 of full scale** (≈ −1 dBFS) prevents digital overshoot from producing harsh clipping in the earphones. The 2 ms look-ahead is inaudible for this use and buys protection against sudden transients. Again: a digital ceiling is not a sound-pressure limit at the eardrum.

## 7. Listening safety

- WHO's safe-listening guidance: an average level of **80 dB** can be listened to for up to ~**40 hours per week**, and at **90 dB** only ~**4 hours per week**. NIOSH/OSHA workplace limits put 85 dBA as an 8-hour time-weighted average. These are population-level exposure references, not targets, and are far above what a person needs for comfortable speech when earphones are well coupled.
- Output sound pressure depends on headphone sensitivity, fit, and system volume, none of which the app knows. Hence layering: conservative gain, WDRC, guard, limiter, a startup check that lowers the phone's media volume if it is above ~65% of maximum (restored on stop only if the user did not change it), concise start-soft safety guidance, and prominent stop-if-uncomfortable guidance.
- Hearing protectors and common sense still apply: do not use HearNear as a general music amplifier at high volume; do not use it to mask dangerous environmental sounds.

## 8. Usability for an older adult

- One clean screen with a professional neutral palette, large controls (Start/Stop is 70 dp tall; loudness buttons 84×74 dp), and only essential text: output status, live level, loudness, sound style, guard, and concise safety notes.
- No tips or footer paragraphs, no small toggles hidden in menus for the main flow. When both wired and Bluetooth outputs are connected, a single **Change** button appears while stopped.
- The output card shows the connected device and whether it is wired or Bluetooth (with "Delay may be noticeable"), refuses unsafe starts, and the live meter gives simple "Low / Good / Loud" feedback without requiring interpretation of numbers.
- Errors are concise and action-oriented ("Connect wired earphones or Bluetooth earbuds first…", "Another app is controlling audio right now…").
- Listening continues in the background and with the screen off using an Android foreground service with an ongoing notification and a prominent **Stop listening** action. Swiping the app away from recent apps, tapping Stop, disconnecting the earbuds, losing audio focus, or moving the route to the speaker stops listening, so nothing stays "live" accidentally.
- The palette follows the system light/dark setting automatically on Android (separate `values/` and `values-night/` resources) and in the web PWA (`prefers-color-scheme`), keeping contrast and large controls readable day or night.

## 9. Evidence-to-design summary

| Finding | Source | HearNear decision |
| --- | --- | --- |
| Presbycusis starts in high frequencies, hurts consonant clarity; amplification/OTC hearing aids are options after evaluation | NIDCD | High-shelf + presence boost, no low boost; "not a hearing aid" framing; red-flag guidance |
| PSAPs are not alternatives to hearing aids; hearing-aid apps performed inconsistently vs a hearing aid | FDA; Nguyen et al. 2022 | Positioning as listening companion; conservative gain; audiologist advice; no medical claims |
| Smartphone app latency target ~20 ms; Android apps often fail; Bluetooth much worse | Ni & Kehtarnavaz 2022; Nguyen et al. 2022; Stone & Moore 1999 | Native app; wired preferred, Bluetooth accepted with delay notice; native rate/frames-per-buffer; low-latency mode; tiny DSP; phone built-in mic; silent until safe route verified; abort on unsafe routes |
| WDRC helps soft speech without making loud sounds painful | Ni & Kehtarnavaz 2022; hearing-aid practice | Two-band WDRC in native app, full-band WDRC in web app |
| Multi-band/wider feature sets can cost latency; NR gains are inconsistent | Nguyen et al. 2022; Ni & Kehtarnavaz 2022 | No heavy NR or beamforming in v1; proximity advice instead |
| High-frequency gain ~0.3 dB per dB of threshold loss (NAL-R shape) | Byrne & Dillon 1986 | Ear-safe, modest shelf shape inspired by NAL-R direction, capped at +12 dB |
| Safe listening: 80 dB ~40 h/week, 90 dB ~4 h/week | WHO | Startup volume cap; concise start-soft safety guidance; layered limiting; warnings |
| Loudness at the ear cannot be inferred from dBFS | Engineering principle | No claim of calibrated output; digital ceiling only; adult supervision |

## 10. What HearNear does not do (and what would come next)

- **No audiogram-based fitting.** The next meaningful upgrade is a clinically supervised hearing test followed by frequency-specific gain. Self-administered audiometry on consumer earphones is error-prone and is not included.
- **No real-ear or output-SPL calibration.** A calibrated measurement microphone/coupler would be needed to make loudness claims.
- **No measured on-device latency or background behavior.** This build environment has no physical Android device; latency, background/screen-off audio, notification controls, and dark-theme rendering must be verified on the target phone. Candidate tools: `adb shell dumpsys media.audio_flinger`, audio loopback measurements, or simply supervised conversation trials.
- **Background listening is not immune to OEM battery savers.** A foreground service with `microphone` and `mediaPlayback` types plus a partial wake lock is the standard Android mechanism, but vendor power management may still interrupt long screen-off sessions unless the app is exempted from battery optimization.
- **No broadband or deep-learning noise reduction, no directional processing, no telecoil, no streaming features; Bluetooth is used only as an output route, never as a microphone source.**
- **No clinical validation of benefit** (speech-in-noise testing, caregiver/patient-reported outcomes). Those would be the right next step before recommending it more widely.
- **English-only UI, single user, mono output.**
- **Feedback prevention is rule-based** (routing checks, moderate gain, guard, concise safety warnings), not adaptive notch filtering; severe feedback should be handled by lowering gain, repositioning the phone, or changing earphones.

## References

1. National Institute on Deafness and Other Communication Disorders (NIDCD). *Age-Related Hearing Loss (Presbycusis).* NIH Pub. No. 23-DC-4235, updated March 2023. https://www.nidcd.nih.gov/health/age-related-hearing-loss
2. U.S. Food and Drug Administration. *Hearing Aids and Personal Sound Amplification Products: What to Know.* Consumer Update, current as of May 2023. https://www.fda.gov/consumers/consumer-updates/hearing-aids-and-personal-sound-amplification-products-what-know
3. Ni A, Kehtarnavaz N. Smartphone-Based Hearing Aid Compression and Noise Reduction. *Sensors (Basel).* 2022;22(9):3306. doi:10.3390/s22093306. https://pmc.ncbi.nlm.nih.gov/articles/PMC9103918/
4. Nguyen W, Koo M, Lee JH, Oh SH, Park MK. Electroacoustic Evaluation of Smartphone-Based Hearing Aid Applications. *Clinical and Experimental Otorhinolaryngology.* 2022;15(2):135–143. doi:10.21053/ceo.2021.01004. https://pmc.ncbi.nlm.nih.gov/articles/PMC9149231/
5. Android Open Source Project. *Audio latency* (developer guidance) and *Android 14 Compatibility Definition Document, §5.6 Audio Latency.* https://source.android.com/docs/core/audio/latency and https://source.android.com/docs/compatibility/14/android-14-cdd
6. Android Developers. `AudioTrack.Builder.setPerformanceMode`, `AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE`, `PROPERTY_OUTPUT_FRAMES_PER_BUFFER`, `AudioRecord.setPreferredDevice`, `AudioTrack.setPreferredDevice`. https://developer.android.com/reference/android/media/AudioTrack and related API pages.
7. Stone MA, Moore BCJ. Tolerable hearing aid delays. I. Estimation of limits imposed by the auditory path alone using simulated hearing losses. *Ear and Hearing.* 1999;20(3):182–192. doi:10.1097/00003446-199906000-00002
8. Goehring T, Chapman JL, Bleeck S, Monaghan JJM. Tolerable delay for speech production and perception: effects of hearing ability and experience with hearing aids. *International Journal of Audiology.* 2018;57(1):61–68. doi:10.1080/14992027.2017.1367848
9. Byrne D, Dillon H. The National Acoustic Laboratories' (NAL) new procedure for selecting the gain and frequency response of a hearing aid. *Ear and Hearing.* 1986;7(4):257–265. doi:10.1097/00003446-198608000-00007
10. World Health Organization. *Deafness and hearing loss: Safe listening.* https://www.who.int/news-room/questions-and-answers/item/deafness-and-hearing-loss-safe-listening
11. U.S. Occupational Safety and Health Administration. *Occupational Noise Exposure* (85 dBA 8-hour time-weighted average). https://www.osha.gov/noise
12. Web Audio API specification (AudioWorklet, AudioContext.setSinkId, DynamicsCompressorNode). https://www.w3.org/TR/webaudio/

*Web pages accessed 25 December 2026.*
