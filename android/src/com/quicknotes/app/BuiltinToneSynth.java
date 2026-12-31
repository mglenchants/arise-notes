package com.quicknotes.app;

/**
 * Pure-Java 16-bit PCM synthesizer for the 5 built-in Arise Notes ringtones.
 * Used by AlarmService via AudioTrack so built-in ringtones ring natively for 1 minute
 * even when the app / WebView is completely closed.
 */
public final class BuiltinToneSynth {

    public static final int SAMPLE_RATE = 22050;

    private BuiltinToneSynth() {}

    public static short[] generateLoopPcm(String presetId) {
        String id = presetId != null ? presetId : "system-arise";

        if ("shadow-pulse".equals(id)) {
            short[] buf = new short[(int) (SAMPLE_RATE * 1.75)];
            mixNote(buf, 196.0, 0.0, 0.42, 1, 0.36);
            mixNote(buf, 392.0, 0.14, 0.35, 0, 0.25);
            mixNote(buf, 659.25, 0.34, 0.45, 0, 0.28);
            mixNote(buf, 880.0, 0.56, 0.60, 1, 0.26);
            return buf;
        }

        if ("classic-alarm".equals(id)) {
            short[] buf = new short[(int) (SAMPLE_RATE * 1.15)];
            double[] offsets = {0.0, 0.16, 0.32, 0.48};
            for (double off : offsets) {
                mixNote(buf, 1046.5, off, 0.11, 2, 0.24);
            }
            return buf;
        }

        if ("crystal-chime".equals(id)) {
            short[] buf = new short[(int) (SAMPLE_RATE * 2.10)];
            mixNote(buf, 1046.5, 0.0, 0.55, 0, 0.28);
            mixNote(buf, 783.99, 0.22, 0.50, 0, 0.24);
            mixNote(buf, 1318.51, 0.44, 0.65, 0, 0.28);
            mixNote(buf, 1567.98, 0.72, 0.85, 0, 0.24);
            return buf;
        }

        if ("urgent-radar".equals(id)) {
            short[] buf = new short[(int) (SAMPLE_RATE * 1.40)];
            mixSweep(buf, 620.0, 1240.0, 0.0, 0.28, 0.30);
            mixSweep(buf, 620.0, 1240.0, 0.42, 0.28, 0.30);
            return buf;
        }

        // Default: "system-arise" (D5 -> F#5 -> A5 -> D6 crystalline arpeggio)
        short[] buf = new short[(int) (SAMPLE_RATE * 1.90)];
        mixNote(buf, 587.33, 0.0, 0.48, 1, 0.28);
        mixNote(buf, 739.99, 0.14, 0.48, 0, 0.26);
        mixNote(buf, 880.0, 0.28, 0.55, 0, 0.30);
        mixNote(buf, 1174.66, 0.44, 0.85, 1, 0.28);
        return buf;
    }

    /**
     * waveType: 0 = sine, 1 = triangle, 2 = soft square
     */
    private static void mixNote(short[] buf, double freq, double startSec, double durSec, int waveType, double amp) {
        int startSample = (int) (startSec * SAMPLE_RATE);
        int count = (int) (durSec * SAMPLE_RATE);
        int attack = Math.max(1, (int) (0.015 * SAMPLE_RATE));

        for (int i = 0; i < count; i++) {
            int idx = startSample + i;
            if (idx < 0 || idx >= buf.length) continue;

            double t = (double) i / SAMPLE_RATE;
            double env = i < attack
                    ? ((double) i / attack)
                    : Math.exp(-3.4 * ((double) (i - attack) / Math.max(1, count - attack)));

            double phase = (freq * t) % 1.0;
            double sample;
            if (waveType == 1) {
                sample = 4.0 * Math.abs(phase - 0.5) - 1.0; // triangle
            } else if (waveType == 2) {
                sample = phase < 0.5 ? 0.85 : -0.85; // crisp alarm square
            } else {
                sample = Math.sin(2.0 * Math.PI * phase); // pure sine
            }

            int mixed = buf[idx] + (int) (sample * env * amp * 32767.0);
            if (mixed > 32767) mixed = 32767;
            if (mixed < -32768) mixed = -32768;
            buf[idx] = (short) mixed;
        }
    }

    private static void mixSweep(short[] buf, double fStart, double fEnd, double startSec, double durSec, double amp) {
        int startSample = (int) (startSec * SAMPLE_RATE);
        int count = (int) (durSec * SAMPLE_RATE);
        int attack = Math.max(1, (int) (0.02 * SAMPLE_RATE));
        double phase = 0.0;

        for (int i = 0; i < count; i++) {
            int idx = startSample + i;
            if (idx < 0 || idx >= buf.length) continue;

            double progress = (double) i / Math.max(1, count);
            double freq = fStart * Math.pow(fEnd / fStart, progress);
            phase = (phase + freq / SAMPLE_RATE) % 1.0;

            double env = i < attack
                    ? ((double) i / attack)
                    : Math.exp(-2.8 * ((double) (i - attack) / Math.max(1, count - attack)));
            double sample = 4.0 * Math.abs(phase - 0.5) - 1.0;

            int mixed = buf[idx] + (int) (sample * env * amp * 32767.0);
            if (mixed > 32767) mixed = 32767;
            if (mixed < -32768) mixed = -32768;
            buf[idx] = (short) mixed;
        }
    }
}
