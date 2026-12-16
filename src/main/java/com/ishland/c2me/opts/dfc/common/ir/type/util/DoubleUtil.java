package com.ishland.c2me.opts.dfc.common.ir.type.util;

import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;

public class DoubleUtil {

    public static DoubleType add(DoubleType first, DoubleType second) {
        if (!first.isDetermined() || !second.isDetermined()) return DoubleType.TOP;
        return of(first.min() + second.min(), first.max() + second.max());
    }

    public static DoubleType sub(DoubleType first, DoubleType second) {
        if (!first.isDetermined() || !second.isDetermined()) return DoubleType.TOP;
        return of(first.min() - second.max(), first.max() - second.min());
    }

    public static DoubleType mul(DoubleType first, DoubleType second) {
        if (!first.isDetermined() || !second.isDetermined()) return DoubleType.TOP;
        final double p1 = intervalProduct(first.min(), second.min());
        final double p2 = intervalProduct(first.min(), second.max());
        final double p3 = intervalProduct(first.max(), second.min());
        final double p4 = intervalProduct(first.max(), second.max());
        return of(min4(p1, p2, p3, p4), max4(p1, p2, p3, p4));
    }

    public static DoubleType div(DoubleType first, DoubleType second) {
        if (!first.isDetermined() || !second.isDetermined()) return DoubleType.TOP;
        if (second.min() <= 0.0 && second.max() >= 0.0) {
            if (second.isConstant()) return DoubleType.ALL;
            if (first.isConstant() && first.min() == 0.0) return first;
            if (second.min() < 0.0 && second.max() > 0.0) return DoubleType.ALL;
            if (first.min() < 0.0 && first.max() > 0.0) return DoubleType.ALL;

            // Normalize the divisor to (0, bound] and take the limit from above.
            final boolean positive = second.min() == 0.0;
            final double bound = positive ? second.max() : -second.min();
            final double min = positive ? first.min() : -first.max();
            final double max = positive ? first.max() : -first.min();
            if (min == max && Double.isInfinite(min)) return DoubleType.constant(min);
            return DoubleType.range(min < 0.0 ? Double.NEGATIVE_INFINITY : min / bound,
                    max > 0.0 ? Double.POSITIVE_INFINITY : max / bound);
        }
        double q1 = first.min() / second.min();
        double q2 = first.min() / second.max();
        double q3 = first.max() / second.min();
        double q4 = first.max() / second.max();
        return of(min4(q1, q2, q3, q4), max4(q1, q2, q3, q4));
    }

    public static DoubleType sqrt(DoubleType input) {
        if (!input.isDetermined()) return DoubleType.TOP;
        if (input.min() < 0.0) return DoubleType.ALL; // NaN possible
        return of(Math.sqrt(input.min()), Math.sqrt(input.max()));
    }

    public static DoubleType pow(DoubleType base, DoubleType exponent) {
        if (!base.isDetermined() || !exponent.isDetermined()) return DoubleType.TOP;
        final var bounds = new PowerRange(base.min(), base.max(), exponent.min(), exponent.max(), Double.PRECISION);
        final double min = bounds.min();
        final double max = bounds.max();
        if (min == Double.NEGATIVE_INFINITY && max == Double.POSITIVE_INFINITY) return DoubleType.ALL;
        return of(min, max);
    }

    public static DoubleType min(DoubleType first, DoubleType second) {
        if (!first.isDetermined() || !second.isDetermined()) return DoubleType.TOP;
        return of(Math.min(first.min(), second.min()), Math.min(first.max(), second.max()));
    }

    public static DoubleType max(DoubleType first, DoubleType second) {
        if (!first.isDetermined() || !second.isDetermined()) return DoubleType.TOP;
        return of(Math.max(first.min(), second.min()), Math.max(first.max(), second.max()));
    }

    // Vanilla's interval arithmetic treats zero times an infinite bound as zero.
    private static double intervalProduct(double first, double second) {
        return first != 0.0 && second != 0.0 ? first * second : 0.0;
    }

    private static DoubleType of(double min, double max) {
        if (!(min <= max)) return DoubleType.ALL;
        return DoubleType.range(min, max);
    }

    private static double min4(double a, double b, double c, double d) {
        return Math.min(Math.min(a, b), Math.min(c, d));
    }

    private static double max4(double a, double b, double c, double d) {
        return Math.max(Math.max(a, b), Math.max(c, d));
    }
}
