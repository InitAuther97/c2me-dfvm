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
import com.ishland.c2me.opts.dfc.common.ir.stamp.ForeignKernelStamp;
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
    static final class Axes extends LocalAnalysis.Facts<Integer> {
        private final BitSet x;
        private final BitSet y;
        private final BitSet z;

        Axes(@Nullable Kernel kernel) {
            this(kernel, new BitSet(), new BitSet(), new BitSet());
        }

        private Axes(@Nullable Kernel kernel, BitSet x, BitSet y, BitSet z) {
            super(kernel);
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

        @Override
        Integer get(int id) {
            final int index = index(id);
            return (x.get(index) ? AXIS_X : 0) | (y.get(index) ? AXIS_Y : 0) | (z.get(index) ? AXIS_Z : 0);
        }

        @Override
        void set(int id, Integer mask) {
            final int index = index(id);
            if ((mask & ~ALL_AXES) != 0) throw new IllegalArgumentException("Invalid axis mask " + mask);
            x.set(index, (mask & AXIS_X) != 0);
            y.set(index, (mask & AXIS_Y) != 0);
            z.set(index, (mask & AXIS_Z) != 0);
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

    /// Generic queries read formal masks from the declaration. In a bound
    /// solve the framework has already seeded each formal from the caller.
    static final class Local extends LocalAnalysis<KernelUniformityContext, Integer, Axes> {
        private final IntUnaryOperator argumentAxes;

        Local(IrGraph graph, IntUnaryOperator argumentAxes) {
            super(graph);
            this.argumentAxes = argumentAxes;
        }

        @Override
        KernelUniformityContext entry(Kernel kernel) {
            return KernelUniformityContext.of(kernel, argumentAxes);
        }

        @Override
        Axes allocate(Kernel kernel, KernelUniformityContext binding) {
            return new Axes(kernel);
        }

        @Override
        Integer evaluate(Axes axes, int id) {
            final var node = graph.getNode(id);
            if (node instanceof KernelArgumentNode argument) {
                final var owner = (KernelNode) graph.getNode(IrNode.association(graph, id, 0));
                return argument.slot() < owner.uniformArgumentCount() ? 0 : argumentAxes.applyAsInt(argument.slot());
            }
            if (CallSite.isCall(node)) return axes.get(id);
            int result = 0;
            for (int input : graph.getValue().getOperands(id)) result |= axes.get(input);
            return result;
        }

        @Override
        boolean prepareCall(Axes axes, int id) {
            final var node = graph.getNode(id);
            final var operands = graph.getValue().getOperands(id);
            int local = 0;
            for (int i = 0; i < operands.size(); i++) {
                if (CallSite.parameterSlot(node, i) < 0) local |= axes.get(operands.getInt(i));
            }
            axes.set(id, local);
            return true;
        }

        @Override
        KernelUniformityContext bind(Axes axes, CallSite site, Kernel target) {
            final int id = site.invocation();
            return KernelUniformityContext.bind(target, graph.getNode(id), graph.getValue().getOperands(id), axes::get, axes.get(id));
        }

        @Override
        void receive(Axes axes, CallSite site, Integer summary) {
            final int id = site.invocation();
            axes.set(id, axes.get(id) | summary);
        }

        @Override
        Integer foreign(ForeignKernelStamp stamp, KernelUniformityContext binding) {
            int result = 0;
            for (int mask : binding.arguments()) result |= mask;
            return result;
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

    private static Axes generic(IrGraph graph, KernelDependencyAnalysis dependencies, IntUnaryOperator binding, int root) {
        return new InterproceduralDriver<>(dependencies, new Local(graph, binding)).solveGraph(new Axes(null), root);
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
        final var analysis = new Local(graph, UniformityAnalysis::defaultAxes);
        Axes next = axes;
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
                final int mask = node == null ? 0 : analysis.evaluate(next, id);
                if (mask != next.get(id)) {
                    if (next == axes) next = axes.copy();
                    next.set(id, mask);
                } else if (visited.get(id)) {
                    continue;
                }
                visited.set(id);
                if (node != null) {
                    for (int usage : graph.getValue().getUsages(id)) pending.set(usage);
                }
            }
        }
        return new UniformityAnalysis(graph, dependencies, next);
    }
}
