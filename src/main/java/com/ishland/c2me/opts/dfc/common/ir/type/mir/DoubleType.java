package com.ishland.c2me.opts.dfc.common.ir.type.mir;

import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.TypeRegistry;
import com.ishland.flowsched.util.Assertions;

public class DoubleType extends NumericType {
    private static final byte TYPE_DOUBLE = TypeRegistry.register(DoubleType.class);

    public static final DoubleType TOP = new DoubleType(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY);
    public static final DoubleType ALL = new DoubleType(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);

    private final double min, max;

    private DoubleType(double min, double max) {
        super(TYPE_DOUBLE);
        this.min = min;
        this.max = max;
    }

    public double min() {
        return min;
    }

    public double max() {
        return max;
    }

    public static DoubleType constant(double value) {
        Assertions.assertTrue(!Double.isNaN(value));
        return new DoubleType(value, value);
    }

    /// Bounds may be infinite or reversed for lattice duals; NaN is invalid.
    public static DoubleType range(double min, double max) {
        Assertions.assertTrue(!Double.isNaN(min) && !Double.isNaN(max));
        return new DoubleType(min, max);
    }

    @Override
    protected IrType xmeet(IrType another) {
        double thatMin = ((DoubleType) another).min, thatMax = ((DoubleType) another).max;
        return range(Math.min(this.min, thatMin), Math.max(this.max, thatMax));
    }

    /// This implementation meets that join(this, another) = dual(meet(dual(this), dual(another)))
    @Override
    protected IrType dual() {
        return range(max, min);
    }

    @Override
    public boolean isDetermined() {
        return min <= max;
    }

    @Override
    protected boolean isSubType(IrType another) {
        final var that = (DoubleType) another;
        return this.min <= that.min && that.max <= this.max;
    }

    @Override
    protected int hash() {
        // Range equality treats the two signs of zero as equal.
        return Double.hashCode(min == 0.0 ? 0.0 : min) * 31 + Double.hashCode(max == 0.0 ? 0.0 : max);
    }

    @Override
    public IrType top() {
        return TOP;
    }

    @Override
    public boolean isConstant() {
        return min == max;
    }
}
