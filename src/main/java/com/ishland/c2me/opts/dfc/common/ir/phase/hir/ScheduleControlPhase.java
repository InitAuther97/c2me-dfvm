package com.ishland.c2me.opts.dfc.common.ir.phase.hir;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.phase.HighTierPhase;

/// Plan one producer fill per compatible launch and bind each consumer to
/// its result buffer. Keep interpolation compact until MIR construction.
public class ScheduleControlPhase implements HighTierPhase {

    public ScheduleControlPhase(GraphContext ignored) {
    }

    @Override
    public void run() {
        // TODO: group compatible requests, order fills and assign buffer views.
        // An interpolation needs one producer and eight reads per output point.
    }
}
