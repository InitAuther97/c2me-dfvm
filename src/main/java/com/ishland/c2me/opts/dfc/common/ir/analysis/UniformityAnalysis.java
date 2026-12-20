package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

/// Generic HIR dependency facts for all live nodes, including unused
/// expressions checked by the verifier. Each body uses its own signature.
public final class UniformityAnalysis implements Analysis<UniformityAnalysis> {
    public static final int AXIS_X = 1;
    public static final int AXIS_Y = 2;
    public static final int AXIS_Z = 4;
    public static final int ALL_AXES = AXIS_X | AXIS_Y | AXIS_Z;

    /// One bit per node per axis. Global snapshots use graph IDs. IPO
    /// contexts use the compact indices of their kernel body.
    static final class Axes {
        private final @Nullable Kernel kernel;
        private final BitSet x;
        private final BitSet y;
        private final BitSet z;

        private Axes(@Nullable Kernel kernel) {
            this(kernel, new BitSet(), new BitSet(), new BitSet());
        }

        private Axes(@Nullable Kernel kernel, BitSet x, BitSet y, BitSet z) {
            this.kernel = kernel;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        Axes remap(Kernel kernel) {
            return new Axes(kernel, x, y, z);
        }

        Axes copy() {
            return new Axes(kernel, (BitSet) x.clone(), (BitSet) y.clone(), (BitSet) z.clone());
        }

        private int index(int id) {
            return kernel == null ? id : kernel.checkedIndex(id);
        }

        int get(int id) {
            final int index = index(id);
            return (x.get(index) ? AXIS_X : 0) | (y.get(index) ? AXIS_Y : 0) | (z.get(index) ? AXIS_Z : 0);
        }

        BitSet nodes(int axis) {
            final BitSet local = switch (axis) {
                case AXIS_X -> x;
                case AXIS_Y -> y;
                case AXIS_Z -> z;
                default -> throw new IllegalArgumentException("Expected one coordinate axis");
            };
            if (kernel == null) return (BitSet) local.clone();
            final BitSet result = new BitSet();
            for (int i = local.nextSetBit(0); i >= 0; i = local.nextSetBit(i + 1)) result.set(kernel.nodes().getInt(i));
            return result;
        }
    }

    /// One set of axis bitsets per solve. Verification uses the declared
    /// uniform prefix even when particular calls pass constant arguments.
    private static final class Solver implements LocalSolver<KernelUniformityContext, Integer, Axes> {
        private final IrGraph graph;
        private final IntUnaryOperator argumentAxes;
        private Axes axes;
        private boolean shared;

        private Solver(IrGraph graph, Kernel kernel, KernelUniformityContext binding) {
            binding.validate(kernel);
            this.graph = graph;
            argumentAxes = binding.arguments()::getInt;
            axes = new Axes(kernel);
        }

        private Solver(IrGraph graph, IntUnaryOperator argumentAxes, @Nullable Axes previous) {
            this.graph = graph;
            this.argumentAxes = argumentAxes;
            axes = previous == null ? new Axes(null) : previous;
            shared = previous != null;
        }

        private void store(int id, int mask) {
            if ((mask & ~ALL_AXES) != 0) throw new IllegalArgumentException("Invalid axis mask " + mask);
            if (shared) {
                axes = axes.copy();
                shared = false;
            }
            final int index = axes.index(id);
            axes.x.set(index, (mask & AXIS_X) != 0);
            axes.y.set(index, (mask & AXIS_Y) != 0);
            axes.z.set(index, (mask & AXIS_Z) != 0);
        }

        private int compute(int id) {
            final var node = graph.getNode(id);
            if (node instanceof KernelArgumentNode argument) {
                if (axes.kernel == null) {
                    final var owner = (KernelNode) graph.getNode(IrNode.association(graph, id, 0));
                    if (argument.slot() < owner.uniformArgumentCount()) return 0;
                }
                return argumentAxes.applyAsInt(argument.slot());
            }
            int result = 0;
            for (int input : graph.getValue().getOperands(id)) result |= axes.get(input);
            return result;
        }

        @Override
        public void evaluate(int id) {
            // Calls accumulate their mask in prepareCall and receive.
            if (!CallSite.isCall(graph.getNode(id))) store(id, compute(id));
        }

        private boolean update(int id, boolean deleted) {
            final int mask = deleted ? 0 : compute(id);
            if (mask == axes.get(id)) return false;
            store(id, mask);
            return true;
        }

        @Override
        public boolean prepareCall(int id) {
            final var node = graph.getNode(id);
            final var operands = graph.getValue().getOperands(id);
            int local = 0;
            for (int i = 0; i < operands.size(); i++) {
                if (CallSite.parameterSlot(node, i) < 0) local |= axes.get(operands.getInt(i));
            }
            store(id, local);
            return true;
        }

        @Override
        public KernelUniformityContext bind(CallSite site, Kernel target) {
            final int id = site.invocation();
            return KernelUniformityContext.bind(target, graph.getNode(id), graph.getValue().getOperands(id), axes::get, axes.get(id));
        }

        @Override
        public void receive(CallSite site, Integer summary) {
            final int id = site.invocation();
            store(id, axes.get(id) | summary);
        }

        @Override
        public Integer summary() {
            final Kernel kernel = axes.kernel;
            if (kernel == null) throw new IllegalStateException("A graph query has no kernel summary");
            if (!kernel.declaration().isForeign()) return axes.get(kernel.root());
            int result = 0;
            for (int slot = 0; slot < kernel.declaration().parameterTypes().size(); slot++) {
                result |= argumentAxes.applyAsInt(slot);
            }
            return result;
        }

        @Override
        public Axes snapshot() {
            shared = true;
            return axes;
        }
    }

    private final IrGraph graph;
    private final int revision;
    private final Supplier<KernelDependencyAnalysis> dependencies;
    private final Axes axes;

    private UniformityAnalysis(IrGraph graph, Supplier<KernelDependencyAnalysis> dependencies, Axes axes) {
        this.graph = graph;
        this.revision = graph.modCount();
        this.dependencies = dependencies;
        this.axes = axes;
    }

    static int defaultAxes(int slot) {
        return switch (slot) {
            case 1 -> AXIS_X;
            case 2 -> AXIS_Y;
            case 3 -> AXIS_Z;
            default -> ALL_AXES;
        };
    }

    public static UniformityAnalysis build(IrGraph graph) {
        return build(graph, () -> KernelDependencyAnalysis.build(graph));
    }

    static UniformityAnalysis build(GraphContext context) {
        return build(context.getIrGraph(), context.analyses()::kernelDependencies);
    }

    static InterproceduralDriver<KernelUniformityContext, Integer, Axes> driver(IrGraph graph, KernelDependencyAnalysis dependencies) {
        return new InterproceduralDriver<>(graph, dependencies, (kernel, key) -> new Solver(graph, kernel, key));
    }

    private static Axes generic(IrGraph graph, KernelDependencyAnalysis dependencies, IntUnaryOperator binding, int root) {
        return driver(graph, dependencies).solveGraph(new Solver(graph, binding, null), root);
    }

    private static UniformityAnalysis build(IrGraph graph, Supplier<KernelDependencyAnalysis> dependencies) {
        return new UniformityAnalysis(graph, dependencies, generic(
                graph, dependencies.get(), UniformityAnalysis::defaultAxes, -1));
    }

    public boolean isUniform(int id) {
        return varyingAxes(id) == 0;
    }

    public int varyingAxes(int id) {
        return axes.get(id);
    }

    /// A caller-owned set of all graph IDs varying on the specified axis.
    public BitSet varyingNodes(int axis) {
        return axes.nodes(axis);
    }

    /// Rebind the requested expression for a one-off query. For repeated
    /// queries solve a KernelUniformityContext once and reuse its result.
    public int varyingAxes(int id, IntUnaryOperator argumentAxes) {
        if (revision != graph.modCount()) throw new IllegalStateException("Cannot rebind a stale uniformity snapshot");
        if (isUniform(id)) return 0;
        return generic(graph, dependencies.get(), argumentAxes, id).get(id);
    }

    @Override
    public UniformityAnalysis remap(NodeIdMapping mapping) {
        final Axes compact = axes.copy();
        mapping.remapInPlace(compact.x);
        mapping.remapInPlace(compact.y);
        mapping.remapInPlace(compact.z);
        return new UniformityAnalysis(graph, dependencies, compact);
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.kernelLayoutChanged() || changes.controlFlowChanged();
    }

    /// A capture substitution can change a caller's result even when both
    /// captures have the same generic mask. Follow all affected uses to the
    /// first call boundary, then rebuild on demand.
    @Override
    public @Nullable UniformityAnalysis update(GraphContext context, AnalysisChanges changes) {
        final BitSet pending = changes.copyDirtyNodes();
        final BitSet visited = new BitSet();
        final var solver = new Solver(graph, UniformityAnalysis::defaultAxes, axes);
        while (!pending.isEmpty()) {
            for (int id = pending.nextSetBit(0); id >= 0; id = pending.nextSetBit(id + 1)) {
                pending.clear(id);
                final IrNode node = graph.getNode(id);
                if (node instanceof KernelArgumentNode || node instanceof KernelNode || CallSite.isCall(node)) return null;
                if (node instanceof KernelRootNode) {
                    final int owner = KernelRootNode.descriptor(graph, id);
                    for (int usage : graph.getAssociation().getUsages(owner)) {
                        if (AssociationKind.propagatesSummary(graph, owner, usage)) return null;
                    }
                }
                if (!solver.update(id, node == null) && visited.get(id)) continue;
                visited.set(id);
                if (node != null) {
                    for (int usage : graph.getValue().getUsages(id)) pending.set(usage);
                }
            }
        }
        return new UniformityAnalysis(graph, dependencies, solver.snapshot());
    }
}
