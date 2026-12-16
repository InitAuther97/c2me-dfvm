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
        double p1 = first.min() * second.min();
        double p2 = first.min() * second.max();
        double p3 = first.max() * second.min();
        double p4 = first.max() * second.max();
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
        if (!canBoundPow(base.min(), base.max(), base.isConstant(),
                exponent.min(), exponent.max(), exponent.isConstant())) return DoubleType.ALL;

        final double p1 = Math.pow(base.min(), exponent.min());
        final double p2 = Math.pow(base.min(), exponent.max());
        final double p3 = Math.pow(base.max(), exponent.min());
        final double p4 = Math.pow(base.max(), exponent.max());
        // An even positive integer power has an interior minimum at zero.
        final boolean zeroMinimum = exponent.isConstant() && exponent.min() > 0.0 && exponent.min() % 2.0 == 0.0
                && base.min() <= 0.0 && base.max() >= 0.0;
        return of(zeroMinimum ? 0.0 : min4(p1, p2, p3, p4), max4(p1, p2, p3, p4));
    }

    // The same domain checks apply to f32 bounds widened exactly to f64.
    static boolean canBoundPow(double baseMin, double baseMax, boolean constantBase,
                               double exponentMin, double exponentMax, boolean constantExponent) {
        if (constantBase && constantExponent) return true;
        if (constantExponent && Double.isFinite(exponentMin)) {
            if (exponentMin == 0.0) return true;
            // Negative powers across zero can have poles of either sign.
            if (exponentMin < 0.0 && baseMin <= 0.0 && baseMax >= 0.0) return false;
            if (baseMin >= 0.0) return true;
            // A nonintegral exponent with a negative base may produce NaN.
            return exponentMin == Math.rint(exponentMin);
        }
        // For positive bases, extrema occur at the four corners. The interior
        // case Math.pow(1, +/-infinity) can still produce NaN.
        return baseMin > 0.0 && !(baseMin <= 1.0 && baseMax >= 1.0
                && (Double.isInfinite(exponentMin) || Double.isInfinite(exponentMax)));
    }

    public static DoubleType min(DoubleType first, DoubleType second) {
        if (!first.isDetermined() || !second.isDetermined()) return DoubleType.TOP;
        return of(Math.min(first.min(), second.min()), Math.min(first.max(), second.max()));
    }

    public static DoubleType max(DoubleType first, DoubleType second) {
        if (!first.isDetermined() || !second.isDetermined()) return DoubleType.TOP;
        return of(Math.max(first.min(), second.min()), Math.max(first.max(), second.max()));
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
