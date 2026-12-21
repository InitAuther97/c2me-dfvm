package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.PackedVolumeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.PathSelectionNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ReturnNode;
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

    private final IrType[] types;
    private int length;

    private TypeAnalysis(IrType[] types, int length) {
        this.types = types;
        this.length = length;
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
        return Objects.requireNonNull(types[Objects.checkIndex(id, length)], "No type for a deleted node");
    }

    @Override
    public void remap(NodeIdMapping mapping) {
        if (mapping.markRemapped(this)) length = mapping.remapInPlace(types, length);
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

    /// Common inference for the graph worklist and the HIR driver. Each
    /// scheduler supplies the appropriate seeds and decides when to commit.
    private abstract static class Local {
        private final GraphContext context;
        final IrGraph graph;

        Local(GraphContext context) {
            this.context = context;
            this.graph = context.getIrGraph();
        }

        abstract TypeProvider inputs();

        final IrType infer(int id, @Nullable IrType seed) {
            final var node = graph.getNode(id);
            // A phi can meet a known input with an unresolved back edge.
            if (!(node instanceof PathSelectionNode) && hasUnknownOperand(id)) return node.initialType();
            final IrType next = node.compute(graph, id, inputs(), context);
            if (next != null) return next;
            return seed != null ? seed : node.initialType();
        }

        final boolean hasUnknownOperand(int id) {
            for (int input : graph.getValue().getOperands(id)) {
                if (TypeUtil.getValueType(inputs(), input) == FormalType.TOP) return true;
            }
            return false;
        }
    }

    static final class KernelSolver extends Local implements LocalSolver<KernelTypeContext, IrType, KernelTypes> {
        private final Kernel kernel;
        private final KernelTypeContext binding;
        private final KernelTypes view;
        private IrType[] types;

        KernelSolver(GraphContext context, Kernel kernel, KernelTypeContext binding) {
            super(context);
            binding.validate(kernel);
            this.kernel = kernel;
            this.binding = binding;
            types = new IrType[kernel.nodes().size() + kernel.calls().size()];
            view = new KernelTypes(kernel, types, binding.volume());
        }

        @Override
        TypeProvider inputs() {
            return view;
        }

        @Override
        public void evaluate(int id) {
            types[kernel.checkedIndex(id)] = graph.getNode(id) instanceof KernelArgumentNode argument
                    ? binding.arguments().get(argument.slot()) : infer(id, null);
        }

        @Override
        public boolean prepareCall(int id) {
            return !hasUnknownOperand(id);
        }

        @Override
        public KernelTypeContext bind(CallSite site, Kernel target) {
            return KernelTypeContext.bind(graph, view, site, target);
        }

        @Override
        public void receive(CallSite site, IrType summary) {
            types[view.summaryIndex(site.invocation(), site.slot())] = summary;
        }

        @Override
        public IrType summary() {
            final var stamp = kernel.declaration().foreign();
            return stamp == null ? view.getType(kernel.root()) : stamp.computeType(binding.arguments()::get);
        }

        @Override
        public KernelTypes snapshot() {
            types = null; // Relinquish the writable reference.
            return view;
        }
    }

    /// Graph-wide inference and incremental canonicalization.
    public static final class Solver extends Local implements TypeProvider {
        private final @Nullable AnalysisChanges changes;
        private IrType[] types;
        private TypeAnalysis shared;
        private final BitSet pending = new BitSet();
        private int initialized;

        /// Share the previous table until the first changed fact.
        Solver(GraphContext context, TypeAnalysis established, @Nullable AnalysisChanges changes) {
            super(context);
            this.changes = changes;
            shared = established;
            types = established.types;
            initialized = established.length;
        }

        private Solver(GraphContext context, TypeProvider initial) {
            super(context);
            changes = null;
            initialized = graph.nodes().size();
            types = new IrType[initialized];
            for (int id = 0; id < initialized; id++) {
                if (graph.getNode(id) == null) continue;
                types[id] = Objects.requireNonNull(initial.getType(id), "Missing type seed");
                pending.set(id);
            }
        }

        @Override
        TypeProvider inputs() {
            return this;
        }

        @Override
        public IrType getType(int id) {
            return types[id];
        }

        private IrType[] writableTypes() {
            if (shared != null) {
                types = types.clone();
                shared = null;
            }
            return types;
        }

        private TypeAnalysis snapshot() {
            if (shared == null) shared = new TypeAnalysis(types, initialized);
            return shared;
        }

        /// Compact the initialized prefix. Nodes added since the last solve
        /// still follow that prefix and will be initialized by the next solve.
        void remap(NodeIdMapping mapping) {
            if (shared == null) {
                initialized = mapping.remapInPlace(types, initialized);
            } else {
                shared.remap(mapping);
                initialized = shared.length;
            }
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
            if (size > types.length) {
                final int capacity = Math.max(size, types.length + (types.length >> 1));
                types = Arrays.copyOf(types, capacity);
                shared = null;
            } else if (size > initialized) {
                // Compression left spare capacity in a possibly published table.
                writableTypes();
            }
            while (initialized < size) {
                final int id = initialized++;
                final var node = graph.getNode(id);
                if (node != null) {
                    types[id] = node.initialType();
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
                    // A replacement declaration supplies a fresh seed.
                    final IrType seed = changes != null && changes.wasReplaced(id) ? null : types[id];
                    setType(id, infer(id, seed), changed);
                }
            }
        }

        private void setType(int id, IrType next, @Nullable IntConsumer changed) {
            if (next.equals(types[id])) return;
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
