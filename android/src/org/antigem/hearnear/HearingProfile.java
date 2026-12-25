package org.antigem.hearnear;

/**
 * Starting sound styles. None of these is a prescription: they are conservative
 * listening helpers for mild, mostly high-frequency difficulty, not a substitute
 * for an audiogram-based fitting.
 */
public enum HearingProfile {
    GENTLE(
            "Gentle", 4.0f,
            -1.0f, 4.0f, 0.0f,
            -18.0f, 1.5f, -22.0f, 2.0f,
            "A light lift for highs. Least amount of change."),
    CLEAR(
            "Clear speech", 6.0f,
            -2.0f, 5.5f, 2.0f,
            -20.0f, 1.8f, -26.0f, 2.8f,
            "Eases boomy lows and lifts the 2–4 kHz consonant range."),
    STRONG(
            "Strong", 9.0f,
            -2.5f, 6.5f, 2.5f,
            -22.0f, 2.0f, -28.0f, 3.2f,
            "More lift and firmer loud-sound control. Try only if Clear is too soft.");

    public static final float MIN_GAIN_DB = -6.0f;
    public static final float MAX_GAIN_DB = 12.0f;

    public final String label;
    public final float baseGainDb;
    public final float lowShelfDb;
    public final float highShelfDb;
    public final float presenceDb;
    public final float lowThrDb;
    public final float lowRatio;
    public final float highThrDb;
    public final float highRatio;
    public final String description;

    HearingProfile(String label, float baseGainDb, float lowShelfDb, float highShelfDb,
                   float presenceDb, float lowThrDb, float lowRatio, float highThrDb,
                   float highRatio, String description) {
        this.label = label;
        this.baseGainDb = baseGainDb;
        this.lowShelfDb = lowShelfDb;
        this.highShelfDb = highShelfDb;
        this.presenceDb = presenceDb;
        this.lowThrDb = lowThrDb;
        this.lowRatio = lowRatio;
        this.highThrDb = highThrDb;
        this.highRatio = highRatio;
        this.description = description;
    }

    public DspProcessor.Params toParams(float gainDb, boolean howlGuard) {
        return toParams(gainDb, howlGuard, NoiseReducer.MODE_OFF);
    }

    public DspProcessor.Params toParams(float gainDb, boolean howlGuard, int noiseReductionMode) {
        DspProcessor.Params p = new DspProcessor.Params();
        p.gainDb = clampGain(gainDb);
        p.lowShelfDb = lowShelfDb;
        p.highShelfDb = highShelfDb;
        p.presenceDb = presenceDb;
        p.lowThrDb = lowThrDb;
        p.lowRatio = lowRatio;
        p.highThrDb = highThrDb;
        p.highRatio = highRatio;
        p.howlGuard = howlGuard;
        p.noiseReduction = NoiseReducer.clampMode(noiseReductionMode);
        return p;
    }

    public static float clampGain(float gainDb) {
        if (gainDb < MIN_GAIN_DB) {
            return MIN_GAIN_DB;
        }
        if (gainDb > MAX_GAIN_DB) {
            return MAX_GAIN_DB;
        }
        return gainDb;
    }

    public static HearingProfile fromStored(String name) {
        if (name != null) {
            for (HearingProfile p : values()) {
                if (p.name().equals(name)) {
                    return p;
                }
            }
        }
        return CLEAR;
    }
}
