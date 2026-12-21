package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;

/// HIR types for the requested launches and all their bound callees.
public final class InterproceduralTypeAnalysis extends InterproceduralAnalysis<KernelTypeContext, IrType, KernelTypes>
        implements Analysis<InterproceduralTypeAnalysis> {

    private InterproceduralTypeAnalysis(KernelDependencyAnalysis callGraph, Set<KernelTypeContext> entries,
                                       Map<KernelTypeContext, Result<KernelTypeContext, IrType, KernelTypes>> completed) {
        super(callGraph, entries, completed);
    }

    /// Reuse this session for multiple requests on the same graph revision.
    public static InterproceduralDriver<KernelTypeContext, IrType, KernelTypes, InterproceduralTypeAnalysis> driver(GraphContext context) {
        return new InterproceduralDriver<>(context,
                kernel -> new KernelTypeContext(kernel.descriptor(), kernel.declaration().parameterTypes()),
                (kernel, key) -> new TypeAnalysis.KernelSolver(context, kernel, key),
                InterproceduralTypeAnalysis::new);
    }

    public static InterproceduralTypeAnalysis build(GraphContext context) {
        return build(context, null);
    }

    public static InterproceduralTypeAnalysis build(GraphContext context, @Nullable KernelTypeContext entry) {
        final var driver = driver(context);
        if (entry == null) driver.analyzeEntries();
        else driver.analyze(entry);
        return driver.finish();
    }
}
