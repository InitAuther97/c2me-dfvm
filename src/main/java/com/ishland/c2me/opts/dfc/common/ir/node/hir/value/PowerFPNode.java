package com.ishland.c2me.opts.dfc.common.ir.node.hir.value;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.HIRNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.DoubleConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.DivFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.FPBinaryOp;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.SqrtFPNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.DoubleUtil;
import com.ishland.c2me.opts.dfc.common.ir.type.util.FloatUtil;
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
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        Assertions.assertTrue(operands.size() == 2, "PowerFPNode must have exactly two value operands");
        final IrType base = TypeUtil.getValueType(types, operands.getInt(0));
        final IrType exponent = TypeUtil.getValueType(types, operands.getInt(1));
        if (this == POWER_F && base instanceof FloatType b && exponent instanceof FloatType e) {
            return FloatUtil.pow(b, e);
        }
        if (this == POWER_D && base instanceof DoubleType b && exponent instanceof DoubleType e) {
            return DoubleUtil.pow(b, e);
        }
        if (!base.isDetermined() || !exponent.isDetermined()) return initialType();
        throw new IllegalStateException(this + " operands must both be " + (this == POWER_F ? "f32" : "f64")
                + ", got " + base + ", " + exponent);
    }

    @Override
    public float fold32(float base, float exponent) {
        return (float) Math.pow(base, exponent);
    }

    @Override
    public double fold64(double base, double exponent) {
        return Math.pow(base, exponent);
    }

    @Override
    public int simplify(IrGraph graph, int id, int base, int exponentId, IrType baseType, IrType exponentType) {
        if (!baseType.isDetermined() || !exponentType.isDetermined()) return -1;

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
            return -1;
        }

        if (exponent == 0.0) {
            return graph.addNode(isFloat ? new FloatConstantNode(1.0F) : new DoubleConstantNode(1.0));
        } else if (exponent == 1.0) {
            return base;
        } else if (exponent == 2.0) {
            return addOperation(graph, PowNFPNode.SQUARE, base);
        } else if (exponent == 0.5 && baseMin > 0.0) {
            // Math.pow normalizes -0 to +0 here, while square root preserves -0.
            return addOperation(graph, isFloat ? SqrtFPNode.SQRT_F : SqrtFPNode.SQRT_D, base);
        } else if (exponent == -1.0 && isFloat) {
            // For finite nonzero f32 bases, a binary64 ulp of reciprocal error
            // cannot cross a binary32 rounding midpoint.
            final int one = graph.addNode(new FloatConstantNode(1.0F));
            return addOperation(graph, DivFPNode.DIV_F, one, base);
        } else {
            return -1;
        }
    }

    private int addOperation(IrGraph graph, IrNode operation, int... operands) {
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
