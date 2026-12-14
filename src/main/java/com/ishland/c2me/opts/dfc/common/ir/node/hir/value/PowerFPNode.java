package com.ishland.c2me.opts.dfc.common.ir.node.hir.value;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.HIRNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.DoubleConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.DivFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.FPBinaryOp;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.MulFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.SqrtFPNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;
import com.ishland.flowsched.util.Assertions;

/// General power operation corresponding to PowerDensityFunction.
/// Value operands are [base, exponent] in the variant's precision. The f32 result
/// is (float) Math.pow(base, exponent), matching vanilla's general sampler;
/// the f64 result is Math.pow(base, exponent). AstToIR handles Vanilla's
/// literal-exponent specializations that differ from the general sampler.
public enum PowerFPNode implements HIRNode, FPBinaryOp {

    POWER_F, POWER_D;

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {
        // TODO: lower to a power call, preserving the f32 result conversion where needed.
    }

    @Override
    public IrType initialType() {
        return this == POWER_F ? FloatType.TOP : DoubleType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        Assertions.assertTrue(operands.size() == 2, "PowerFPNode must have exactly two value operands");
        final IrType base = TypeUtil.getValueType(graph, operands.getInt(0));
        final IrType exponent = TypeUtil.getValueType(graph, operands.getInt(1));
        if (!base.isDetermined() || !exponent.isDetermined()) return initialType();
        if (this == POWER_F && base instanceof FloatType b && exponent instanceof FloatType e) {
            return computeRange(b.min(), b.max(), b.isConstant(), e.min(), e.max(), e.isConstant());
        }
        if (this == POWER_D && base instanceof DoubleType b && exponent instanceof DoubleType e) {
            return computeRange(b.min(), b.max(), b.isConstant(), e.min(), e.max(), e.isConstant());
        }
        throw new IllegalStateException(this + " operands must both be " + (this == POWER_F ? "f32" : "f64")
                + ", got " + base + ", " + exponent);
    }

    private IrType computeRange(double baseMin, double baseMax, boolean constantBase,
                                 double exponentMin, double exponentMax, boolean constantExponent) {
        final boolean isFloat = this == POWER_F;
        final IrType all = isFloat ? FloatType.ALL : DoubleType.ALL;
        if (!canBound(baseMin, baseMax, constantBase, exponentMin, exponentMax, constantExponent)) return all;

        final double p1 = evaluate(baseMin, exponentMin, isFloat);
        final double p2 = evaluate(baseMin, exponentMax, isFloat);
        final double p3 = evaluate(baseMax, exponentMin, isFloat);
        final double p4 = evaluate(baseMax, exponentMax, isFloat);
        double min = Math.min(Math.min(p1, p2), Math.min(p3, p4));
        final double max = Math.max(Math.max(p1, p2), Math.max(p3, p4));
        if (Double.isNaN(min) || Double.isNaN(max)) return all;

        // An even positive integer power has an interior minimum at zero.
        if (constantExponent && exponentMin > 0.0 && exponentMin % 2.0 == 0.0
                && baseMin <= 0.0 && baseMax >= 0.0) {
            min = 0.0;
        }
        return isFloat ? FloatType.range((float) min, (float) max) : DoubleType.range(min, max);
    }

    private static boolean canBound(double baseMin, double baseMax, boolean constantBase,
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

    private double evaluate(double base, double exponent, boolean isFloat) {
        return isFloat ? evaluate32((float) base, (float) exponent) : evaluate64(base, exponent);
    }

    @Override
    public float evaluate32(float base, float exponent) {
        return (float) Math.pow(base, exponent);
    }

    @Override
    public double evaluate64(double base, double exponent) {
        return Math.pow(base, exponent);
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        final int base = IrNode.data(graph, id, 0);
        final int exponentId = IrNode.data(graph, id, 1);
        final IrType baseType = TypeUtil.getValueType(graph, base);
        final IrType exponentType = TypeUtil.getValueType(graph, exponentId);
        if (!baseType.isDetermined() || !exponentType.isDetermined()) return false;

        final IrNode exponentNode = graph.getNode(exponentId);
        final boolean isFloat = this == POWER_F;
        final double exponent;
        final double baseMin;
        if (isFloat && baseType instanceof FloatType type && exponentType instanceof FloatType
                && exponentNode instanceof FloatConstantNode(float value)) {
            exponent = value;
            baseMin = type.min();
        } else if (!isFloat && baseType instanceof DoubleType type && exponentType instanceof DoubleType
                && exponentNode instanceof DoubleConstantNode(double value)) {
            exponent = value;
            baseMin = type.min();
        } else {
            return false;
        }

        final int replacement;
        if (exponent == 0.0) {
            replacement = graph.addNode(isFloat ? new FloatConstantNode(1.0F) : new DoubleConstantNode(1.0));
        } else if (exponent == 1.0) {
            replacement = base;
        } else if (exponent == 2.0) {
            replacement = addOperation(graph, isFloat ? MulFPNode.MUL_F : MulFPNode.MUL_D, base, base);
        } else if (exponent == 0.5 && baseMin > 0.0) {
            // Math.pow normalizes -0 to +0 here, while square root preserves -0.
            replacement = addOperation(graph, isFloat ? SqrtFPNode.SQRT_F : SqrtFPNode.SQRT_D, base);
        } else if (exponent == -1.0 && isFloat) {
            // For finite nonzero f32 bases, a binary64 ulp of reciprocal error
            // cannot cross a binary32 rounding midpoint.
            final int one = graph.addNode(new FloatConstantNode(1.0F));
            replacement = addOperation(graph, DivFPNode.DIV_F, one, base);
        } else {
            return false;
        }

        IrNode.transferDownstream(graph.getValue(), id, replacement, canonicalizer);
        return true;
    }

    private static int addOperation(IrGraph graph, IrNode operation, int... operands) {
        final int node = graph.addNode(operation);
        for (int operand : operands) {
            graph.getValue().appendEdge(operand, node);
        }
        return node;
    }

    @Override
    public boolean isEqual(IrNode that) {
        return that == this;
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    @Override
    public int getCost() {
        return 16;
    }
}
