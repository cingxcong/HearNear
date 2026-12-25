package org.antigem.hearnear;

/** Desktop JVM checks for the DSP core: javac + java, no Android needed. */
public final class DspSelfTest {
    private static final int FS = 48000;
    private static final int CHUNK = 256;

    public static void main(String[] args) {
        int failures = 0;
        failures += testFlatChain();
        failures += testLevelsAndSafety();
        failures += testHowlGuard();
        failures += testProfilesAndExtremes();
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
