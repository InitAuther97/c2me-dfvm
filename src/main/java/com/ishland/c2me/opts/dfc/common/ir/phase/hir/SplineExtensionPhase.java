package com.ishland.c2me.opts.dfc.common.ir.phase.hir;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.spline.SplineNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.HighTierPhase;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Extend each zero-derivative endpoint to cover the coordinate range.
/// A duplicated child knot gets a second operand pointing to the same result.
public class SplineExtensionPhase implements HighTierPhase {

    private final GraphContext ctx;

    public SplineExtensionPhase(GraphContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public void run() {
        final var types = ctx.analyses().types();
        ctx.analyses().update(() -> extend(types));
    }

    private void extend(TypeProvider types) {
        final IrGraph graph = ctx.getIrGraph();
        final int size = graph.nodes().size();
        for (int id = 0; id < size; id++) {
            if (!(graph.getNode(id) instanceof SplineNode spline)
                    || spline.hasFeatures(SplineNode.UNIFORM_TABLE) || spline.size() < 2) {
                continue;
            }
            final IrType coordinateType = TypeUtil.getValueType(types, IrNode.data(graph, id, 0));
            if (!(coordinateType instanceof FloatType range) || !range.isDetermined()) {
                continue; // input range unknown, cannot extend
            }
            final float min = range.min(), max = range.max();
            if (!Float.isFinite(min) || !Float.isFinite(max)) {
                continue;
            }

            final int last = spline.size() - 1;
            final boolean left = spline.derivative(0) == 0.0f && min < spline.location(0);
            final boolean right = spline.derivative(last) == 0.0f && max > spline.location(last);
            if (!left && !right) continue;

            final var value = graph.getValue();
            final var operands = value.getOperands(id);
            if (left && spline.hasChild(0)) {
                value.insertEdge(id, 1, operands.getInt(1));
            }
            if (right && spline.hasChild(last)) {
                value.appendEdge(operands.getInt(operands.size() - 1), id);
            }
            graph.replaceNode(id, spline.extend(left, min, right, max));
        }
    }
}
