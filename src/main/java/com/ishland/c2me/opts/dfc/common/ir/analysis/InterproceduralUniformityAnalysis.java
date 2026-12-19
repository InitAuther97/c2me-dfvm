package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.analysis.UniformityAnalysis.Axes;
import com.ishland.c2me.opts.dfc.common.ir.graph.EdgeAccessor;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.graph.PostOrderCollector;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/// HIR coordinate dependencies in the axes of the entry launch. Calls with
/// equivalent bindings reuse a result, including its local node bitsets.
public final class InterproceduralUniformityAnalysis implements Analysis<InterproceduralUniformityAnalysis> {
    private final Int2ObjectMap<KernelUniformityContext> entries;
    private final Map<KernelUniformityContext, Result> contexts;

    private InterproceduralUniformityAnalysis(Int2ObjectMap<KernelUniformityContext> entries,
                                             Map<KernelUniformityContext, Result> contexts) {
        this.entries = entries;
        this.contexts = Map.copyOf(contexts);
    }

    /// Solve all entry kernels with the standard offset and capture masks.
    public static InterproceduralUniformityAnalysis build(GraphContext context) {
        final var dependencies = context.analyses().kernelDependencies();
        final var entries = new Int2ObjectOpenHashMap<KernelUniformityContext>(dependencies.entries().size());
        for (int id : dependencies.entries()) {
            entries.put(id, KernelUniformityContext.of(dependencies.kernel(id), UniformityAnalysis::defaultAxes));
        }
        return solve(context, entries);
    }

    /// Solve one explicit binding independently of the manager's cached entries.
    public static InterproceduralUniformityAnalysis build(GraphContext context, KernelUniformityContext entry) {
        return solve(context, Int2ObjectMaps.singleton(entry.descriptor(), entry));
    }

    private static InterproceduralUniformityAnalysis solve(GraphContext context, Int2ObjectMap<KernelUniformityContext> entries) {
        final var driver = new Driver(context.getIrGraph(), context.analyses().kernelDependencies(), null);
        driver.run(entries.values());
        return new InterproceduralUniformityAnalysis(entries, driver.results);
    }

    public Result entry(int descriptor) {
        final var key = entries.get(descriptor);
        if (key == null) throw new IllegalArgumentException("Not an entry kernel: " + descriptor);
        return contexts.get(key);
    }

    public Map<KernelUniformityContext, Result> contexts() {
        return contexts;
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.edited;
    }

    @Override
    public InterproceduralUniformityAnalysis remap(NodeIdMapping mapping) {
        final var roots = new Int2ObjectOpenHashMap<KernelUniformityContext>(entries.size());
        for (var entry : entries.values()) {
            final var key = entry.remap(mapping);
            roots.put(key.descriptor(), key);
        }
        final var kernels = new Int2ObjectOpenHashMap<Kernel>();
        final var compact = new HashMap<KernelUniformityContext, Result>();
        contexts.forEach((key, result) -> {
            final Kernel kernel = kernels.computeIfAbsent(key.descriptor(), _ -> result.kernel.remap(mapping));
            final var translated = key.remap(mapping);
            final var links = new HashMap<CallSite, KernelUniformityContext>();
            result.callees.forEach((site, child) -> links.put(site.remap(mapping), child.remap(mapping)));
            // The translated kernel preserves dense local bit positions.
            compact.put(translated, new Result(kernel, translated, result.axes, result.returnAxes, links));
        });
        return new InterproceduralUniformityAnalysis(roots, compact);
    }

    public static final class Result {
        private final Kernel kernel;
        private final KernelUniformityContext context;
        private final Axes axes;
        private final int returnAxes;
        private final Map<CallSite, KernelUniformityContext> callees;

        private Result(Kernel kernel, KernelUniformityContext context, Axes axes, int returnAxes,
                       Map<CallSite, KernelUniformityContext> callees) {
            this.kernel = kernel;
            this.context = context;
            this.axes = axes;
            this.returnAxes = returnAxes;
            this.callees = Map.copyOf(callees);
        }

        public KernelUniformityContext context() {
            return context;
        }

        public Map<CallSite, KernelUniformityContext> callees() {
            return callees;
        }

        public int returnAxes() {
            return returnAxes;
        }

        public int varyingAxes(int id) {
            final int index = kernel.index(id);
            if (index < 0) throw new IllegalArgumentException("Node " + id + " is outside kernel " + kernel.descriptor());
            return axes.get(index);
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
    }

    // A graph-wide solve seeds every formal independently, including in
    // unreachable expressions. Only real calls create specialized contexts.
    private static final KernelUniformityContext GRAPH = new KernelUniformityContext(-1, IntList.of());

    private record GraphQuery(IntUnaryOperator binding, int root, Axes axes) {
    }

    static Axes generic(IrGraph graph, KernelDependencyAnalysis dependencies, IntUnaryOperator binding, int root) {
        final var query = new GraphQuery(binding, root, new Axes());
        new Driver(graph, dependencies, query).run(List.of(GRAPH));
        return query.axes();
    }

    // Callers only need a three-bit return mask. During verification a completed
    // child's local bitsets can be released as soon as it publishes that mask.
    private static final class Driver extends ContextWorklist<KernelUniformityContext, Integer> {
        private final IrGraph graph;
        private final KernelDependencyAnalysis dependencies;
        private final @Nullable GraphQuery query;
        private final Map<KernelUniformityContext, Result> results = new HashMap<>();

        private Driver(IrGraph graph, KernelDependencyAnalysis dependencies, @Nullable GraphQuery query) {
            this.graph = graph;
            this.dependencies = dependencies;
            this.query = query;
        }

        @Override
        Task create(KernelUniformityContext key) {
            return new Solve(key);
        }

        private final class Solve extends Task {
            private final @Nullable Kernel kernel;
            private final Axes axes;
            private final IntUnaryOperator argumentAxes;
            private final Map<CallSite, KernelUniformityContext> callees;
            private final IntArrayList ready = new IntArrayList();
            // Count value inputs first, then pending callee summaries at a call.
            private final int[] remaining;
            private int outstanding;
            private boolean running;

            private Solve(KernelUniformityContext key) {
                super(key);
                if (key == GRAPH && query != null) {
                    kernel = null;
                    axes = query.axes();
                    argumentAxes = query.binding();
                    callees = Map.of();
                    remaining = new int[graph.nodes().size()];
                    if (query.root() < 0) {
                        for (int id = 0; id < remaining.length; id++) {
                            if (graph.getNode(id) != null) initialize(id);
                        }
                    } else {
                        // A one-off binding only applies to the queried expression.
                        final var inputs = new IntArrayList();
                        PostOrderCollector.populatePostOrder(EdgeAccessor.reversedImmutable(graph.getValue()), query.root(), -1, inputs);
                        for (int id : inputs) initialize(id);
                    }
                } else {
                    kernel = dependencies.kernel(key.descriptor());
                    axes = new Axes();
                    argumentAxes = key.arguments()::getInt;
                    callees = query == null && !kernel.calls().isEmpty() ? new HashMap<>() : Map.of();
                    final var declaration = kernel.declaration();
                    if (key.arguments().size() != declaration.parameterTypes().size()) {
                        throw new IllegalArgumentException("Wrong uniformity binding arity");
                    }
                    for (int slot = 0; slot < declaration.uniformArgumentCount(); slot++) {
                        if (key.arguments().getInt(slot) != 0) throw new IllegalArgumentException("Varying uniform argument " + slot);
                    }
                    remaining = new int[kernel.nodes().size()];
                    for (int id : kernel.nodes()) initialize(id);
                }
            }

            private int index(int id) {
                return kernel == null ? id : kernel.index(id);
            }

            private int mask(int id) {
                return axes.get(index(id));
            }

            private void initialize(int id) {
                final int count = graph.getValue().getOperands(id).size();
                remaining[index(id)] = count;
                if (count == 0) ready.add(id);
                outstanding++;
            }

            @Override
            @Nullable Integer advance() {
                int result = 0;
                if (kernel != null && kernel.declaration().isForeign()) {
                    for (int mask : key.arguments()) result |= mask;
                } else {
                    running = true;
                    while (!ready.isEmpty()) evaluate(ready.popInt());
                    running = false;
                    if (outstanding != 0) return null;
                    if (kernel != null) result = mask(kernel.root());
                }
                if (kernel != null && query == null) results.put(key, new Result(kernel, key, axes, result, callees));
                return result;
            }

            private void evaluate(int id) {
                final int index = index(id);
                final IrNode node = graph.getNode(id);
                final IntList operands = graph.getValue().getOperands(id);
                if (node instanceof KernelArgumentNode argument) {
                    final int slot = argument.slot();
                    final var owner = kernel != null ? kernel.declaration() : (KernelNode) graph.getNode(IrNode.association(graph, id, 0));
                    if (slot >= owner.uniformArgumentCount()) axes.set(index, argumentAxes.applyAsInt(slot));
                } else if (CallSite.isCall(node)) {
                    evaluateCall(id, index, node, operands);
                    return;
                } else {
                    int result = 0;
                    for (int operand : operands) result |= mask(operand);
                    axes.set(index, result);
                }
                publish(id);
            }

            private void evaluateCall(int id, int index, IrNode node, IntList operands) {
                int local = 0;
                for (int i = 0; i < operands.size(); i++) {
                    if (CallSite.parameterSlot(node, i) < 0) local |= mask(operands.getInt(i));
                }
                axes.set(index, local);
                final IntList targets = graph.getAssociation().getOperands(id);
                if (targets.isEmpty()) {
                    // The verifier diagnoses missing targets after computing uniformity.
                    publish(id);
                    return;
                }
                // Count all branch slots before requesting any cached result.
                remaining[index] = targets.size();
                for (int slot = 0; slot < targets.size(); slot++) {
                    final var target = dependencies.kernel(targets.getInt(slot));
                    final var bound = KernelUniformityContext.bind(target, node, operands, this::mask, local);
                    if (kernel != null && query == null) callees.put(kernel.callsAt(id).get(slot), bound);
                    request(bound, result -> {
                        axes.set(index, axes.get(index) | result);
                        if (--remaining[index] == 0) {
                            publish(id);
                            if (!running) schedule();
                        }
                    });
                }
            }

            private void publish(int id) {
                outstanding--;
                for (int usage : graph.getValue().getUsages(id)) {
                    final int index = index(usage);
                    if (index >= 0 && remaining[index] > 0 && --remaining[index] == 0) ready.add(usage);
                }
            }
        }
    }
}
