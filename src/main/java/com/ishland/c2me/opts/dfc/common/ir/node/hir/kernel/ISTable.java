package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.MarkerHIRNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;
import it.unimi.dsi.fastutil.floats.FloatImmutableList;
import it.unimi.dsi.fastutil.floats.FloatList;

/// Dispatch metadata for an {@link IntervalSelectNode}. For n thresholds,
/// memory operands 0 through n are branch kernel descriptors in selection
/// order. Operand n is the fallback. The selector supplies the branch arguments.
public record ISTable(FloatList thresholds) implements MarkerHIRNode {

    public ISTable {
        thresholds = new FloatImmutableList(thresholds);
        float previous = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < thresholds.size(); i++) {
            final float threshold = thresholds.getFloat(i);
            if (Float.isNaN(threshold) || Float.compare(previous, threshold) > 0) {
                throw new IllegalArgumentException("Interval select thresholds must be ordered and non-NaN");
            }
            previous = threshold;
        }
    }

    @Override
    public IrType initialType() {
        return FloatType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        IrType result = FloatType.TOP;
        for (int branch : graph.getMemory().getOperands(id)) {
            final IrType branchType = TypeUtil.getValueType(types, branch);
            if (!branchType.isDetermined()) return FloatType.TOP;
            result = result.meet(branchType);
        }
        return result;
    }
}
