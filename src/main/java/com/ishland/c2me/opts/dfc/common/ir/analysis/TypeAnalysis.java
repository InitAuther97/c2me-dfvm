package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.LongUtil;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.PackedVolumeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ReturnNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.PathSelectionNode;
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

    private TypeAnalysis(IrType[] types) {
        this.types = types;
    }

    public static TypeAnalysis build(GraphContext context) {
        return build(context, id -> context.getIrGraph().getNode(id).initialType());
    }

    /// Supply an initial type for each live ID, including any argument assumptions.
    public static TypeAnalysis build(GraphContext context, TypeProvider initial) {
        final Solver solver = new Solver(context, initial);
        solver.solve();
        return new TypeAnalysis(solver.types);
    }

    @Override
    public IrType getType(int id) {
        return Objects.requireNonNull(types[id], "No type for a deleted node");
    }

    @Override
    public TypeAnalysis remap(NodeIdMapping mapping) {
        final var compact = mapping.remap(types, IrType[]::new);
        return compact == types ? this : new TypeAnalysis(compact);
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

    /// Working state for one solve or canonicalization run. Reuse the graph's
    /// usage lists, supplementing them with the implicit dependencies below.
    public static final class Solver implements TypeProvider {
        private final GraphContext context;
        private final IrGraph graph;
        private IrType[] types;
        private TypeAnalysis shared;
        private final @Nullable AnalysisChanges changes;
        private final BitSet pending = new BitSet();
        private int initialized;

        /// Share the previous table until the first changed fact.
        Solver(GraphContext context, TypeAnalysis established, @Nullable AnalysisChanges changes) {
            this.context = context;
            this.graph = context.getIrGraph();
            this.changes = changes;
            shared = established;
            types = established.types;
            initialized = types.length;
        }

        private Solver(GraphContext context, TypeProvider initial) {
            this.context = context;
            this.graph = context.getIrGraph();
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
            if (shared == null) {
                if (types.length != initialized) types = Arrays.copyOf(types, initialized);
                shared = new TypeAnalysis(types);
            }
            return shared;
        }

        /// Compact the initialized prefix. Nodes added since the last solve
        /// still follow that prefix and will be initialized by the next solve.
        void remap(NodeIdMapping mapping) {
            shared = snapshot().remap(mapping);
            types = shared.types;
            initialized = types.length;
            mapping.remapInPlace(pending);
        }

        /// Rewiring can change which IDs a descriptor or extractor reads even
        /// when the type of the root, return, or packed volume stays the same.
        public void enqueue(int id) {
            pending.set(id);
            final var node = graph.getNode(id);
            if (node instanceof KernelRootNode) {
                for (int owner : graph.getMemory().getOperands(id)) pending.set(owner);
            } else if (node instanceof ReturnNode) {
                for (int i = 0; i < graph.countPrograms(); i++) {
                    final long program = graph.getProgramAt(i);
                    if (LongUtil.getHigh(program) != id) continue;
                    for (int owner : graph.getMemory().getOperands(LongUtil.getLow(program))) pending.set(owner);
                    break;
                }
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
                    final var node = graph.getNode(id);
                    if (node == null) continue;
                    // A typed operation can run before a generic producer such
                    // as a call has resolved its numeric kind. Phis must
                    // still meet a known input with an unresolved back edge.
                    final IrType next = !(node instanceof PathSelectionNode) && hasUnknownOperand(id)
                            ? node.initialType() : node.compute(graph, id, this, context);
                    if (next != null) setType(id, next, changed);
                    // A replacement literal or argument supplies its type by
                    // declaration. It must not inherit the previous node's fact.
                    else if (changes != null && changes.wasReplaced(id)) setType(id, node.initialType(), changed);
                }
            }
        }

        private void setType(int id, IrType next, @Nullable IntConsumer changed) {
            if (next.equals(types[id])) return;
            writableTypes()[id] = next;
            for (int usage : graph.getValue().getUsages(id)) enqueue(usage);
            for (int usage : graph.getMemory().getUsages(id)) enqueue(usage);
            for (int usage : graph.getControl().getUsages(id)) enqueue(usage);
            if (changed != null) changed.accept(id);
        }

        private boolean hasUnknownOperand(int id) {
            for (int input : graph.getValue().getOperands(id)) {
                if (TypeUtil.getValueType(this, input) == FormalType.TOP) return true;
            }
            return false;
        }
    }
}
