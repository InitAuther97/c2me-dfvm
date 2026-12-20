package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.PackedVolumeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.PathSelectionNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ReturnNode;
import com.ishland.c2me.opts.dfc.common.ir.stamp.ForeignKernelStamp;
import com.ishland.c2me.opts.dfc.common.ir.type.FormalType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;
import java.util.function.IntConsumer;

/// Inferred types for one graph revision. Solving a second set of assumptions
/// leaves the first result and the IR untouched.
public final class TypeAnalysis implements Analysis<TypeAnalysis>, TypeProvider {

    private final TypeFacts facts;

    private TypeAnalysis(TypeFacts facts) {
        this.facts = facts;
    }

    public static TypeAnalysis build(GraphContext context) {
        return build(context, id -> context.getIrGraph().getNode(id).initialType());
    }

    /// Supply an initial type for each live ID, including any argument assumptions.
    public static TypeAnalysis build(GraphContext context, TypeProvider initial) {
        final Solver solver = new Solver(context, initial);
        solver.solve();
        return solver.snapshot();
    }

    @Override
    public IrType getType(int id) {
        return Objects.requireNonNull(facts.getType(id), "No type for a deleted node");
    }

    @Override
    public TypeAnalysis remap(NodeIdMapping mapping) {
        final var compact = mapping.remap(facts.values, IrType[]::new);
        return compact == facts.values ? this : new TypeAnalysis(new TypeFacts(compact));
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.kernelLayoutChanged() || changes.controlFlowChanged();
    }

    /// Reuse a live canonicalization solver or repair a cached HIR result.
    /// Arbitrary edits to a cyclic MIR graph can require restarting a full
    /// loop from its initial facts, even if a local fixed point still holds.
    @Override
    public @Nullable TypeAnalysis update(GraphContext context, AnalysisChanges changes) {
        if (changes.nextDirtyNode(0) < 0) return this;
        final Solver active = changes.solvers.isEmpty() ? null : changes.solvers.getLast();
        if (active == null && context.getIrGraph().countPrograms() != 0) return null;
        final Solver solver = active != null ? active : new Solver(context, this, changes);
        solver.initializeNewNodes();
        for (int id = changes.nextDirtyNode(0); id >= 0; id = changes.nextDirtyNode(id + 1)) {
            final var node = solver.graph.getNode(id);
            if (node == null) solver.writableTypes()[id] = null;
            else solver.enqueue(id);
        }
        solver.solve();
        return solver.snapshot();
    }

    /// The graph worklist and the HIR driver use the same transfer rules.
    static final class Local extends LocalAnalysis<KernelTypeContext, IrType, TypeFacts> {
        private final GraphContext context;
        private final @Nullable AnalysisChanges changes;

        Local(GraphContext context, @Nullable AnalysisChanges changes) {
            super(context.getIrGraph());
            this.context = context;
            this.changes = changes;
        }

        @Override
        KernelTypeContext entry(Kernel kernel) {
            return new KernelTypeContext(kernel.descriptor(), kernel.declaration().parameterTypes());
        }

        @Override
        TypeFacts allocate(Kernel kernel, KernelTypeContext binding) {
            return new TypeFacts(kernel, binding);
        }

        @Override
        IrType evaluate(TypeFacts facts, int id) {
            final var node = graph.getNode(id);
            // A phi can meet a known input with an unresolved back edge.
            if (!(node instanceof PathSelectionNode) && hasUnknownOperand(facts, id)) return node.initialType();
            final IrType next = node.compute(graph, id, facts, context);
            if (next != null) return next;
            // Replaced declarations must discard the previous node's seed.
            final IrType seed = changes != null && changes.wasReplaced(id) ? null : facts.get(id);
            return seed != null ? seed : node.initialType();
        }

        private boolean hasUnknownOperand(TypeFacts facts, int id) {
            for (int input : graph.getValue().getOperands(id)) {
                if (TypeUtil.getValueType(facts, input) == FormalType.TOP) return true;
            }
            return false;
        }

        @Override
        boolean prepareCall(TypeFacts facts, int id) {
            return !hasUnknownOperand(facts, id);
        }

        @Override
        KernelTypeContext bind(TypeFacts facts, CallSite site, Kernel target) {
            return KernelTypeContext.bind(graph, facts, site, target);
        }

        @Override
        void receive(TypeFacts facts, CallSite site, IrType summary) {
            facts.receive(site, summary);
        }

        @Override
        IrType foreign(ForeignKernelStamp stamp, KernelTypeContext binding) {
            return stamp.computeType(binding.arguments()::get);
        }
    }

    /// Working state for one solve or canonicalization run. Reuse the graph's
    /// usage lists, supplementing them with the implicit dependencies below.
    public static final class Solver implements TypeProvider {
        private final Local analysis;
        private final IrGraph graph;
        private TypeFacts facts;
        private TypeAnalysis shared;
        private final BitSet pending = new BitSet();
        private int initialized;

        /// Share the previous table until the first changed fact.
        Solver(GraphContext context, TypeAnalysis established, @Nullable AnalysisChanges changes) {
            analysis = new Local(context, changes);
            graph = analysis.graph;
            shared = established;
            facts = established.facts;
            initialized = facts.values.length;
        }

        private Solver(GraphContext context, TypeProvider initial) {
            analysis = new Local(context, null);
            graph = analysis.graph;
            initialized = graph.nodes().size();
            facts = new TypeFacts(new IrType[initialized]);
            for (int id = 0; id < initialized; id++) {
                if (graph.getNode(id) == null) continue;
                facts.values[id] = Objects.requireNonNull(initial.getType(id), "Missing type seed");
                pending.set(id);
            }
        }

        @Override
        public IrType getType(int id) {
            return facts.getType(id);
        }

        private IrType[] writableTypes() {
            if (shared != null) {
                facts = new TypeFacts(facts.values.clone());
                shared = null;
            }
            return facts.values;
        }

        private TypeAnalysis snapshot() {
            if (shared == null) {
                if (facts.values.length != initialized) facts = new TypeFacts(Arrays.copyOf(facts.values, initialized));
                shared = new TypeAnalysis(facts);
            }
            return shared;
        }

        /// Compact the initialized prefix. Nodes added since the last solve
        /// still follow that prefix and will be initialized by the next solve.
        void remap(NodeIdMapping mapping) {
            shared = snapshot().remap(mapping);
            facts = shared.facts;
            initialized = facts.values.length;
            mapping.remapInPlace(pending);
        }

        /// A return's control type and a packed volume's marker type do not
        /// reflect changes to their operands. Revisit the readers directly.
        public void enqueue(int id) {
            pending.set(id);
            final var node = graph.getNode(id);
            if (node instanceof ReturnNode) {
                for (int owner : graph.getAssociation().getUsages(id)) pending.set(owner);
            } else if (node instanceof PackedVolumeNode) {
                for (int usage : graph.getValue().getUsages(id)) pending.set(usage);
            }
        }

        private void initializeNewNodes() {
            final int size = graph.nodes().size();
            if (size > facts.values.length) {
                final int capacity = Math.max(size, facts.values.length + (facts.values.length >> 1));
                facts = new TypeFacts(Arrays.copyOf(facts.values, capacity));
                shared = null;
            }
            while (initialized < size) {
                final int id = initialized++;
                final var node = graph.getNode(id);
                if (node != null) {
                    facts.values[id] = node.initialType();
                    pending.set(id);
                }
            }
        }

        public void solve() {
            solve(null);
        }

        /// Drain pending transfers without performing rewrites. A notification
        /// lets the canonicalizer revisit a node whose facts changed.
        public void solve(IntConsumer changed) {
            initializeNewNodes();
            while (!pending.isEmpty()) {
                for (int id = pending.nextSetBit(0); id >= 0; id = pending.nextSetBit(id + 1)) {
                    pending.clear(id);
                    if (graph.getNode(id) == null) continue;
                    setType(id, analysis.evaluate(facts, id), changed);
                }
            }
        }

        private void setType(int id, IrType next, @Nullable IntConsumer changed) {
            if (next.equals(facts.getType(id))) return;
            writableTypes()[id] = next;
            for (int usage : graph.getValue().getUsages(id)) enqueue(usage);
            for (int usage : graph.getMemory().getUsages(id)) enqueue(usage);
            for (int usage : graph.getControl().getUsages(id)) enqueue(usage);
            for (int usage : graph.getAssociation().getUsages(id)) {
                if (AssociationKind.propagatesSummary(graph, id, usage)) enqueue(usage);
            }
            if (changed != null) changed.accept(id);
        }
    }
}
