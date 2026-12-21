package net.lipkau.binnacle.probe;

import java.util.Arrays;
import java.util.Locale;

/**
 * Turns microphone samples into a few numbers, so a report can compare microphones without containing any sound.
 * Free of Android classes so it can be tested on a JVM.
 */
final class Levels {
    /** 100 ms windows at any sample rate are close enough for "how loud, how steady". */
    static final int WINDOW_MS = 100;
    private static final int FFT = 1024;
    /** Telephone speech is 300-3400 Hz; wideband calls reach about 7000 Hz. */
    static final int[] BAND_EDGES_HZ = {0, 300, 1000, 3400, 7000};
    private static final short CLIP = 32700;

    private final int sampleRate;
    private final int window;
    private double[] windowDb = new double[64];
    private int windows;
    private double sum;
    private int inWindow;
    private long samples;
    private long clipped;
    private int peak;
    private long dc;
    private final double[] frame = new double[FFT];
    private int inFrame;
    private final double[] bands = new double[BAND_EDGES_HZ.length];

    Levels(int sampleRate) {
        this.sampleRate = sampleRate;
        this.window = Math.max(1, sampleRate * WINDOW_MS / 1000);
    }

    void add(short[] buffer, int count) {
        for (int i = 0; i < count; i++) {
            int s = buffer[i];
            samples++;
            dc += s;
            int a = Math.abs(s);
            if (a > peak) peak = a;
            if (a >= CLIP) clipped++;
            sum += (double) s * s;
            if (++inWindow == window) {
                if (windows == windowDb.length) windowDb = Arrays.copyOf(windowDb, windows * 2);
                windowDb[windows++] = db(Math.sqrt(sum / window));
                sum = 0;
                inWindow = 0;
            }
            frame[inFrame++] = s;
            if (inFrame == FFT) {
                spectrum();
                inFrame = 0;
            }
        }
    }

    /** One line of numbers: levels in dBFS (0 is the loudest possible), band shares in percent of the energy. */
    String summary() {
        if (windows == 0) return "no sound received";
        double[] sorted = Arrays.copyOf(windowDb, windows);
        Arrays.sort(sorted);
        StringBuilder s = new StringBuilder(String.format(Locale.ROOT,
                "quiet_dbfs %.1f, median_dbfs %.1f, loud_dbfs %.1f, peak_dbfs %.1f, clipped_pct %.2f, dc_offset %d",
                percentile(sorted, 10), percentile(sorted, 50), percentile(sorted, 90), db(peak),
                100.0 * clipped / samples, Math.round((double) dc / samples)));
        double total = 0;
        for (double b : bands) total += b;
        for (int i = 0; i < bands.length; i++) {
            String top = i + 1 < BAND_EDGES_HZ.length ? Integer.toString(BAND_EDGES_HZ[i + 1]) : "up";
            s.append(String.format(Locale.ROOT, ", band_%d_%s_pct %.1f", BAND_EDGES_HZ[i], top, total == 0 ? 0 : 100 * bands[i] / total));
        }
        return s.toString();
    }

    double medianDb() {
        if (windows == 0) return Double.NEGATIVE_INFINITY;
        double[] sorted = Arrays.copyOf(windowDb, windows);
        Arrays.sort(sorted);
        return percentile(sorted, 50);
    }

    double peakDb() {
        return db(peak);
    }

    private static double percentile(double[] sorted, int p) {
        return sorted[Math.min(sorted.length - 1, sorted.length * p / 100)];
    }

    private static double db(double amplitude) {
        return amplitude <= 0 ? -120 : Math.max(-120, 20 * Math.log10(amplitude / 32768.0));
    }

    /** Adds one frame's energy to the bands. A plain radix-2 FFT with a Hann window. */
    private void spectrum() {
        double[] re = new double[FFT];
        double[] im = new double[FFT];
        for (int i = 0; i < FFT; i++) re[i] = frame[i] * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (FFT - 1)));
        for (int i = 1, j = 0; i < FFT; i++) {
            int bit = FFT >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i];
                re[i] = re[j];
                re[j] = t;
            }
        }
        for (int len = 2; len <= FFT; len <<= 1) {
            double angle = -2 * Math.PI / len;
            for (int i = 0; i < FFT; i += len) {
                for (int k = 0; k < len / 2; k++) {
                    double wr = Math.cos(angle * k);
                    double wi = Math.sin(angle * k);
                    int a = i + k;
                    int b = a + len / 2;
                    double xr = re[b] * wr - im[b] * wi;
                    double xi = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - xr;
                    im[b] = im[a] - xi;
                    re[a] += xr;
                    im[a] += xi;
                }
            }
        }
        for (int k = 1; k < FFT / 2; k++) {
            double hz = (double) k * sampleRate / FFT;
            int band = BAND_EDGES_HZ.length - 1;
            while (band > 0 && hz < BAND_EDGES_HZ[band]) band--;
            bands[band] += re[k] * re[k] + im[k] * im[k];
        }
    }
}
