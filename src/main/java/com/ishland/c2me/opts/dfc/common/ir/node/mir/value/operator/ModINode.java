package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.IntUtil;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;
import com.ishland.c2me.opts.dfc.common.util.Logging;

/// Integer remainder with the rounding mode chosen per node instance,
/// mirroring {@link DivINode}: truncating remainder follows the dividend's
/// sign, flooring remainder follows the divisor's, and ceiling remainder is
/// opposite to the divisor's. A divisor that may be zero degrades to
/// {@link IntegerType#BOT}.
public enum ModINode implements IntBinaryOp {
    MOD_TRUNC(IntUtil.Rounding.TRUNC),
    MOD_FLOOR(IntUtil.Rounding.FLOOR),
    MOD_CEIL(IntUtil.Rounding.CEIL);

    private final IntUtil.Rounding rounding;

    ModINode(IntUtil.Rounding rounding) {
        this.rounding = rounding;
    }

    @Override
    public IrType initialType() {
        return IntegerType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        final var left = (IntegerType) TypeUtil.getValueType(types, operands.getInt(0));
        final var right = (IntegerType) TypeUtil.getValueType(types, operands.getInt(1));
        return IntUtil.mod(left, right, rounding);
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {

    }

    @Override
    public int fold(int left, int right) {
        if (right == 0) {
            Logging.logger().error("Integer remainder by zero in {} ({} % 0). Folding result to zero.", this, left);
            return 0;
        }
        return (int) rounding.remainder(left, right);
    }

    @Override
    public int getCost() {
        return 16;
    }
}
