package com.ishland.c2me.opts.dfc.common.ir.phase.hir;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.phase.HighTierPhase;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.RunCanonicalizerPhase;

/// Canonicalize the whole HIR graph. Derived phases may instead queue a
/// subset of rewrites. TypeAnalysis independently propagates return types.
public class HIRCanonicalizationPhase extends RunCanonicalizerPhase implements HighTierPhase {

    public HIRCanonicalizationPhase(GraphContext ctx) {
        super(ctx);
    }

    @Override
    public void run() {
        canonicalizer.enqueueAll();
        canonicalize();
    }
}
