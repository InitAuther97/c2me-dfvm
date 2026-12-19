package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.PackedVolumeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ReturnNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.PathSelectionNode;
import com.ishland.c2me.opts.dfc.common.ir.type.FormalType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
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

    /// A local solve receives its boundary facts from the caller. Requesting
    /// an unavailable result only schedules work in the outer driver.
    interface Environment {
        KernelDependencyAnalysis.Kernel kernel();
        IrType argument(int slot);
        IntegerType volumeComponent(int component);
        boolean prepare(int invocation, TypeProvider types);
        IrType callResult(int invocation, int slot);
    }

    /// Working state for one solve or canonicalization run. Reuse the graph's
    /// usage lists, supplementing them with the implicit dependencies below.
    public static final class Solver implements TypeProvider {
        private final GraphContext context;
        private final IrGraph graph;
        private IrType[] types;
        private TypeAnalysis shared;
        private final @Nullable AnalysisChanges changes;
        private final @Nullable Environment environment;
        private final BitSet pending = new BitSet();
        private int initialized;

        /// Share the previous table until the first changed fact.
        Solver(GraphContext context, TypeAnalysis established, @Nullable AnalysisChanges changes) {
            this.context = context;
            this.graph = context.getIrGraph();
            this.changes = changes;
            environment = null;
            shared = established;
            types = established.types;
            initialized = types.length;
        }

        private Solver(GraphContext context, TypeProvider initial) {
            this.context = context;
            this.graph = context.getIrGraph();
            changes = null;
            environment = null;
            initialized = graph.nodes().size();
            types = new IrType[initialized];
            for (int id = 0; id < initialized; id++) {
                if (graph.getNode(id) == null) continue;
                types[id] = Objects.requireNonNull(initial.getType(id), "Missing type seed");
                pending.set(id);
            }
        }

        /// In a pure kernel, settle each value once after all its inputs
        /// arrive. Null denotes pending work, distinct from a computed TOP.
        Solver(GraphContext context, Environment environment) {
            this.context = context;
            graph = context.getIrGraph();
            this.environment = environment;
            changes = null;
            initialized = environment.kernel().nodes().size();
            types = new IrType[initialized];
            pending.set(0, initialized);
        }

        @Override
        public IrType getType(int id) {
            return types[environment == null ? id : environment.kernel().index(id)];
        }

        @Override
        public IrType callResult(IrGraph graph, int invocation, int slot) {
            return environment == null ? TypeProvider.super.callResult(graph, invocation, slot)
                    : environment.callResult(invocation, slot);
        }

        @Override
        public IntegerType volumeComponent(int component) {
            return environment == null ? IntegerType.BOT : environment.volumeComponent(component);
        }

        IrType[] completedBody() {
            if (environment == null) throw new IllegalStateException("Expected a kernel solver");
            for (IrType type : types) Objects.requireNonNull(type, "Unresolved kernel value");
            return types;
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

        /// A return's control type and a packed volume's marker type do not
        /// reflect changes to their operands. Revisit the readers directly.
        public void enqueue(int id) {
            if (environment != null) {
                final int index = environment.kernel().index(id);
                if (index >= 0 && types[index] == null) pending.set(index);
                return;
            }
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
            if (environment == null) initializeNewNodes();
            while (!pending.isEmpty()) {
                for (int index = pending.nextSetBit(0); index >= 0; index = pending.nextSetBit(index + 1)) {
                    pending.clear(index);
                    final int id = environment == null ? index : environment.kernel().nodes().getInt(index);
                    final var node = graph.getNode(id);
                    if (node == null) continue;
                    if (environment != null && !inputsReady(id, environment.kernel())) continue;
                    // A typed operation can run before a generic producer such
                    // as a call has resolved its numeric kind. Phis must
                    // still meet a known input with an unresolved back edge.
                    final boolean unknown = !(node instanceof PathSelectionNode) && hasUnknownOperand(id);
                    if (!unknown && environment != null && !environment.prepare(id, this)) continue;
                    final IrType next = unknown ? node.initialType() : node.compute(graph, id, this, context);
                    if (next != null) setType(id, index, next, changed);
                    else if (environment != null) {
                        final IrType seed = node instanceof KernelArgumentNode argument
                                ? environment.argument(argument.slot()) : node.initialType();
                        setType(id, index, seed, changed);
                    } else if (changes != null && changes.wasReplaced(id)) {
                        // A replacement literal or argument supplies its type
                        // by declaration, independently of the previous fact.
                        setType(id, index, node.initialType(), changed);
                    }
                }
            }
        }

        private boolean inputsReady(int id, KernelDependencyAnalysis.Kernel kernel) {
            for (int input : graph.getValue().getOperands(id)) {
                if (types[kernel.index(input)] == null) return false;
            }
            return true;
        }

        private void setType(int id, int index, IrType next, @Nullable IntConsumer changed) {
            if (next.equals(types[index])) return;
            writableTypes()[index] = next;
            for (int usage : graph.getValue().getUsages(id)) enqueue(usage);
            if (environment != null) return;
            for (int usage : graph.getMemory().getUsages(id)) enqueue(usage);
            for (int usage : graph.getControl().getUsages(id)) enqueue(usage);
            for (int usage : graph.getAssociation().getUsages(id)) {
                if (AssociationKind.propagatesSummary(graph, id, usage)) enqueue(usage);
            }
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
