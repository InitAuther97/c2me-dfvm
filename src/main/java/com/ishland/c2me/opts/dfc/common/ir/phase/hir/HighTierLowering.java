package com.ishland.c2me.opts.dfc.common.ir.phase.hir;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.GraphVerifier;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.HIRNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.HighTierPhase;
import com.ishland.c2me.opts.dfc.common.ir.phase.PhaseStage;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.RunCanonicalizerPhase;

/// The HIR-to-MIR boundary. Planned fills supply the buffers for invocation
/// and interpolation loads once execution planning is implemented.
/// A successful run leaves only a valid MIR graph.
public class HighTierLowering extends RunCanonicalizerPhase implements HighTierPhase {
    private final GraphContext ctx;

    public HighTierLowering(GraphContext ctx) {
        super(ctx);
        this.ctx = ctx;
    }

    @Override
    public void run() {
        final var graph = ctx.getIrGraph();
        final int size = graph.nodes().size();
        for (int id = 0; id < size; id++) {
            if (graph.getNode(id) instanceof HIRNode node) {
                node.lowerToMid(graph, id, canonicalizer);
            }
        }
        canonicalize();
        GraphVerifier.verify(ctx, PhaseStage.MIR);
    }
}
