package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.analysis.UniformityAnalysis.Axes;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/// HIR coordinate dependencies in the axes of the entry launch. Calls with
/// equivalent bindings reuse a result, including its local node bitsets.
public final class InterproceduralUniformityAnalysis
        extends InterproceduralAnalysis<KernelUniformityContext, InterproceduralUniformityAnalysis.Result>
        implements Analysis<InterproceduralUniformityAnalysis> {

    private InterproceduralUniformityAnalysis(Snapshot<KernelUniformityContext, Result> snapshot) {
        super(snapshot);
    }

    private static InterproceduralDriver<KernelUniformityContext, Integer, Result> driver(
            IrGraph graph, KernelDependencyAnalysis dependencies) {
        return new InterproceduralDriver<>(graph, dependencies, (kernel, key) -> new Local(graph, kernel, key));
    }

    /// Solve all entry kernels with the standard offset and capture masks.
    public static InterproceduralUniformityAnalysis build(GraphContext context) {
        final var driver = driver(context.getIrGraph(), context.analyses().kernelDependencies());
        return new InterproceduralUniformityAnalysis(driver.solve(kernel ->
                KernelUniformityContext.of(kernel, UniformityAnalysis::defaultAxes)));
    }

    /// Solve one explicit binding independently of the manager's cached entries.
    public static InterproceduralUniformityAnalysis build(GraphContext context, KernelUniformityContext entry) {
        final var driver = driver(context.getIrGraph(), context.analyses().kernelDependencies());
        return new InterproceduralUniformityAnalysis(driver.solve(entry));
    }

    static Axes generic(IrGraph graph, KernelDependencyAnalysis dependencies, IntUnaryOperator binding, int root) {
        final var query = new Local(graph, binding);
        driver(graph, dependencies).solveGraph(query, root);
        return query.axes;
    }

    @Override
    public InterproceduralUniformityAnalysis remap(NodeIdMapping mapping) {
        return new InterproceduralUniformityAnalysis(remapContexts(mapping));
    }

    public static final class Result extends InterproceduralAnalysis.Result<KernelUniformityContext, Result> {
        private final Axes axes;
        private final int returnAxes;

        private Result(Kernel kernel, KernelUniformityContext key, Map<CallSite, KernelUniformityContext> callees,
                       Axes axes, int returnAxes) {
            super(kernel, key, callees);
            this.axes = axes;
            this.returnAxes = returnAxes;
        }

        public int returnAxes() {
            return returnAxes;
        }

        public int varyingAxes(int id) {
            return axes.get(index(id));
        }

        /// Invariant across entry coordinates. A search probe can still
        /// change between iterations on the same line.
        public boolean isUniform(int id) {
            return varyingAxes(id) == 0;
        }

        /// Return graph IDs, translating from dense body indices.
        public BitSet varyingNodes(int axis) {
            final BitSet local = axes.nodes(axis);
            final BitSet result = new BitSet();
            for (int i = local.nextSetBit(0); i >= 0; i = local.nextSetBit(i + 1)) result.set(kernel.nodes().getInt(i));
            return result;
        }

        @Override
        Result remap(NodeIdMapping mapping, Kernel kernel, KernelUniformityContext key,
                     Map<CallSite, KernelUniformityContext> callees) {
            return new Result(kernel, key, callees, axes, returnAxes);
        }
    }

    private static final class Local implements InterproceduralDriver.Local<KernelUniformityContext, Integer, Result> {
        private final IrGraph graph;
        private final @Nullable Kernel kernel;
        private final @Nullable KernelUniformityContext key;
        private final IntUnaryOperator argumentAxes;
        private final Axes axes = new Axes();

        private Local(IrGraph graph, IntUnaryOperator binding) {
            this.graph = graph;
            kernel = null;
            key = null;
            argumentAxes = binding;
        }

        private Local(IrGraph graph, Kernel kernel, KernelUniformityContext key) {
            this.graph = graph;
            this.kernel = kernel;
            this.key = key;
            argumentAxes = key.arguments()::getInt;
            final var declaration = kernel.declaration();
            if (key.arguments().size() != declaration.parameterTypes().size()) {
                throw new IllegalArgumentException("Wrong uniformity binding arity");
            }
            for (int slot = 0; slot < declaration.uniformArgumentCount(); slot++) {
                if (key.arguments().getInt(slot) != 0) throw new IllegalArgumentException("Varying uniform argument " + slot);
            }
        }

        private int index(int id) {
            return kernel == null ? id : kernel.index(id);
        }

        private int mask(int id) {
            return axes.get(index(id));
        }

        @Override
        public void evaluate(int id) {
            final IrNode node = graph.getNode(id);
            if (node instanceof KernelArgumentNode argument) {
                final int slot = argument.slot();
                final var owner = kernel != null ? kernel.declaration() : (KernelNode) graph.getNode(IrNode.association(graph, id, 0));
                if (slot >= owner.uniformArgumentCount()) axes.set(index(id), argumentAxes.applyAsInt(slot));
            } else if (!CallSite.isCall(node)) {
                int result = 0;
                for (int operand : graph.getValue().getOperands(id)) result |= mask(operand);
                axes.set(index(id), result);
            }
        }

        @Override
        public boolean prepareCall(int id, int slots) {
            final var node = graph.getNode(id);
            final var operands = graph.getValue().getOperands(id);
            int local = 0;
            for (int i = 0; i < operands.size(); i++) {
                if (CallSite.parameterSlot(node, i) < 0) local |= mask(operands.getInt(i));
            }
            axes.set(index(id), local);
            return true;
        }

        @Override
        public KernelUniformityContext bind(CallSite site, Kernel target) {
            final int id = site.invocation();
            return KernelUniformityContext.bind(target, graph.getNode(id), graph.getValue().getOperands(id), this::mask, mask(id));
        }

        @Override
        public void receive(CallSite site, Integer summary) {
            final int index = index(site.invocation());
            axes.set(index, axes.get(index) | summary);
        }

        @Override
        public Integer summary() {
            if (kernel == null || key == null) throw new IllegalStateException("Expected a kernel binding");
            if (!kernel.declaration().isForeign()) return mask(kernel.root());
            int result = 0;
            for (int mask : key.arguments()) result |= mask;
            return result;
        }

        @Override
        public Result snapshot(Integer summary, Map<CallSite, KernelUniformityContext> callees) {
            if (kernel == null || key == null) throw new IllegalStateException("Expected a kernel binding");
            return new Result(kernel, key, callees, axes, summary);
        }
    }
}
