package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import org.jetbrains.annotations.Nullable;

/// HIR types for the requested launches and all their bound callees.
public final class InterproceduralTypeAnalysis extends InterproceduralAnalysis<KernelTypeContext, IrType, KernelTypes> {
    private final GraphContext context;

    InterproceduralTypeAnalysis(GraphContext context, KernelDependencyAnalysis callGraph) {
        super(callGraph);
        this.context = context;
    }

    @Override
    KernelTypeContext initial(Kernel kernel) {
        return new KernelTypeContext(kernel.descriptor(), kernel.declaration().parameterTypes());
    }

    @Override
    TypeAnalysis.KernelSolver createSolver(Kernel kernel, KernelTypeContext binding) {
        return new TypeAnalysis.KernelSolver(context, kernel, binding);
    }

    public static InterproceduralTypeAnalysis build(GraphContext context) {
        return build(context, null);
    }

    /// An isolated cache and call graph. Any graph mutation, including
    /// compression, expires both. Use IPOManager.types() for shared requests.
    public static InterproceduralTypeAnalysis build(GraphContext context, @Nullable KernelTypeContext entry) {
        final var types = new InterproceduralTypeAnalysis(context, KernelDependencyAnalysis.build(context));
        if (entry == null) types.analyzeEntries();
        else types.analyze(entry);
        return types;
    }
}
