package org.antigem.hearnear;

import java.util.Arrays;

/**
 * Conservative, low-latency single-channel noise reduction for speech.
 *
 * <p>Short-time spectral attenuation (STFT) with:
 * <ul>
 *   <li>5.3 ms analysis/synthesis frames at 48 kHz (50% overlap, sqrt-Hann
 *       window, exact overlap-add reconstruction);</li>
 *   <li>per-bin noise tracking with minimum statistics (Martin, 2001);</li>
 *   <li>decision-directed a priori SNR estimation (Ephraim &amp; Malah, 1984)
 *       and a magnitude Wiener gain;</li>
 *   <li>a modulation (gain floor) ceiling of 8 dB in Light or 12 dB in Strong
 *       and 3-bin gain smoothing to limit musical-noise artefacts.</li>
 * </ul>
 *
 * <p>This is not a source separator: it cannot remove babble or speech-like
 * noise without distorting speech, and the evidence for single-microphone
 * noise reduction shows benefits in comfort and annoyance more consistently
 * than in speech intelligibility. Off mode is an exact unity-gain STFT path
 * (still delayed by one frame); attenuation fades in over the first 500 ms.
 * The noise reducer never adds gain and never bypasses the downstream limiter.
 */
public final class NoiseReducer {
    public static final int MODE_OFF = 0;
    public static final int MODE_LIGHT = 1;
    public static final int MODE_STRONG = 2;

    public static final int MODE_COUNT = 3;
    public static final double LIGHT_MAX_ATTEN_DB = 8.0;
    public static final double STRONG_MAX_ATTEN_DB = 12.0;

    private static final double TARGET_FRAME_SEC = 0.005333; // ~256 @ 48 kHz
    private static final double SMOOTH_SEC = 0.05;
    private static final double SUBWINDOW_SEC = 0.5;
    private static final double NOISE_DOWN_SEC = 0.18;
    private static final double NOISE_UP_SEC = 0.75;
    private static final double MODE_SMOOTH_SEC = 0.08;
    private static final double WARMUP_SEC = 0.5;
    private static final double ALPHA_DD = 0.95;
    private static final double XI_MIN = 0.002; // -27 dB a priori SNR floor
    private static final double XI_MAX = 1000.0;
    private static final double NOISE_BIAS = 1.6;
    private static final double EPS = 1e-12;

    private final int sampleRate;
    private final int frameSize;
    private final int hop;
    private final int bins;
    private final double hopSec;

    private final double[] window;
    private final double[] cosTable;
    private final double[] sinTable;
    private final double[] inFrame;
    private final double[] ola;
    private final double[] fifo;
    private int fifoHead = 0;
    private int fifoTail = 0;
    private int fifoCount = 0;
    private int inFill = 0;

    private final double[] re;
    private final double[] im;
    private final double[] power;
    private final double[] smoothPower;
    private final double[] min1;
    private final double[] min2;
    private final double[] noisePsd;
    private final double[] prevClean;
    private final double[] rawGain;
    private final double[] smoothGain;

    private final double alphaSmooth;
    private final double alphaNoiseDown;
    private final double alphaNoiseUp;
    private final double alphaMode;
    private final int subWindowFrames;

    private boolean noiseInitialized = false;
    private boolean modeInitialized = false;
    private int subWindowCounter = 0;
    private long frameCount = 0;
    private double currentMaxAttenDb = 0.0;
    private double targetMaxAttenDb = 0.0;

    public NoiseReducer(int sampleRate) {
        if (sampleRate < 8000 || sampleRate > 192000) {
            throw new IllegalArgumentException("Unsupported sample rate: " + sampleRate);
        }
        this.sampleRate = sampleRate;
        int target = (int) Math.round(sampleRate * TARGET_FRAME_SEC);
        int n = 128;
        while (n < target && n < 1024) {
            n <<= 1;
        }
        this.frameSize = n;
        this.hop = n >> 1;
        this.bins = n / 2 + 1;
        this.hopSec = hop / (double) sampleRate;

        window = new double[n];
        for (int i = 0; i < n; i++) {
            window[i] = Math.sqrt(0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / n));
        }
        cosTable = new double[n / 2];
        sinTable = new double[n / 2];
        for (int i = 0; i < n / 2; i++) {
            double a = 2.0 * Math.PI * i / n;
            cosTable[i] = Math.cos(a);
            sinTable[i] = Math.sin(a);
        }

        inFrame = new double[n];
        ola = new double[n];
        fifo = new double[n];
        re = new double[n];
        im = new double[n];
        power = new double[bins];
        smoothPower = new double[bins];
        min1 = new double[bins];
        min2 = new double[bins];
        noisePsd = new double[bins];
        prevClean = new double[bins];
        rawGain = new double[bins];
        smoothGain = new double[bins];

        alphaSmooth = Math.exp(-hopSec / SMOOTH_SEC);
        alphaNoiseDown = Math.exp(-hopSec / NOISE_DOWN_SEC);
        alphaNoiseUp = Math.exp(-hopSec / NOISE_UP_SEC);
        alphaMode = 1.0 - Math.exp(-hopSec / MODE_SMOOTH_SEC);
        subWindowFrames = Math.max(8, (int) Math.round(SUBWINDOW_SEC / hopSec));
        reset();
    }

    public int getSampleRate() {
        return sampleRate;
    }

    /** Frame size in samples (256 at 48 kHz). */
    public int getFrameSize() {
        return frameSize;
    }

    /** Added latency in samples when the reducer is in the path. */
    public int getLatencySamples() {
        return frameSize - 1;
    }

    public double getLatencyMs() {
        return getLatencySamples() * 1000.0 / sampleRate;
    }

    /** Maximum attenuation currently being applied (dB). */
    public double getCurrentMaxAttenuationDb() {
        return currentMaxAttenDb;
    }

    public static double maxAttenuationDbForMode(int mode) {
        if (mode == MODE_STRONG) {
            return STRONG_MAX_ATTEN_DB;
        }
        if (mode == MODE_LIGHT) {
            return LIGHT_MAX_ATTEN_DB;
        }
        return 0.0;
    }

    public static int clampMode(int mode) {
        if (mode < MODE_OFF || mode >= MODE_COUNT) {
            return MODE_OFF;
        }
        return mode;
    }

    public void reset() {
        Arrays.fill(inFrame, 0.0);
        Arrays.fill(ola, 0.0);
        Arrays.fill(fifo, 0.0);
        fifoHead = 0;
        fifoTail = 0;
        fifoCount = 0;
        inFill = 0;
        Arrays.fill(re, 0.0);
        Arrays.fill(im, 0.0);
        Arrays.fill(power, 0.0);
        Arrays.fill(smoothPower, 0.0);
        Arrays.fill(min1, Double.POSITIVE_INFINITY);
        Arrays.fill(min2, Double.POSITIVE_INFINITY);
        Arrays.fill(noisePsd, 0.0);
        Arrays.fill(prevClean, 0.0);
        Arrays.fill(rawGain, 1.0);
        Arrays.fill(smoothGain, 1.0);
        noiseInitialized = false;
        modeInitialized = false;
        subWindowCounter = 0;
        frameCount = 0;
        currentMaxAttenDb = 0.0;
        targetMaxAttenDb = 0.0;
    }

    /**
     * Processes a block of mono samples. The output is delayed by one STFT
     * frame (5.3 ms at 48 kHz). Inputs and outputs may be the same array only
     * if copied beforehand; use separate arrays.
     */
    public void process(double[] input, double[] output, int frames, int mode) {
        if (frames <= 0) {
            return;
        }
        mode = clampMode(mode);
        targetMaxAttenDb = maxAttenuationDbForMode(mode);
        if (!modeInitialized) {
            currentMaxAttenDb = targetMaxAttenDb;
            modeInitialized = true;
        }
        for (int i = 0; i < frames; i++) {
            inFrame[inFill++] = input[i];
            if (inFill == frameSize) {
                processFrame();
                System.arraycopy(inFrame, hop, inFrame, 0, frameSize - hop);
                inFill = hop;
            }
            double y = 0.0;
            if (fifoCount > 0) {
                y = fifo[fifoHead];
                fifoHead++;
                if (fifoHead >= fifo.length) {
                    fifoHead = 0;
                }
                fifoCount--;
            }
            output[i] = y;
        }
    }

    private void processFrame() {
        for (int i = 0; i < frameSize; i++) {
            re[i] = inFrame[i] * window[i];
            im[i] = 0.0;
        }
        fft(false);
        for (int k = 0; k < bins; k++) {
            power[k] = re[k] * re[k] + im[k] * im[k] + EPS;
        }

        if (!noiseInitialized) {
            for (int k = 0; k < bins; k++) {
                smoothPower[k] = power[k];
                min1[k] = power[k];
                min2[k] = power[k];
                noisePsd[k] = power[k] * NOISE_BIAS;
                prevClean[k] = power[k];
            }
            noiseInitialized = true;
            subWindowCounter = 0;
        } else {
            for (int k = 0; k < bins; k++) {
                double sp = alphaSmooth * smoothPower[k] + (1.0 - alphaSmooth) * power[k];
                smoothPower[k] = sp;
                if (sp < min1[k]) {
                    min1[k] = sp;
                }
                double target = Math.min(min1[k], min2[k]) * NOISE_BIAS;
                double coeff = target < noisePsd[k] ? alphaNoiseDown : alphaNoiseUp;
                double updated = noisePsd[k] + (1.0 - coeff) * (target - noisePsd[k]);
                noisePsd[k] = updated > EPS ? updated : EPS;
            }
            subWindowCounter++;
            if (subWindowCounter >= subWindowFrames) {
                System.arraycopy(min1, 0, min2, 0, bins);
                System.arraycopy(smoothPower, 0, min1, 0, bins);
                subWindowCounter = 0;
            }
        }

        frameCount++;
        currentMaxAttenDb += (targetMaxAttenDb - currentMaxAttenDb) * alphaMode;
        double floorDb = currentMaxAttenDb;
        double floor = floorDb < 0.01 ? 1.0 : Math.pow(10.0, -floorDb / 20.0);
        double warmup = Math.min(1.0, (frameCount - 1) * hopSec / WARMUP_SEC);

        for (int k = 0; k < bins; k++) {
            double npsd = noisePsd[k] + EPS;
            double gamma = power[k] / npsd;
            double xi = ALPHA_DD * (prevClean[k] / npsd)
                    + (1.0 - ALPHA_DD) * Math.max(gamma - 1.0, 0.0);
            if (xi < XI_MIN) {
                xi = XI_MIN;
            } else if (xi > XI_MAX) {
                xi = XI_MAX;
            }
            double g = Math.sqrt(xi / (1.0 + xi));
            if (g < floor) {
                g = floor;
            } else if (g > 1.0) {
                g = 1.0;
            }
            rawGain[k] = g;
        }

        // Smooth the attenuation across neighbouring bins to reduce isolated
        // spectral peaks (musical noise), then apply warm-up and time floor.
        for (int k = 0; k < bins; k++) {
            double g;
            if (k == 0) {
                g = 0.75 * rawGain[0] + 0.25 * rawGain[1];
            } else if (k == bins - 1) {
                g = 0.25 * rawGain[k - 1] + 0.75 * rawGain[k];
            } else {
                g = 0.25 * rawGain[k - 1] + 0.5 * rawGain[k] + 0.25 * rawGain[k + 1];
            }
            if (g < floor) {
                g = floor;
            } else if (g > 1.0) {
                g = 1.0;
            }
            double gOut = 1.0 - warmup * (1.0 - g);
            smoothGain[k] = gOut;
            prevClean[k] = gOut * gOut * power[k];
        }

        for (int k = 0; k < bins; k++) {
            re[k] *= smoothGain[k];
            im[k] *= smoothGain[k];
        }
        for (int k = 1; k < frameSize / 2; k++) {
            re[frameSize - k] = re[k];
            im[frameSize - k] = -im[k];
        }
        im[0] = 0.0;
        im[frameSize / 2] = 0.0;
        fft(true);

        for (int i = 0; i < frameSize; i++) {
            ola[i] += re[i] * window[i];
        }
        for (int i = 0; i < hop; i++) {
            fifo[fifoTail] = ola[i];
            fifoTail++;
            if (fifoTail >= fifo.length) {
                fifoTail = 0;
            }
            fifoCount++;
        }
        System.arraycopy(ola, hop, ola, 0, frameSize - hop);
        Arrays.fill(ola, frameSize - hop, frameSize, 0.0);
    }

    private void fft(boolean inverse) {
        int n = frameSize;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            while ((j & bit) != 0) {
                j ^= bit;
                bit >>= 1;
            }
            j ^= bit;
            if (i < j) {
                double tr = re[i];
                re[i] = re[j];
                re[j] = tr;
                double ti = im[i];
                im[i] = im[j];
                im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            int half = len >> 1;
            int step = n / len;
            for (int i = 0; i < n; i += len) {
                for (int j = 0; j < half; j++) {
                    int idx = j * step;
                    double wr = cosTable[idx];
                    double wi = inverse ? sinTable[idx] : -sinTable[idx];
                    int u = i + j;
                    int v = u + half;
                    double vr = re[v] * wr - im[v] * wi;
                    double vi = re[v] * wi + im[v] * wr;
                    re[v] = re[u] - vr;
                    im[v] = im[u] - vi;
                    re[u] += vr;
                    im[u] += vi;
                }
            }
        }
        if (inverse) {
            double inv = 1.0 / n;
            for (int i = 0; i < n; i++) {
                re[i] *= inv;
                im[i] *= inv;
            }
        }
    }
}
