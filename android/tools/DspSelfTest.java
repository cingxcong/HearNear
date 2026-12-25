package org.antigem.hearnear;

/** Desktop JVM checks for the DSP core: javac + java, no Android needed. */
public final class DspSelfTest {
    private static final int FS = 48000;
    private static final int CHUNK = 256;

    public static void main(String[] args) {
        int failures = 0;
        failures += testFlatChain();
        failures += testNoiseReduction();
        failures += testLevelsAndSafety();
        failures += testHowlGuard();
        failures += testProfilesAndExtremes();
        failures += testNoiseReductionSafety();
        if (failures > 0) {
            System.out.println("FAILED: " + failures + " check(s)");
            System.exit(1);
        }
        System.out.println("ALL DSP CHECKS PASSED");
    }

    private static DspProcessor.Params flatParams() {
        DspProcessor.Params p = new DspProcessor.Params();
        p.gainDb = 0f;
        p.lowShelfDb = 0f;
        p.highShelfDb = 0f;
        p.presenceDb = 0f;
        p.lowThrDb = 20f;
        p.lowRatio = 1f;
        p.highThrDb = 20f;
        p.highRatio = 1f;
        p.howlGuard = false;
        return p;
    }

    private static int testFlatChain() {
        for (double freq : new double[]{200, 600, 1000, 1500, 3000, 6000}) {
            DspProcessor dsp = new DspProcessor(FS);
            dsp.configure(flatParams());
            Stats s = run(dsp, freq, -24.0, 1.2, 0.6);
            double gainDb = s.outRmsDb - s.inRmsDb;
            boolean ok = Math.abs(gainDb) < 0.45;
            System.out.printf("flat %5.0f Hz: in %.2f dBFS -> out %.2f dBFS, delta %+.2f dB %s%n",
                    freq, s.inRmsDb, s.outRmsDb, gainDb, ok ? "ok" : "FAIL");
            if (!ok) {
                return 1;
            }
        }
        return 0;
    }

    private static int testNoiseReduction() {
        int failures = 0;
        DspProcessor.Params base = flatParams();

        // Steady broadband noise: Off is transparent, Light/Strong attenuate
        // within the configured floor and never boost the noise.
        short[] noise = whiteNoise(3.0, -30.0);
        double[] noiseDelta = new double[NoiseReducer.MODE_COUNT];
        for (int mode = 0; mode < NoiseReducer.MODE_COUNT; mode++) {
            DspProcessor.Params p = base.copy();
            p.noiseReduction = mode;
            DspProcessor dsp = new DspProcessor(FS);
            dsp.configure(p);
            short[] out = processToArray(dsp, noise);
            double inDb = rmsDbOf(noise, 1.5, 2.8);
            double outDb = rmsDbOf(out, 1.5, 2.8);
            noiseDelta[mode] = outDb - inDb;
        }
        boolean offOk = Math.abs(noiseDelta[0]) < 0.25;
        boolean lightOk = noiseDelta[1] < -3.0 && noiseDelta[1] > -9.0;
        boolean strongOk = noiseDelta[2] < noiseDelta[1] - 0.8 && noiseDelta[2] > -12.5;
        System.out.printf("noise reduction: steady noise Off %+.2f dB, Light %+.2f dB, Strong %+.2f dB%s%n",
                noiseDelta[0], noiseDelta[1], noiseDelta[2],
                (offOk && lightOk && strongOk) ? " ok" : " FAIL");
        if (!offOk || !lightOk || !strongOk) {
            failures += 3;
        }

        // Syllable-like harmonic bursts in steady noise: check SNR gain and
        // that the speech bursts themselves are not heavily attenuated.
        short[] noise2 = whiteNoise(3.0, -32.0);
        short[] speech = speechLike(3.0, -25.0);
        short[] mix = mixOf(noise2, speech);
        double[][] speechSegs = {
                {0.35, 0.67}, {0.85, 1.17}, {1.35, 1.67}, {1.85, 2.17}, {2.35, 2.67}
        };
        double[][] gapSegs = {
                {0.75, 0.83}, {1.25, 1.33}, {1.75, 1.83}, {2.25, 2.33}, {2.75, 2.9}
        };
        double speechInDb = segmentRmsDb(mix, speechSegs);
        double noiseInDb = segmentRmsDb(mix, gapSegs);
        double[] snrGain = new double[NoiseReducer.MODE_COUNT];
        double[] speechDelta = new double[NoiseReducer.MODE_COUNT];
        boolean gapsBoosted = false;
        for (int mode = 1; mode < NoiseReducer.MODE_COUNT; mode++) {
            DspProcessor.Params p = base.copy();
            p.noiseReduction = mode;
            DspProcessor dsp = new DspProcessor(FS);
            dsp.configure(p);
            short[] out = processToArray(dsp, mix);
            double speechOutDb = segmentRmsDb(out, speechSegs);
            double noiseOutDb = segmentRmsDb(out, gapSegs);
            speechDelta[mode] = speechOutDb - speechInDb;
            double gapDelta = noiseOutDb - noiseInDb;
            if (gapDelta > 0.2) {
                gapsBoosted = true;
            }
            snrGain[mode] = (speechOutDb - noiseOutDb) - (speechInDb - noiseInDb);
        }
        boolean lightSnrOk = snrGain[1] > 2.5 && snrGain[1] < 10.0;
        boolean strongSnrOk = snrGain[2] > snrGain[1] + 0.5 && snrGain[2] < 12.0;
        boolean speechOk = speechDelta[1] > -3.0 && speechDelta[2] > -3.0;
        System.out.printf("noise reduction: speech-in-noise Light %+.2f dB SNR (speech %+.2f dB), Strong %+.2f dB SNR (speech %+.2f dB), gaps boosted=%s %s%n",
                snrGain[1], speechDelta[1], snrGain[2], speechDelta[2], gapsBoosted,
                (lightSnrOk && strongSnrOk && speechOk && !gapsBoosted) ? "ok" : "FAIL");
        if (!lightSnrOk) {
            failures++;
        }
        if (!strongSnrOk) {
            failures++;
        }
        if (!speechOk) {
            failures++;
        }
        if (gapsBoosted) {
            failures++;
        }
        return failures;
    }

    private static short[] whiteNoise(double seconds, double rmsDbfs) {
        int n = (int) Math.round(FS * seconds);
        double[] x = new double[n];
        long seed = 0x12345678L;
        for (int i = 0; i < n; i++) {
            seed = (seed * 1664525L + 1013904223L) & 0xFFFFFFFFL;
            x[i] = seed / 2147483648.0 - 1.0;
        }
        return normalizeToShort(x, rmsDbfs);
    }

    private static short[] speechLike(double seconds, double rmsDbfs) {
        int n = (int) Math.round(FS * seconds);
        double[] x = new double[n];
        double[] starts = {0.35, 0.85, 1.35, 1.85, 2.35};
        for (int i = 0; i < n; i++) {
            double t = i / (double) FS;
            double env = 0.0;
            for (double st : starts) {
                double d = t - st;
                if (d > 0.0 && d < 0.32) {
                    env = Math.max(env, Math.sin(Math.PI * d / 0.32));
                }
            }
            if (env <= 0.0) {
                continue;
            }
            double v = 0.0;
            for (int h = 1; h <= 24; h++) {
                double f = h * 130.0;
                double w = 0.25
                        + Math.exp(-Math.pow((f - 650.0) / 280.0, 2))
                        + 0.7 * Math.exp(-Math.pow((f - 1700.0) / 380.0, 2))
                        + 0.45 * Math.exp(-Math.pow((f - 2700.0) / 420.0, 2));
                v += w * Math.sin(2.0 * Math.PI * f * t + h * 0.6);
            }
            x[i] = env * v;
        }
        return normalizeToShort(x, rmsDbfs);
    }

    private static short[] normalizeToShort(double[] x, double rmsDbfs) {
        double sumSq = 0.0;
        for (int i = 0; i < x.length; i++) {
            sumSq += x[i] * x[i];
        }
        double targetRms = Math.pow(10.0, rmsDbfs / 20.0);
        double scale = targetRms / Math.sqrt(sumSq / x.length + 1e-30);
        short[] out = new short[x.length];
        for (int i = 0; i < x.length; i++) {
            double v = x[i] * scale;
            if (v > 0.999) {
                v = 0.999;
            } else if (v < -0.999) {
                v = -0.999;
            }
            out[i] = (short) Math.round(v * 32767.0);
        }
        return out;
    }

    private static short[] mixOf(short[] a, short[] b) {
        int n = Math.min(a.length, b.length);
        short[] out = new short[n];
        for (int i = 0; i < n; i++) {
            double v = (a[i] + b[i]) / 32768.0;
            if (v > 0.999) {
                v = 0.999;
            } else if (v < -0.999) {
                v = -0.999;
            }
            out[i] = (short) Math.round(v * 32767.0);
        }
        return out;
    }

    private static short[] processToArray(DspProcessor dsp, short[] input) {
        short[] out = new short[input.length];
        int pos = 0;
        while (pos < input.length) {
            int n = Math.min(CHUNK, input.length - pos);
            short[] block = new short[n];
            System.arraycopy(input, pos, block, 0, n);
            short[] y = new short[n];
            dsp.process(block, y, n);
            System.arraycopy(y, 0, out, pos, n);
            pos += n;
        }
        return out;
    }

    private static double rmsDbOf(short[] x, double startSec, double endSec) {
        int from = Math.max(0, (int) Math.round(startSec * FS));
        int to = Math.min(x.length, (int) Math.round(endSec * FS));
        double sumSq = 0.0;
        for (int i = from; i < to; i++) {
            double v = x[i] / 32768.0;
            sumSq += v * v;
        }
        return 10.0 * Math.log10(sumSq / Math.max(1, to - from) + 1e-15);
    }

    private static double segmentRmsDb(short[] x, double[][] segments) {
        double power = 0.0;
        for (double[] seg : segments) {
            int from = Math.max(0, (int) Math.round(seg[0] * FS));
            int to = Math.min(x.length, (int) Math.round(seg[1] * FS));
            double sumSq = 0.0;
            for (int i = from; i < to; i++) {
                double v = x[i] / 32768.0;
                sumSq += v * v;
            }
            power += sumSq / Math.max(1, to - from);
        }
        return 10.0 * Math.log10(power / segments.length + 1e-15);
    }

    private static int testLevelsAndSafety() {
        int failures = 0;
        DspProcessor dsp = null;
        for (HearingProfile profile : HearingProfile.values()) {
            System.out.println("-- profile " + profile.label + " @ base gain " + profile.baseGainDb + " dB --");
            for (double freq : new double[]{300, 1000, 3000, 6000}) {
                StringBuilder row = new StringBuilder(String.format("  %4.0f Hz:", freq));
                for (double inRms : new double[]{-50, -35, -20, -8, -1}) {
                    dsp = new DspProcessor(FS);
                    dsp.configure(profile.toParams(profile.baseGainDb, true));
                    Stats s = run(dsp, freq, inRms, 1.0, 0.55);
                    double delta = s.outRmsDb - s.inRmsDb;
                    // +3 dB accounts for dBFS-RMS vs peak ceiling (peak of sine is rms + 3 dB).
                    boolean safe = s.peak <= (DspProcessor.CEILING + 0.002);
                    boolean finite = !Double.isNaN(s.outRmsDb) && !Double.isNaN(s.peak);
                    if (!safe || !finite) {
                        failures++;
                    }
                    row.append(String.format("  in %.0f -> %+.1f dB (pk %.2f)%s", inRms, delta, s.peak, safe ? "" : " UNSAFE"));
                }
                System.out.println(row);
            }
        }
        return failures;
    }

    private static int testHowlGuard() {
        DspProcessor.Params p = flatParams();
        p.gainDb = 0f;
        p.howlGuard = true;

        DspProcessor guarded = new DspProcessor(FS);
        guarded.configure(p);
        // 0.7 amplitude sine: raw RMS is about -6.1 dBFS, above the -7 dBFS guard threshold.
        short[] loud = tone(1000, 0.7, 0.4);
        short[] quiet = tone(1000, 0.003, 0.15);
        short[] out = new short[CHUNK];
        processAll(guarded, loud, out);
        boolean active = guarded.isGuardActive();
        int triggers = guarded.getGuardTriggers();
        Stats quietAfter = runFrom(guarded, quiet);

        DspProcessor unguarded = new DspProcessor(FS);
        DspProcessor.Params p2 = p.copy();
        p2.howlGuard = false;
        unguarded.configure(p2);
        processAll(unguarded, loud, out);
        Stats quietRef = runFrom(unguarded, quiet);

        double duck = quietAfter.outRmsDb - quietRef.outRmsDb;
        boolean ok = active && triggers >= 1 && duck < -5.0;
        System.out.printf("howl guard: active=%s triggers=%d quiet-level ducking=%.1f dB %s%n",
                active, triggers, duck, ok ? "ok" : "FAIL");
        return ok ? 0 : 1;
    }

    private static int testProfilesAndExtremes() {
        int failures = 0;
        double worst = 0.0;
        for (HearingProfile profile : HearingProfile.values()) {
            for (float gain : new float[]{-6f, 0f, profile.baseGainDb, 12f}) {
                for (int guard = 0; guard < 2; guard++) {
                    DspProcessor dsp = new DspProcessor(FS);
                    dsp.configure(profile.toParams(gain, guard == 1));
                    double[] freqs = {100, 300, 1000, 2500, 4000, 8000};
                    for (double f : freqs) {
                        for (double level : new double[]{-60, -30, -12, -3, -0.1}) {
                            Stats s = run(dsp, f, level, 0.35, 0.25);
                            if (Double.isNaN(s.outRmsDb) || s.peak > worst) {
                                worst = s.peak;
                            }
                            if (Double.isNaN(s.outRmsDb) || s.peak > DspProcessor.CEILING + 0.002) {
                                failures++;
                                System.out.printf("UNSAFE %s gain %.0f guard %d f %.0f level %.1f peak %.4f%n",
                                        profile, gain, guard, f, level, s.peak);
                            }
                        }
                    }
                }
            }
        }
        System.out.printf("stress: peak over all profiles/levels = %.4f (ceiling %.3f), failures=%d%n",
                worst, DspProcessor.CEILING, failures);
        return failures;
    }

    private static int testNoiseReductionSafety() {
        int failures = 0;
        double worst = 0.0;
        for (HearingProfile profile : HearingProfile.values()) {
            for (float gain : new float[]{-6f, profile.baseGainDb, 12f}) {
                for (int guard = 0; guard < 2; guard++) {
                    for (int mode = NoiseReducer.MODE_LIGHT; mode < NoiseReducer.MODE_COUNT; mode++) {
                        DspProcessor dsp = new DspProcessor(FS);
                        dsp.configure(profile.toParams(gain, guard == 1, mode));
                        double[] freqs = {150, 1000, 3000, 6000};
                        for (double f : freqs) {
                            for (double level : new double[]{-40, -12, -1}) {
                                Stats s = run(dsp, f, level, 0.25, 0.15);
                                if (Double.isNaN(s.outRmsDb) || s.peak > worst) {
                                    worst = s.peak;
                                }
                                if (Double.isNaN(s.outRmsDb) || s.peak > DspProcessor.CEILING + 0.002) {
                                    failures++;
                                    System.out.printf("NR UNSAFE %s gain %.0f guard %d mode %d f %.0f level %.1f peak %.4f%n",
                                            profile, gain, guard, mode, f, level, s.peak);
                                }
                            }
                        }
                    }
                }
            }
        }
        System.out.printf("noise-reduction stress: peak over profiles/levels = %.4f (ceiling %.3f), failures=%d%n",
                worst, DspProcessor.CEILING, failures);
        return failures;
    }

    private static short[] tone(double freq, double amplitude, double seconds) {
        int n = (int) Math.round(FS * seconds);
        short[] x = new short[n];
        for (int i = 0; i < n; i++) {
            x[i] = (short) Math.round(amplitude * 32767.0 * Math.sin(2.0 * Math.PI * freq * i / FS));
        }
        return x;
    }

    private static void processAll(DspProcessor dsp, short[] input, short[] scratchOut) {
        int pos = 0;
        while (pos < input.length) {
            int n = Math.min(CHUNK, input.length - pos);
            short[] block = new short[n];
            System.arraycopy(input, pos, block, 0, n);
            dsp.process(block, scratchOut, n);
            pos += n;
        }
    }

    private static Stats runFrom(DspProcessor dsp, short[] signal) {
        int blockLen = CHUNK;
        double inSq = 0.0;
        double outSq = 0.0;
        double peak = 0.0;
        int outStart = 0;
        int outEnd = signal.length; // whole quiet probe: tests a few ms of hold then release
        int pos = 0;
        while (pos < signal.length) {
            int n = Math.min(blockLen, signal.length - pos);
            short[] block = new short[n];
            System.arraycopy(signal, pos, block, 0, n);
            short[] y = new short[n];
            dsp.process(block, y, n);
            for (int i = 0; i < n; i++) {
                double v = y[i] / 32768.0;
                int absIndex = pos + i;
                if (absIndex >= outStart && absIndex < outEnd) {
                    inSq += Math.pow(block[i] / 32768.0, 2);
                    outSq += v * v;
                    peak = Math.max(peak, Math.abs(v));
                }
            }
            pos += n;
        }
        int count = outEnd - outStart;
        Stats s = new Stats();
        s.inRmsDb = 10.0 * Math.log10(inSq / count + 1e-12);
        s.outRmsDb = 10.0 * Math.log10(outSq / count + 1e-12);
        s.peak = peak;
        return s;
    }

    private static Stats run(DspProcessor dsp, double freq, double inRmsDb, double seconds, double measureStartSec) {
        double amplitude = Math.pow(10.0, inRmsDb / 20.0) * Math.sqrt(2.0);
        int n = (int) Math.round(FS * seconds);
        int start = (int) (FS * measureStartSec);
        double inSq = 0.0, outSq = 0.0, peak = 0.0;
        int pos = 0;
        while (pos < n) {
            int len = Math.min(CHUNK, n - pos);
            short[] block = new short[len];
            for (int i = 0; i < len; i++) {
                block[i] = (short) Math.round(amplitude * 32767.0 * Math.sin(2.0 * Math.PI * freq * (pos + i) / FS));
            }
            short[] y = new short[len];
            dsp.process(block, y, len);
            for (int i = 0; i < len; i++) {
                if (pos + i >= start) {
                    inSq += Math.pow(block[i] / 32768.0, 2);
                    double v = y[i] / 32768.0;
                    outSq += v * v;
                    peak = Math.max(peak, Math.abs(v));
                }
            }
            pos += len;
        }
        int count = n - start;
        Stats s = new Stats();
        s.inRmsDb = 10.0 * Math.log10(inSq / count + 1e-12);
        s.outRmsDb = 10.0 * Math.log10(outSq / count + 1e-12);
        s.peak = peak;
        return s;
    }

    private static final class Stats {
        double inRmsDb;
        double outRmsDb;
        double peak;
    }
}
