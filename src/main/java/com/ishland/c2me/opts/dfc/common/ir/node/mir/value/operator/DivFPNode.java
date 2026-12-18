package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.ValueOpNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.DoubleConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.DoubleUtil;
import com.ishland.c2me.opts.dfc.common.ir.type.util.FloatUtil;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;
import com.ishland.c2me.opts.dfc.common.util.Logging;

public enum DivFPNode implements ValueOpNode, FPBinaryOp {
    DIV_F, DIV_D;

    @Override
    public IrType initialType() {
        return this == DIV_D ? DoubleType.TOP : FloatType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        final var first = TypeUtil.getValueType(types, operands.getInt(0));
        final var second = TypeUtil.getValueType(types, operands.getInt(1));
        if (this == DIV_D) {
            return DoubleUtil.div((DoubleType) first, (DoubleType) second);
        } else {
            return FloatUtil.div((FloatType) first, (FloatType) second);
        }
    }

    @Override
    public int simplify(IrGraph graph, int id, int lhs, int rhs, IrType left, IrType right) {
        // A proven zero divisor also determines the fallback for a variable dividend.
        final boolean zero = switch (right) {
            case FloatType type -> type.isConstant() && type.min() == 0.0F;
            case DoubleType type -> type.isConstant() && type.min() == 0.0;
            default -> false;
        };
        if (!zero) return -1;
        Logging.logger().error("Undefined behavior: division by zero in {} node {} (divisor node {} is always zero). Folding result to zero.", this, id, rhs);
        return graph.addNode(this == DIV_F ? new FloatConstantNode(0.0F) : new DoubleConstantNode(0.0));
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {

    }

    @Override
    public int getCost() {
        return 0;
    }

    @Override
    public float fold32(float left, float right) {
        if (right == 0.0F) {
            Logging.logger().error("Undefined behavior: division by zero in {} ({} / 0). Folding result to zero.", this, left);
            return 0.0F;
        }
        return left / right;
    }

    @Override
    public double fold64(double left, double right) {
        if (right == 0.0) {
            Logging.logger().error("Undefined behavior: division by zero in {} ({} / 0). Folding result to zero.", this, left);
            return 0.0;
        }
        return left / right;
    }
}
