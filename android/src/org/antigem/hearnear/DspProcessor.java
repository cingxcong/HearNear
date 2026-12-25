package org.antigem.hearnear;

/**
 * Real-time hearing-companion DSP. Pure Java on purpose: it can be unit-tested
 * on a desktop JVM and has no Android dependencies.
 *
 * Chain: DC/rumble high-pass -> gentle low shelf + high shelf + presence EQ ->
 * conservative STFT noise reduction -> smoothed master gain -> 2-band
 * Linkwitz-Riley crossover -> per-band WDRC -> howl/loud-sound guard -> 2 ms
 * look-ahead limiter -> hard digital ceiling.
 *
 * The noise reducer adds one short STFT frame of latency (~5.3 ms at 48 kHz)
 * and is bypassable by setting Params.noiseReduction to MODE_OFF. The limiter
 * protects the earphones and the ear from digital clipping. It does NOT
 * calibrate sound pressure level at the eardrum: system volume, earphone
 * sensitivity and coupling all still matter.
 */
public final class DspProcessor {
    /** Digital output ceiling, about -1 dBFS. */
    public static final double CEILING = 0.89;
    public static final double GUARD_DUCK_GAIN = 0.251; // about -12 dB

    private static final double TWO_PI = 2.0 * Math.PI;

    public static final class Params {
        public float gainDb = 6f;
        public float lowShelfDb = -2f;
        public float highShelfDb = 5.5f;
        public float presenceDb = 2f;
        public float lowThrDb = -20f;
        public float lowRatio = 1.8f;
        public float highThrDb = -26f;
        public float highRatio = 2.8f;
        public boolean howlGuard = true;
        public int noiseReduction = NoiseReducer.MODE_OFF;

        public Params copy() {
            Params p = new Params();
            p.gainDb = gainDb;
            p.lowShelfDb = lowShelfDb;
            p.highShelfDb = highShelfDb;
            p.presenceDb = presenceDb;
            p.lowThrDb = lowThrDb;
            p.lowRatio = lowRatio;
            p.highThrDb = highThrDb;
            p.highRatio = highRatio;
            p.howlGuard = howlGuard;
            p.noiseReduction = noiseReduction;
            return p;
        }
    }

    private final int sampleRate;

    private final Biquad inputHighPass = new Biquad();
    private final Biquad lowShelf = new Biquad();
    private final Biquad highShelf = new Biquad();
    private final Biquad presence = new Biquad();
    private final Biquad lowPass1 = new Biquad();
    private final Biquad lowPass2 = new Biquad();
    private final Biquad highPass1 = new Biquad();
    private final Biquad highPass2 = new Biquad();
    private final Compressor lowComp = new Compressor();
    private final Compressor highComp = new Compressor();
    private final NoiseReducer noiseReducer;
    private final Limiter limiter;

    private double[] eqScratch = new double[0];
    private double[] nrScratch = new double[0];

    private final double gainSmoothCoeff;
    private final double guardAttackCoeff;
    private final double guardReleaseCoeff;

    private Params params = new Params();
    private boolean eqConfigured = false;
    private float appliedLowShelf;
    private float appliedHighShelf;
    private float appliedPresence;
    private float appliedLowThr;
    private float appliedLowRatio;
    private float appliedHighThr;
    private float appliedHighRatio;

    private double mainGain = 1.0;
    private double guardGain = 1.0;
    private double guardTarget = 1.0;
    private double loudAccumMs = 0.0;
    private double guardHoldMs = 0.0;
    private int guardTriggers = 0;
    private double lastInputLevelDb = -120.0;

    public DspProcessor(int sampleRate) {
        if (sampleRate < 16000 || sampleRate > 192000) {
            throw new IllegalArgumentException("Unsupported sample rate: " + sampleRate);
        }
        this.sampleRate = sampleRate;
        this.noiseReducer = new NoiseReducer(sampleRate);
        this.gainSmoothCoeff = onePole(0.012);      // ~12 ms master gain smoothing
        this.guardAttackCoeff = onePole(0.0015);    // 1.5 ms duck
        this.guardReleaseCoeff = onePole(0.8);      // slow ~0.8 s recovery
        this.limiter = new Limiter(sampleRate, 0.002, 0.0004, 0.150);

        inputHighPass.setHighPass(sampleRate, 80.0, 0.7071);
        lowPass1.setLowPass(sampleRate, 1100.0, 0.7071);
        lowPass2.setLowPass(sampleRate, 1100.0, 0.7071);
        highPass1.setHighPass(sampleRate, 1100.0, 0.7071);
        highPass2.setHighPass(sampleRate, 1100.0, 0.7071);
        lowComp.configure(sampleRate, -20f, 1.8f, 6.0, 100.0, 14.0);
        highComp.configure(sampleRate, -26f, 2.8f, 4.0, 70.0, 12.0);
        configure(new Params());
    }

    private double onePole(double tauSeconds) {
        return 1.0 - Math.exp(-1.0 / (tauSeconds * sampleRate));
    }

    public int getSampleRate() {
        return sampleRate;
    }

    /**
     * Applies a new parameter snapshot. Safe to call between process() calls
     * (the engine only calls it from its single audio thread).
     */
    public void configure(Params p) {
        if (p == null) {
            return;
        }
        params = p;
        if (!eqConfigured
                || appliedLowShelf != p.lowShelfDb
                || appliedHighShelf != p.highShelfDb
                || appliedPresence != p.presenceDb) {
            lowShelf.setLowShelf(sampleRate, 350.0, 0.7071, p.lowShelfDb);
            highShelf.setHighShelf(sampleRate, 2200.0, 0.7071, p.highShelfDb);
            presence.setPeaking(sampleRate, 3000.0, 1.0, p.presenceDb);
            appliedLowShelf = p.lowShelfDb;
            appliedHighShelf = p.highShelfDb;
            appliedPresence = p.presenceDb;
            eqConfigured = true;
        }
        if (appliedLowThr != p.lowThrDb || appliedLowRatio != p.lowRatio) {
            lowComp.configure(sampleRate, p.lowThrDb, p.lowRatio, 6.0, 100.0, 14.0);
            appliedLowThr = p.lowThrDb;
            appliedLowRatio = p.lowRatio;
        }
        if (appliedHighThr != p.highThrDb || appliedHighRatio != p.highRatio) {
            highComp.configure(sampleRate, p.highThrDb, p.highRatio, 4.0, 70.0, 12.0);
            appliedHighThr = p.highThrDb;
            appliedHighRatio = p.highRatio;
        }
    }

    public Params getParams() {
        return params;
    }

    public double getInputLevelDb() {
        return lastInputLevelDb;
    }

    public boolean isGuardActive() {
        return params.howlGuard && guardHoldMs > 0.0;
    }

    public int getGuardTriggers() {
        return guardTriggers;
    }

    public double getLimiterMinGainDb() {
        return limiter.minGainDb;
    }

    /** Processes 16-bit mono PCM. Returns the number of frames written. */
    public int process(short[] input, short[] output, int frames) {
        if (frames <= 0) {
            return 0;
        }
        double sumSq = 0.0;
        for (int i = 0; i < frames; i++) {
            double v = input[i] / 32768.0;
            sumSq += v * v;
        }
        double rawRms = Math.sqrt(sumSq / frames);
        lastInputLevelDb = 20.0 * Math.log10(rawRms + 1e-9);
        updateGuard(frames, lastInputLevelDb);

        if (eqScratch.length < frames) {
            eqScratch = new double[frames];
            nrScratch = new double[frames];
        }

        // Pre-EQ pass (same order as the browser Biquad chain).
        for (int i = 0; i < frames; i++) {
            double x = input[i] * (1.0 / 32768.0);
            x = inputHighPass.process(x);
            x = lowShelf.process(x);
            x = highShelf.process(x);
            x = presence.process(x);
            eqScratch[i] = x;
        }

        noiseReducer.process(eqScratch, nrScratch, frames, params.noiseReduction);

        double targetMainGain = Math.pow(10.0, params.gainDb / 20.0);
        for (int i = 0; i < frames; i++) {
            double x = nrScratch[i];

            mainGain += (targetMainGain - mainGain) * gainSmoothCoeff;
            x *= mainGain;

            double low = lowPass2.process(lowPass1.process(x));
            double high = highPass2.process(highPass1.process(x));
            low = lowComp.process(low);
            high = highComp.process(high);
            double y = low + high;

            guardGain += (guardTarget - guardGain)
                    * (guardTarget < guardGain ? guardAttackCoeff : guardReleaseCoeff);
            y *= guardGain;

            y = limiter.process(y);
            if (y > CEILING) {
                y = CEILING;
            } else if (y < -CEILING) {
                y = -CEILING;
            }
            output[i] = (short) Math.round(y * 32767.0);
        }
        return frames;
    }

    private void updateGuard(int frames, double inputDb) {
        double chunkMs = frames * 1000.0 / sampleRate;
        if (!params.howlGuard) {
            loudAccumMs = 0.0;
            guardHoldMs = 0.0;
            guardTarget = 1.0;
            return;
        }
        // A howling earphone/phone-mic loop or a very loud close sound drives
        // the raw microphone toward full scale for a sustained period.
        if (inputDb > -7.0) {
            loudAccumMs += chunkMs;
        } else {
            loudAccumMs = Math.max(0.0, loudAccumMs - 2.0 * chunkMs);
        }
        if (loudAccumMs >= 120.0) {
            loudAccumMs = 0.0;
            guardHoldMs = 300.0;
            guardTriggers++;
        }
        if (guardHoldMs > 0.0) {
            guardTarget = GUARD_DUCK_GAIN;
            guardHoldMs = Math.max(0.0, guardHoldMs - chunkMs);
        } else {
            guardTarget = 1.0;
        }
    }

    /** Second-order IIR section, transposed direct form II, double precision. */
    static final class Biquad {
        private double b0 = 1.0, b1, b2, a1, a2;
        private double z1, z2;

        void reset() {
            z1 = 0.0;
            z2 = 0.0;
        }

        double process(double x) {
            double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }

        private void normalize(double nb0, double nb1, double nb2, double na0, double na1, double na2) {
            b0 = nb0 / na0;
            b1 = nb1 / na0;
            b2 = nb2 / na0;
            a1 = na1 / na0;
            a2 = na2 / na0;
        }

        void setHighPass(double fs, double freq, double q) {
            double w0 = TWO_PI * freq / fs;
            double c = Math.cos(w0);
            double alpha = Math.sin(w0) / (2.0 * q);
            normalize((1.0 + c) / 2.0, -(1.0 + c), (1.0 + c) / 2.0,
                    1.0 + alpha, -2.0 * c, 1.0 - alpha);
        }

        void setLowPass(double fs, double freq, double q) {
            double w0 = TWO_PI * freq / fs;
            double c = Math.cos(w0);
            double alpha = Math.sin(w0) / (2.0 * q);
            normalize((1.0 - c) / 2.0, 1.0 - c, (1.0 - c) / 2.0,
                    1.0 + alpha, -2.0 * c, 1.0 - alpha);
        }

        void setPeaking(double fs, double freq, double q, double gainDb) {
            double a = Math.pow(10.0, gainDb / 40.0);
            double w0 = TWO_PI * freq / fs;
            double c = Math.cos(w0);
            double alpha = Math.sin(w0) / (2.0 * q);
            normalize(1.0 + alpha * a, -2.0 * c, 1.0 - alpha * a,
                    1.0 + alpha / a, -2.0 * c, 1.0 - alpha / a);
        }

        void setLowShelf(double fs, double freq, double q, double gainDb) {
            double a = Math.pow(10.0, gainDb / 40.0);
            double w0 = TWO_PI * freq / fs;
            double c = Math.cos(w0);
            double alpha = Math.sin(w0) / (2.0 * q);
            double sqrtA2Alpha = 2.0 * Math.sqrt(a) * alpha;
            normalize(a * ((a + 1.0) - (a - 1.0) * c + sqrtA2Alpha),
                    2.0 * a * ((a - 1.0) - (a + 1.0) * c),
                    a * ((a + 1.0) - (a - 1.0) * c - sqrtA2Alpha),
                    (a + 1.0) + (a - 1.0) * c + sqrtA2Alpha,
                    -2.0 * ((a - 1.0) + (a + 1.0) * c),
                    (a + 1.0) + (a - 1.0) * c - sqrtA2Alpha);
        }

        void setHighShelf(double fs, double freq, double q, double gainDb) {
            double a = Math.pow(10.0, gainDb / 40.0);
            double w0 = TWO_PI * freq / fs;
            double c = Math.cos(w0);
            double alpha = Math.sin(w0) / (2.0 * q);
            double sqrtA2Alpha = 2.0 * Math.sqrt(a) * alpha;
            normalize(a * ((a + 1.0) + (a - 1.0) * c + sqrtA2Alpha),
                    -2.0 * a * ((a - 1.0) + (a + 1.0) * c),
                    a * ((a + 1.0) + (a - 1.0) * c - sqrtA2Alpha),
                    (a + 1.0) - (a - 1.0) * c + sqrtA2Alpha,
                    2.0 * ((a - 1.0) - (a + 1.0) * c),
                    (a + 1.0) - (a - 1.0) * c - sqrtA2Alpha);
        }
    }

    /**
     * Feed-forward wide-dynamic-range compressor. RMS detector with a soft
     * knee and independent attack/release smoothing of the linear gain.
     */
    static final class Compressor {
        private double rmsCoeff;
        private double attackCoeff;
        private double releaseCoeff;
        private double thresholdDb;
        private double slope; // 1 - 1/ratio
        private double kneeDb = 8.0;
        private double power = 1e-12;
        private double gain = 1.0;

        void configure(int fs, double thresholdDb, double ratio, double attackMs,
                       double releaseMs, double rmsWindowMs) {
            this.thresholdDb = thresholdDb;
            this.slope = 1.0 - 1.0 / Math.max(1.0, ratio);
            this.rmsCoeff = 1.0 - Math.exp(-1.0 / (rmsWindowMs * 0.001 * fs));
            this.attackCoeff = 1.0 - Math.exp(-1.0 / (attackMs * 0.001 * fs));
            this.releaseCoeff = 1.0 - Math.exp(-1.0 / (releaseMs * 0.001 * fs));
        }

        void reset() {
            power = 1e-12;
            gain = 1.0;
        }

        double process(double x) {
            power += rmsCoeff * (x * x - power);
            double levelDb = 10.0 * Math.log10(power + 1e-12);
            double over = levelDb - thresholdDb;
            double reductionDb;
            if (over <= -kneeDb / 2.0) {
                reductionDb = 0.0;
            } else if (over >= kneeDb / 2.0) {
                reductionDb = slope * over;
            } else {
                double t = over + kneeDb / 2.0;
                reductionDb = slope * t * t / (2.0 * kneeDb);
            }
            double target = Math.pow(10.0, -reductionDb / 20.0);
            double coeff = target < gain ? attackCoeff : releaseCoeff;
            gain += (target - gain) * coeff;
            return x * gain;
        }
    }

    /**
     * Peak limiter with a short look-ahead delay. Gain starts moving toward the
     * needed attenuation before the delayed peak reaches the output.
     */
    static final class Limiter {
        private final double ceiling;
        private final int lookSamples;
        private final double[] delay;
        private final double attackCoeff;
        private final double releaseCoeff;
        private int index = 0;
        private double gain = 1.0;
        double minGainDb = 0.0;

        Limiter(int fs, double lookSeconds, double attackSeconds, double releaseSeconds) {
            this.ceiling = CEILING;
            this.lookSamples = Math.max(1, (int) Math.round(lookSeconds * fs));
            this.delay = new double[lookSamples];
            this.attackCoeff = 1.0 - Math.exp(-1.0 / (attackSeconds * fs));
            this.releaseCoeff = 1.0 - Math.exp(-1.0 / (releaseSeconds * fs));
        }

        void reset() {
            index = 0;
            gain = 1.0;
            minGainDb = 0.0;
            for (int i = 0; i < delay.length; i++) {
                delay[i] = 0.0;
            }
        }

        double process(double x) {
            double delayed = delay[index];
            delay[index] = x;
            index++;
            if (index >= lookSamples) {
                index = 0;
            }
            double ax = Math.abs(x);
            double target = ax > ceiling ? ceiling / ax : 1.0;
            double coeff = target < gain ? attackCoeff : releaseCoeff;
            gain += (target - gain) * coeff;
            if (gain < 0.0) {
                gain = 0.0;
            }
            double gDb = 20.0 * Math.log10(gain + 1e-12);
            if (gDb < minGainDb) {
                minGainDb = gDb;
            }
            return delayed * gain;
        }
    }
}
