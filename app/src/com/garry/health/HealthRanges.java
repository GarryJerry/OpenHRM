// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import android.content.Context;

/**
 * Resting pulse and SpO2 reference ranges from MedlinePlus and the FDA
 * plus range-based wellness assessment helpers.
 *
 * These are general population reference ranges and a wellness estimate, not
 * a diagnosis or a medical device.
 */
public final class HealthRanges {
    public static final int SPO2_LOW = 95;
    public static final int SPO2_HIGH = 100;

    private HealthRanges() {
    }

    public static final class Band {
        public final int labelRes;
        public final int pulseLow;
        public final int pulseHigh;

        Band(int labelRes, int pulseLow, int pulseHigh) {
            this.labelRes = labelRes;
            this.pulseLow = pulseLow;
            this.pulseHigh = pulseHigh;
        }

        public String label(Context context) {
            return context.getString(labelRes);
        }
    }

    public static final class Assessment {
        /** Position of the indicator on the estimate bar (0 = left, 1 = right). */
        public final float position;
        public final String label;

        Assessment(float position, String label) {
            this.position = position;
            this.label = label;
        }
    }

    /** Selects the reference band for an age given in whole years. */
    public static Band forAge(int age) {
        if (age <= 0) return new Band(R.string.range_newborn, 100, 160);
        if (age <= 2) return new Band(R.string.range_toddler, 80, 130);
        if (age <= 5) return new Band(R.string.range_preschool, 80, 120);
        if (age <= 10) return new Band(R.string.range_school_age, 70, 110);
        if (age <= 14) return new Band(R.string.range_adolescent, 60, 105);
        if (age <= 64) return new Band(R.string.range_teen_adult, 60, 100);
        return new Band(R.string.range_older_adult, 60, 100);
    }

    /**
     * Scores a resting heart rate against the normal resting range for the
     * age. The heart-rate bar is symmetric, so 0.5 is the centre of the normal
     * range (green) and values outside the range move toward the red ends.
     */
    public static Assessment assessHr(Context context, float hr, int age) {
        if (age < 0) return new Assessment(0.5f, "");
        Band b = forAge(age);
        double center = (b.pulseLow + b.pulseHigh) / 2.0;
        double half = (b.pulseHigh - b.pulseLow) / 2.0;
        double dev = (hr - center) / half; // -1..1 inside the normal range

        double pos;
        if (Math.abs(dev) <= 1.0) {
            pos = 0.5 + 0.20 * dev;
        } else {
            double excess = Math.min(1.0, Math.abs(dev) - 1.0);
            pos = 0.5 + Math.signum(dev) * (0.20 + 0.30 * excess);
        }
        pos = Math.max(0.02, Math.min(0.98, pos));

        String label;
        if (Math.abs(dev) <= 1.0) {
            label = context.getString(R.string.assess_normal);
        } else if (dev > 0) {
            label = context.getString(dev <= 1.5
                    ? R.string.assess_above_normal : R.string.assess_high);
        } else {
            label = context.getString(dev >= -1.5
                    ? R.string.assess_below_normal : R.string.assess_low);
        }
        return new Assessment((float) pos, label);
    }

    /**
     * Scores SpO2 on the one-directional red-to-green bar. Normal resting SpO2
     * is 95-100 % for every age band in the reference table.
     */
    public static Assessment assessSpo2(Context context, float spo2) {
        double pos;
        String label;
        if (spo2 >= SPO2_LOW) {
            double t = Math.max(0.0, Math.min(1.0, (spo2 - SPO2_LOW) / (SPO2_HIGH - SPO2_LOW)));
            pos = 0.80 + 0.18 * t;
            label = context.getString(R.string.assess_normal);
        } else if (spo2 >= 90f) {
            pos = 0.25 + 0.50 * (spo2 - 90.0) / 5.0;
            label = context.getString(R.string.assess_below_normal);
        } else if (spo2 >= 85f) {
            pos = 0.06 + 0.18 * (spo2 - 85.0) / 5.0;
            label = context.getString(R.string.assess_low);
        } else {
            pos = 0.02;
            label = context.getString(R.string.assess_low);
        }
        pos = Math.max(0.02, Math.min(0.98, pos));
        return new Assessment((float) pos, label);
    }

    public static String referenceTableText(Context context) {
        return context.getString(R.string.reference_table);
    }
}
