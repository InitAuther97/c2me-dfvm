package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.analysis.UniformityAnalysis.Axes;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.Map;

/// HIR coordinate dependencies in the axes of the entry launch. Calls with
/// equivalent bindings reuse a result, including its local node bitsets.
public final class InterproceduralUniformityAnalysis
        extends InterproceduralAnalysis<KernelUniformityContext, InterproceduralUniformityAnalysis.Result>
        implements Analysis<InterproceduralUniformityAnalysis> {

    private InterproceduralUniformityAnalysis(Snapshot<KernelUniformityContext, Result> snapshot) {
        super(snapshot);
    }

    public static InterproceduralUniformityAnalysis build(GraphContext context) {
        return build(context, null);
    }

    /// Supply an explicit binding to solve one launch independently of the manager.
    public static InterproceduralUniformityAnalysis build(GraphContext context, @Nullable KernelUniformityContext entry) {
        final var driver = UniformityAnalysis.driver(context.getIrGraph(), context.analyses().kernelDependencies());
        return new InterproceduralUniformityAnalysis(driver.solve(entry, kernel ->
                KernelUniformityContext.of(kernel, UniformityAnalysis::defaultAxes), Result::new));
    }

    @Override
    public InterproceduralUniformityAnalysis remap(NodeIdMapping mapping) {
        return new InterproceduralUniformityAnalysis(remapContexts(mapping));
    }

    public static final class Result extends InterproceduralAnalysis.Result<KernelUniformityContext, Result> {
        private final Axes axes;
        private final int returnAxes;

        private Result(Kernel kernel, KernelUniformityContext key, Axes axes, int returnAxes,
                       Map<CallSite, KernelUniformityContext> callees) {
            super(kernel, key, callees);
            this.axes = axes;
            this.returnAxes = returnAxes;
        }

        public int returnAxes() {
            return returnAxes;
        }

        public int varyingAxes(int id) {
            return axes.get(id);
        }

        /// Invariant across entry coordinates. A search probe can still
        /// change between iterations on the same line.
        public boolean isUniform(int id) {
            return varyingAxes(id) == 0;
        }

        public BitSet varyingNodes(int axis) {
            return axes.nodes(axis);
        }

        @Override
        Result remap(NodeIdMapping mapping, Kernel kernel, KernelUniformityContext key,
                     Map<CallSite, KernelUniformityContext> callees) {
            return new Result(kernel, key, axes.remap(kernel), returnAxes, callees);
        }
    }
}
