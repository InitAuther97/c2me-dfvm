package com.ishland.c2me.opts.dfc.common.ir.phase.hir;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.spline.SplineNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.HighTierPhase;

/// Classify knot values, locations and derivatives independently before extension.
public class SplineSpecializePhase implements HighTierPhase {

    private final GraphContext ctx;

    public SplineSpecializePhase(GraphContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public void run() {
        ctx.analyses().update(this::specialize);
    }

    private void specialize() {
        final IrGraph graph = ctx.getIrGraph();
        for (int id = 0; id < graph.nodes().size(); id++) {
            if (!(graph.getNode(id) instanceof SplineNode spline)) continue;

            int features = 0;
            // An inline table has only its coordinate operand.
            if (graph.getValue().getOperands(id).size() == 1) features |= SplineNode.CONSTANT_TABLE;
            if (spline.hasUniformLocations()) features |= SplineNode.UNIFORM_TABLE;
            if (hasZeroDerivatives(spline)) features |= SplineNode.ZERO_DERIVATIVES;

            final SplineNode specialized = spline.withFeatures(features);
            if (specialized != spline) {
                graph.replaceNode(id, specialized);
            }
        }
    }

    private static boolean hasZeroDerivatives(SplineNode spline) {
        for (float derivative : spline.derivatives()) {
            if (derivative != 0.0f) return false;
        }
        return true;
    }
}
