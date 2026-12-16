package com.ishland.c2me.opts.dfc.common.ir.type.util;

/// Bounds the defined results of Math.pow for determined input intervals.
/// Narrowing to f32 is monotone, so FloatUtil can round just the final bounds.
final class PowerRange {
    private final double exponentMin;
    private final double exponentMax;
    private final int precision;
    private double min = Double.POSITIVE_INFINITY;
    private double max = Double.NEGATIVE_INFINITY;

    PowerRange(double baseMin, double baseMax, double exponentMin, double exponentMax, int precision) {
        this.exponentMin = exponentMin;
        this.exponentMax = exponentMax;
        this.precision = precision;

        // For each exponent, pow is monotone on either side of zero.
        if (baseMin == baseMax) {
            includeBase(baseMin);
            return;
        }
        if (baseMin != 0.0) includeBase(baseMin);
        if (baseMax != 0.0) includeBase(baseMax);
        if (baseMin <= 0.0 && baseMax >= 0.0) {
            // The sign selects the side of the limit for negative odd powers.
            if (baseMin < 0.0) includeBase(-0.0);
            if (baseMax > 0.0) includeBase(0.0);
        }
    }

    double min() {
        return min;
    }

    double max() {
        return max;
    }

    private void includeBase(double base) {
        if (exponentMin == exponentMax) {
            include(Math.pow(base, exponentMin));
        } else if (base == 1.0) {
            // 1 raised to either infinity is NaN, but every finite exponent yields 1.
            include(1.0);
        } else if (Math.copySign(1.0, base) > 0.0) {
            includeEndpoints(base, exponentMin, exponentMax);
        } else {
            includeNegative(base);
        }
    }

    private void includeNegative(double base) {
        // For -0 and -infinity, nonintegral exponents also have defined
        // results. They follow the positive magnitude, unlike odd integers.
        if (base == 0.0 || base == Double.NEGATIVE_INFINITY) {
            includeEndpoints(-base, exponentMin, exponentMax);
        } else {
            // Infinite exponents follow the magnitude even for negative bases.
            if (Double.isInfinite(exponentMin)) include(Math.pow(base, exponentMin));
            if (Double.isInfinite(exponentMax)) include(Math.pow(base, exponentMax));
        }

        // Within each parity the result is monotone in the exponent. For a
        // finite negative base, nonintegral finite exponents only produce NaN.
        final double largest = precision == Float.PRECISION ? Float.MAX_VALUE : Double.MAX_VALUE;
        final double first = Math.ceil(Math.max(exponentMin, -largest));
        final double last = Math.floor(Math.min(exponentMax, largest));
        if (first > last) return;

        final double evenMin = first % 2.0 == 0.0 ? first : first + 1.0;
        final double evenMax = last % 2.0 == 0.0 ? last : last - 1.0;
        if (evenMin <= evenMax) includeEndpoints(base, evenMin, evenMax);

        // Beyond 2^precision every representable integer is even.
        final double largestOdd = (1L << precision) - 1L;
        double oddMin = Math.max(first, -largestOdd);
        double oddMax = Math.min(last, largestOdd);
        if (oddMin % 2.0 == 0.0) oddMin++;
        if (oddMax % 2.0 == 0.0) oddMax--;
        if (oddMin <= oddMax) includeEndpoints(base, oddMin, oddMax);
    }

    private void includeEndpoints(double base, double first, double last) {
        include(Math.pow(base, first));
        if (first != last) include(Math.pow(base, last));
    }

    private void include(double value) {
        if (Double.isNaN(value)) return;
        min = Math.min(min, value);
        max = Math.max(max, value);
    }
}
