package com.ishland.c2me.opts.dfc.common.ir.phase.cfg;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.phase.MidTierPhase;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.RunCanonicalizerPhase;

/// Canonicalize the whole MIR graph. Derived phases may instead queue a
/// subset of rewrites. TypeAnalysis independently propagates return types.
public class MIRCanonicalizationPhase extends RunCanonicalizerPhase implements MidTierPhase {

    public MIRCanonicalizationPhase(GraphContext ctx) {
        super(ctx);
    }

    @Override
    public void run() {
        canonicalizer.enqueueAll();
        canonicalize();
    }
}
