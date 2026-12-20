package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/// Read-only HIR type specialization. Each binding keeps its own types and
/// call summaries, leaving the shared descriptor's generic type intact.
public final class InterproceduralTypeAnalysis
        extends InterproceduralAnalysis<KernelTypeContext, InterproceduralTypeAnalysis.Result>
        implements Analysis<InterproceduralTypeAnalysis> {

    private InterproceduralTypeAnalysis(Snapshot<KernelTypeContext, Result> snapshot) {
        super(snapshot);
    }

    public static InterproceduralTypeAnalysis build(GraphContext context) {
        return build(context, null);
    }

    /// Supply an explicit binding to solve one launch independently of the manager.
    public static InterproceduralTypeAnalysis build(GraphContext context, @Nullable KernelTypeContext entry) {
        final var driver = new InterproceduralDriver<KernelTypeContext, IrType, KernelTypes>(
                context.getIrGraph(), context.analyses().kernelDependencies(),
                (kernel, key) -> new TypeAnalysis.KernelSolver(context, kernel, key));
        return new InterproceduralTypeAnalysis(driver.solve(entry, kernel ->
                new KernelTypeContext(kernel.descriptor(), kernel.declaration().parameterTypes()), Result::new));
    }

    @Override
    public InterproceduralTypeAnalysis remap(NodeIdMapping mapping) {
        return new InterproceduralTypeAnalysis(remapContexts(mapping));
    }

    public static final class Result extends InterproceduralAnalysis.Result<KernelTypeContext, Result> implements TypeProvider {
        private final KernelTypes types;
        private final IrType returnType;

        private Result(Kernel kernel, KernelTypeContext key, KernelTypes types, IrType returnType, Map<CallSite, KernelTypeContext> callees) {
            super(kernel, key, callees);
            this.types = types;
            this.returnType = returnType;
        }

        public IrType returnType() {
            return returnType;
        }

        @Override
        public IrType getType(int id) {
            return types.getType(id);
        }

        @Override
        public IrType callResult(IrGraph graph, int invocation, int slot) {
            return types.callResult(graph, invocation, slot);
        }

        @Override
        public IntegerType volumeComponent(int component) {
            return types.volumeComponent(component);
        }

        @Override
        Result remap(NodeIdMapping mapping, Kernel kernel, KernelTypeContext key, Map<CallSite, KernelTypeContext> callees) {
            return new Result(kernel, key, types.remap(kernel), returnType, callees);
        }
    }
}
