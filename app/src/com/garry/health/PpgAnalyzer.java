// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * Pure-Java optical heart-rate / SpO2 estimator for a raw optical PPG sensor
 * stream (raw sensor type 65561, MAX86902 channels).
 *
 * Input channels are expected at ~100 Hz:
 *   channel 0 = infrared (IR) photoplethysmography (PPG)
 *   channel 1 = red PPG
 *   channel 2 = temperature (unused for estimation)
 *
 * This is a wellness estimator, not a medical device.
 */
public class PpgAnalyzer {
    private static final int CAP = 4096;
    private static final double FS = 50.0;          // analysis grid, Hz
    private static final double WINDOW_SEC = 8.0;   // maximum analysis window
    private static final double MIN_SPAN_SEC = 3.0; // need at least this much clean data
    private static final double SKIP_SEC = 0.5;     // filter warm-up to discard
    private static final double F_MIN = 0.66;       // 39.6 bpm
    private static final double F_MAX = 3.40;       // 204 bpm
    private static final double F_STEP = 0.02;
    private static final double HR_MIN = 40.0;
    private static final double HR_MAX = 190.0;

    // Finger presence thresholds. The clean no-finger baseline with both LEDs at
    // 128 is IR ~29k / RED ~26k; a finger raises the reflected DC to ~90k / ~103k.
    private static final double FINGER_DC_MIN_IR = 45_000.0;
    private static final double FINGER_DC_MIN_RED = 45_000.0;
    private static final double FINGER_MOD_MIN = 4.0e-4; // 0.04 % AC/DC modulation
    private static final double FINGER_AC_MIN = 25.0;    // raw ADC counts RMS
    // Good pulse / SpO2 thresholds.
    private static final double HR_SNR_MIN = 10.0;
    private static final double SPO2_RATIO_MIN = 0.15;
    private static final double SPO2_RATIO_MAX = 2.5;
    private static final double SPO2_CORR_MIN = 0.45;
    private static final double SPO2_RED_AC_MIN = 8.0;
    // Sensor-specific R offset: with LED currents at 128 the clean resting red/IR
    // ratio on this MAX86902 sits around 0.31-0.34. The offset maps that to
    // ~99 % on the empirical 110 - 25*R curve. Uncalibrated wellness estimate.
    private static final double SPO2_RATIO_OFFSET = 0.12;

    private final long[] ts = new long[CAP];
    private final float[] ir = new float[CAP];
    private final float[] red = new float[CAP];
    private final float[] temp = new float[CAP];
    private int head = 0; // next write position
    private int size = 0;
    private long sampleCount = 0;

    // Start of the current "clean" segment (reset after large contact / LED steps).
    private long cleanStartTs = Long.MIN_VALUE;
    private long redCleanStartTs = Long.MIN_VALUE;
    private boolean redLedOn = true;
    private double emaIr = Double.NaN;
    private double emaRed = Double.NaN;
    // Slow-adapting normalization scales keep the displayed waveform from jittering.
    private double waveScaleIr = Double.NaN;
    private double waveScaleRed = Double.NaN;

    private final ArrayDeque<Float> hrHist = new ArrayDeque<Float>();
    private final ArrayDeque<Float> spo2Hist = new ArrayDeque<Float>();

    public static class Analysis {
        public int samples;
        public double sampleRate;
        public double span;

        public boolean fingerPresent;
        public boolean stable;
        public boolean saturated;

        public boolean hrValid;
        public float hr;

        public boolean spo2Valid;
        public float spo2;
        public float ratio;

        public float snr;

        public float irDc;
        public float redDc;
        public float irAc;
        public float redAc;
        public float irMod;
        public float redMod;
        public float corr;

        // Normalized filtered waveforms for display, [-1, 1], 50 Hz, last ~4 s.
        public float[] waveIr = new float[0];
        public float[] waveRed = new float[0];

        public long timestampMs;
    }

    public synchronized void reset() {
        head = 0;
        size = 0;
        sampleCount = 0;
        cleanStartTs = Long.MIN_VALUE;
        redCleanStartTs = Long.MIN_VALUE;
        emaIr = Double.NaN;
        emaRed = Double.NaN;
        waveScaleIr = Double.NaN;
        waveScaleRed = Double.NaN;
        hrHist.clear();
        spo2Hist.clear();
    }

    /**
     * Tells the analyzer whether the RED LED is currently being driven. The IR
     * channel alone is used for finger detection; SpO2 is only estimated once a
     * clean segment of RED data (after the LED is turned on for a detected
     * finger) is available.
     */
    public synchronized void setRedLedOn(boolean on) {
        if (redLedOn == on) return;
        redLedOn = on;
        redCleanStartTs = Long.MIN_VALUE;
        if (!on) spo2Hist.clear();
    }

    public synchronized long getSampleCount() {
        return sampleCount;
    }

    public synchronized void addSample(long timestampNs, float vIr, float vRed, float vTemp) {
        if (size > 0) {
            long last = ts[(head - 1 + CAP) % CAP];
            if (timestampNs <= last) timestampNs = last + 1_000_000L;
        }
        if (Float.isNaN(vIr) || Float.isInfinite(vIr)) vIr = 0f;
        if (Float.isNaN(vRed) || Float.isInfinite(vRed)) vRed = 0f;

        // Detect large DC steps (finger placed/removed, LED current change).
        if (Double.isNaN(emaIr)) {
            emaIr = vIr;
            emaRed = vRed;
            if (redLedOn && vRed > FINGER_DC_MIN_RED) redCleanStartTs = timestampNs;
        } else {
            double dIr = Math.abs(vIr - emaIr);
            double dRed = Math.abs(vRed - emaRed);
            boolean stepIr = dIr > Math.max(400.0, Math.abs(emaIr) * 0.12);
            if (stepIr) {
                // Contact change (or global segment reset): both channels restart.
                cleanStartTs = timestampNs;
                redCleanStartTs = redLedOn ? timestampNs : Long.MIN_VALUE;
                emaIr = vIr;
                emaRed = vRed;
                hrHist.clear();
                spo2Hist.clear();
            } else {
                if (redLedOn) {
                    boolean stepRed = (emaRed > 800.0
                            && dRed > Math.max(400.0, Math.abs(emaRed) * 0.12))
                            || (redCleanStartTs == Long.MIN_VALUE && vRed > FINGER_DC_MIN_RED);
                    if (stepRed) {
                        // RED LED turned on (or red channel changed) while IR
                        // contact continues: restart only the RED segment.
                        redCleanStartTs = timestampNs;
                        spo2Hist.clear();
                    }
                }
                emaIr += 0.04 * (vIr - emaIr);
                emaRed += 0.04 * (vRed - emaRed);
            }
        }

        ts[head] = timestampNs;
        ir[head] = vIr;
        red[head] = vRed;
        temp[head] = vTemp;
        head = (head + 1) % CAP;
        if (size < CAP) size++;
        sampleCount++;
    }

    public synchronized Analysis analyze() {
        Analysis out = new Analysis();
        out.samples = size;
        out.timestampMs = System.currentTimeMillis();
        if (size < 120) return out;

        int oldestIdx = (head - size + CAP) % CAP;
        long newestTs = ts[(head - 1 + CAP) % CAP];

        // Find first sample index in ring at/after cleanStartTs.
        int startIdx = findStartIndex(oldestIdx, cleanStartTs);
        if (startIdx >= size) return out;
        int cleanCount = size - startIdx;
        long cleanOldestTs = ts[(oldestIdx + startIdx) % CAP];
        double avail = (newestTs - cleanOldestTs) / 1e9;
        out.span = avail;
        if (cleanCount < 100 || avail < MIN_SPAN_SEC) return out;

        int redStartIdx = size;
        int redCleanCount = 0;
        double availRed = 0.0;
        boolean haveRed = false;
        if (redLedOn) {
            redStartIdx = findStartIndex(oldestIdx, redCleanStartTs);
            if (redStartIdx < size) {
                redCleanCount = size - redStartIdx;
                long redOldestTs = ts[(oldestIdx + redStartIdx) % CAP];
                availRed = (newestTs - redOldestTs) / 1e9;
                haveRed = redCleanCount >= 50 && availRed > 0.0;
            }
        }

        // Estimate actual sample rate over the clean segment.
        if (cleanCount > 10) {
            long tFirst = ts[(oldestIdx + startIdx) % CAP];
            out.sampleRate = (cleanCount - 1) / Math.max(1e-6, (newestTs - tFirst) / 1e9);
        }

        double span = Math.min(avail, WINDOW_SEC);
        int n = (int) Math.round(span * FS) + 1;
        if (n < 50) return out;

        long startT = newestTs - (long) Math.round((n - 1) * 1e9 / FS);

        double[] rawIr = new double[n];
        double[] rawRed = new double[n];
        if (!resample(oldestIdx, startIdx, cleanCount, startT, n, ir, rawIr)) return out;
        if (haveRed) {
            resample(oldestIdx, redStartIdx, redCleanCount, startT, n, red, rawRed);
        }

        // Basic statistics over the resampled window.
        double meanIr = 0, meanRed = 0;
        double minIr = Double.MAX_VALUE, maxIr = -Double.MAX_VALUE;
        double maxAbsIr = 0, maxAbsRed = 0;
        for (int i = 0; i < n; i++) {
            meanIr += rawIr[i];
            meanRed += rawRed[i];
            if (rawIr[i] < minIr) minIr = rawIr[i];
            if (rawIr[i] > maxIr) maxIr = rawIr[i];
            if (Math.abs(rawIr[i]) > maxAbsIr) maxAbsIr = Math.abs(rawIr[i]);
            if (Math.abs(rawRed[i]) > maxAbsRed) maxAbsRed = Math.abs(rawRed[i]);
        }
        meanIr /= n;
        meanRed /= n;
        out.irDc = (float) meanIr;
        out.redDc = (float) meanRed;
        out.saturated = maxAbsIr > 258000 || (haveRed && maxAbsRed > 258000);

        if (meanIr <= 0 || (haveRed && meanRed < 0)) {
            out.stable = false;
            return out;
        }

        // Reject windows containing huge IR DC swings (contact movement / sensor reset).
        double rangeIr = maxIr - minIr;
        boolean dcStable = rangeIr < Math.max(250.0, meanIr * 0.35);
        out.stable = dcStable;

        // Band-pass filter both channels (0.6 Hz high-pass, 4.0 Hz low-pass).
        double[] filtIr = new double[n];
        double[] filtRed = new double[n];
        bandpass(rawIr, n, filtIr);
        if (haveRed) bandpass(rawRed, n, filtRed);

        int skip = (int) Math.round(SKIP_SEC * FS);
        if (skip > n / 3) skip = n / 3;
        int m = n - skip;
        if (m < 30) return out;

        // RMS AC and modulation.
        double irRms = rms(filtIr, skip, n);
        double redRms = haveRed ? rms(filtRed, skip, n) : 0.0;
        out.irAc = (float) irRms;
        out.redAc = (float) redRms;
        out.irMod = (float) (irRms / Math.max(1.0, Math.abs(meanIr)));
        out.redMod = haveRed ? (float) (redRms / Math.max(1.0, Math.abs(meanRed))) : 0f;

        // Display waveforms: last ~4 s of filtered signals, normalized to [-1,1].
        makeWaveforms(filtIr, filtRed, skip, n, out, haveRed);

        // Finger presence: reflected IR light must lift the IR DC well above the
        // bare-sensor baseline, and the IR channel must carry a pulsatile modulation.
        // (The RED LED is only switched on after a finger is detected.)
        boolean reflected = meanIr > FINGER_DC_MIN_IR;
        boolean irFinger = reflected && irRms > FINGER_AC_MIN && out.irMod > FINGER_MOD_MIN;
        out.fingerPresent = dcStable && irFinger;

        if (!out.fingerPresent) return out;

        // ---- Heart rate: harmonic-weighted DFT peak on the IR channel ----
        int nb = (int) Math.round((F_MAX - F_MIN) / F_STEP) + 1;
        double[] power = new double[nb];
        double[] seg = new double[m];
        double[] win = new double[m];
        double hannSum = 0;
        for (int i = 0; i < m; i++) {
            double h = 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (m - 1));
            win[i] = h;
            hannSum += h;
            seg[i] = filtIr[skip + i] * h;
        }
        for (int k = 0; k < nb; k++) {
            double f = F_MIN + k * F_STEP;
            power[k] = dftPower(seg, m, f);
        }
        double medianP = median(power);
        if (medianP < 1e-9) medianP = 1e-9;

        int bestK = -1;
        double bestScore = -1;
        for (int k = 0; k < nb; k++) {
            double f = F_MIN + k * F_STEP;
            double hr = f * 60.0;
            if (hr < HR_MIN || hr > HR_MAX) continue;
            // Harmonic-weighted score, but cap each harmonic's contribution at the
            // fundamental's own power so a subharmonic (f/2) cannot win just because
            // the true pulse frequency appears as its 2nd harmonic.
            double score = power[k];
            int k2 = (int) Math.round((2.0 * f - F_MIN) / F_STEP);
            if (k2 >= 0 && k2 < nb) score += 0.50 * Math.min(power[k], power[k2]);
            int k3 = (int) Math.round((3.0 * f - F_MIN) / F_STEP);
            if (k3 >= 0 && k3 < nb) score += 0.25 * Math.min(power[k], power[k3]);
            if (score > bestScore) {
                bestScore = score;
                bestK = k;
            }
        }

        if (bestK >= 0) {
            // Parabolic interpolation around the fundamental peak.
            double delta = 0.0;
            if (bestK > 0 && bestK < nb - 1) {
                double p0 = power[bestK - 1];
                double p1 = power[bestK];
                double p2 = power[bestK + 1];
                double denom = p0 - 2.0 * p1 + p2;
                if (Math.abs(denom) > 1e-12) {
                    delta = 0.5 * (p0 - p2) / denom;
                    if (delta > 1.0) delta = 1.0;
                    if (delta < -1.0) delta = -1.0;
                }
            }
            double freq = F_MIN + (bestK + delta) * F_STEP;
            double hrEst = freq * 60.0;
            double snr = power[bestK] / medianP;
            out.snr = (float) snr;

            if (!out.saturated && snr >= HR_SNR_MIN && hrEst >= HR_MIN && hrEst <= HR_MAX) {
                out.hrValid = true;
                hrHist.addLast((float) hrEst);
                while (hrHist.size() > 5) hrHist.removeFirst();
                out.hr = medianF(hrHist);
            }
        }

        // ---- SpO2: red/IR ratio of normalized AC, classic empirical calibration ----
        // Use a window covered by clean RED data (RED LED is only on with a finger),
        // so the ratio is not distorted while the RED trace is warming up.
        if (redLedOn && haveRed && availRed >= MIN_SPAN_SEC && redCleanCount >= 100
                && !out.saturated) {
            double spanO2 = Math.min(WINDOW_SEC, Math.min(avail, availRed));
            int n2 = (int) Math.round(spanO2 * FS) + 1;
            if (n2 >= 150) {
                long startT2 = newestTs - (long) Math.round((n2 - 1) * 1e9 / FS);
                double[] ir2 = new double[n2];
                double[] red2 = new double[n2];
                if (resample(oldestIdx, startIdx, cleanCount, startT2, n2, ir, ir2)
                        && resample(oldestIdx, redStartIdx, redCleanCount, startT2, n2, red, red2)) {
                    double meanIr2 = 0, meanRed2 = 0;
                    for (int i = 0; i < n2; i++) {
                        meanIr2 += ir2[i];
                        meanRed2 += red2[i];
                    }
                    meanIr2 /= n2;
                    meanRed2 /= n2;
                    double[] fIr2 = new double[n2];
                    double[] fRed2 = new double[n2];
                    bandpass(ir2, n2, fIr2);
                    bandpass(red2, n2, fRed2);
                    int skip2 = (int) Math.round(SKIP_SEC * FS);
                    if (skip2 > n2 / 3) skip2 = n2 / 3;
                    if (n2 - skip2 >= 30) {
                        double irRms2 = rms(fIr2, skip2, n2);
                        double redRms2 = rms(fRed2, skip2, n2);
                        out.redDc = (float) meanRed2;
                        out.redAc = (float) redRms2;
                        out.redMod = (float) (redRms2 / Math.max(1.0, Math.abs(meanRed2)));
                        if (meanRed2 > 1000.0 && redRms2 > SPO2_RED_AC_MIN) {
                            double modIr2 = irRms2 / Math.max(1.0, Math.abs(meanIr2));
                            double modRed2 = redRms2 / Math.max(1.0, Math.abs(meanRed2));
                            if (modIr2 > 1e-5 && modRed2 > 1e-5) {
                                double ratio = modRed2 / modIr2;
                                out.ratio = (float) ratio;
                                out.corr = (float) correlation(fIr2, fRed2, skip2, n2);
                                if (out.hrValid
                                        && ratio >= SPO2_RATIO_MIN && ratio <= SPO2_RATIO_MAX
                                        && out.corr >= SPO2_CORR_MIN) {
                                    // Empirical pulse-oximetry calibration curve + sensor offset.
                                    double spo2 = 110.0 - 25.0 * (ratio + SPO2_RATIO_OFFSET);
                                    if (spo2 > 100.0) spo2 = 100.0;
                                    if (spo2 < 70.0) spo2 = 70.0;
                                    out.spo2Valid = true;
                                    spo2Hist.addLast((float) spo2);
                                    while (spo2Hist.size() > 5) spo2Hist.removeFirst();
                                    out.spo2 = medianF(spo2Hist);
                                }
                            }
                        }
                    }
                }
            }
        }

        return out;
    }

    private int findStartIndex(int oldestIdx, long startTs) {
        if (startTs == Long.MIN_VALUE) return 0;
        // Ring is chronological from oldestIdx; linear scan is cheap.
        for (int i = 0; i < size; i++) {
            int idx = (oldestIdx + i) % CAP;
            if (ts[idx] >= startTs) return i;
        }
        return size;
    }

    private boolean resample(int oldestIdx, int startIdx, int cleanCount,
                             long startT, int n, float[] src, double[] dst) {
        int base = (oldestIdx + startIdx) % CAP;
        int p = 0;
        int lastClean = cleanCount - 1;
        long firstTs = ts[base];
        long lastTs = ts[(base + lastClean) % CAP];
        for (int k = 0; k < n; k++) {
            double t = startT + k * 1e9 / FS;
            if (t <= firstTs) {
                dst[k] = src[base];
                continue;
            }
            if (t >= lastTs) {
                dst[k] = src[(base + lastClean) % CAP];
                continue;
            }
            while (p < lastClean - 1) {
                int idxNext = (base + p + 1) % CAP;
                if (ts[idxNext] >= t) break;
                p++;
            }
            int idx = (base + p) % CAP;
            int idxNext = (base + p + 1) % CAP;
            long t0 = ts[idx];
            long t1 = ts[idxNext];
            double f = t1 > t0 ? (t - t0) / (double) (t1 - t0) : 0.0;
            if (f < 0) f = 0;
            if (f > 1) f = 1;
            dst[k] = src[idx] + f * (src[idxNext] - src[idx]);
        }
        return true;
    }

    /** RBJ biquad high-pass at 0.6 Hz, then low-pass at 4.0 Hz. */
    private static void bandpass(double[] x, int n, double[] y) {
        double fs = FS;
        double q = 0.70710678;

        // High-pass 0.6 Hz.
        double w0 = 2.0 * Math.PI * 0.6 / fs;
        double cosw = Math.cos(w0);
        double alpha = Math.sin(w0) / (2.0 * q);
        double a0 = 1.0 + alpha;
        double b0 = (1.0 + cosw) / 2.0 / a0;
        double b1 = -(1.0 + cosw) / a0;
        double b2 = (1.0 + cosw) / 2.0 / a0;
        double a1 = -2.0 * cosw / a0;
        double a2 = (1.0 - alpha) / a0;
        // Start from the first sample to avoid a huge DC step transient.
        double x1 = x[0], x2 = x[0], y1 = 0, y2 = 0;
        double[] hp = new double[n];
        for (int i = 0; i < n; i++) {
            double x0 = x[i];
            double v = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x0; y2 = y1; y1 = v;
            hp[i] = v;
        }

        // Low-pass 4.0 Hz.
        w0 = 2.0 * Math.PI * 4.0 / fs;
        cosw = Math.cos(w0);
        alpha = Math.sin(w0) / (2.0 * q);
        a0 = 1.0 + alpha;
        b0 = (1.0 - cosw) / 2.0 / a0;
        b1 = (1.0 - cosw) / a0;
        b2 = (1.0 - cosw) / 2.0 / a0;
        a1 = -2.0 * cosw / a0;
        a2 = (1.0 - alpha) / a0;
        x1 = x2 = hp[0];
        y1 = y2 = hp[0];
        for (int i = 0; i < n; i++) {
            double x0 = hp[i];
            double v = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x0; y2 = y1; y1 = v;
            y[i] = v;
        }
    }

    private static double dftPower(double[] seg, int m, double freq) {
        double w = -2.0 * Math.PI * freq / FS;
        double cw = Math.cos(w);
        double sw = Math.sin(w);
        double c = 1.0, s = 0.0;
        double re = 0.0, im = 0.0;
        for (int i = 0; i < m; i++) {
            double v = seg[i];
            re += v * c;
            im += v * s;
            double nc = c * cw - s * sw;
            s = s * cw + c * sw;
            c = nc;
        }
        return re * re + im * im;
    }

    private static double rms(double[] x, int from, int to) {
        double s = 0;
        int cnt = to - from;
        if (cnt <= 0) return 0;
        for (int i = from; i < to; i++) s += x[i] * x[i];
        return Math.sqrt(s / cnt);
    }

    private static double correlation(double[] a, double[] b, int from, int to) {
        int cnt = to - from;
        if (cnt < 4) return 0;
        double ma = 0, mb = 0;
        for (int i = from; i < to; i++) { ma += a[i]; mb += b[i]; }
        ma /= cnt; mb /= cnt;
        double cov = 0, va = 0, vb = 0;
        for (int i = from; i < to; i++) {
            double da = a[i] - ma;
            double db = b[i] - mb;
            cov += da * db;
            va += da * da;
            vb += db * db;
        }
        if (va <= 1e-12 || vb <= 1e-12) return 0;
        return cov / Math.sqrt(va * vb);
    }

    private void makeWaveforms(double[] filtIr, double[] filtRed, int skip, int n,
                               Analysis out, boolean haveRed) {
        int maxPts = (int) Math.round(4.0 * FS); // 200 points
        int start = Math.max(skip, n - maxPts);
        int len = n - start;
        if (len < 10) return;
        // Trim filter warm-up from the left of the display window if needed.
        out.waveIr = normalize(filtIr, start, len, false);
        if (haveRed) {
            out.waveRed = normalize(filtRed, start, len, true);
        } else {
            out.waveRed = new float[0];
            waveScaleRed = Double.NaN;
        }
    }

    private float[] normalize(double[] x, int start, int len, boolean red) {
        double mean = 0;
        for (int i = 0; i < len; i++) {
            mean += x[start + i];
        }
        mean /= len;
        double centeredMax = 1e-9;
        for (int i = 0; i < len; i++) {
            double a = Math.abs(x[start + i] - mean);
            if (a > centeredMax) centeredMax = a;
        }
        double prev = red ? waveScaleRed : waveScaleIr;
        double scale;
        if (Double.isNaN(prev)) {
            scale = centeredMax;
        } else {
            // Adapt faster upward (avoid clipping a suddenly larger pulse) and
            // slower downward (so amplitude does not jitter frame to frame).
            double factor = centeredMax > prev ? 0.35 : 0.12;
            scale = prev + factor * (centeredMax - prev);
        }
        if (scale < 1e-9) scale = 1e-9;
        if (red) waveScaleRed = scale; else waveScaleIr = scale;
        float[] res = new float[len];
        for (int i = 0; i < len; i++) {
            double v = (x[start + i] - mean) / scale;
            if (v > 1) v = 1;
            if (v < -1) v = -1;
            res[i] = (float) v;
        }
        return res;
    }

    private static double median(double[] values) {
        if (values == null || values.length == 0) return 0;
        double[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        int m = copy.length / 2;
        if ((copy.length & 1) == 1) return copy[m];
        return 0.5 * (copy[m - 1] + copy[m]);
    }

    private static float medianF(ArrayDeque<Float> deque) {
        if (deque.isEmpty()) return 0;
        float[] a = new float[deque.size()];
        int i = 0;
        for (float v : deque) a[i++] = v;
        Arrays.sort(a);
        int m = a.length / 2;
        if ((a.length & 1) == 1) return a[m];
        return 0.5f * (a[m - 1] + a[m]);
    }
}
