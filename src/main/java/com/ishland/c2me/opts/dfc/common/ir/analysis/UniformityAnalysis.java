package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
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
        private final BitSet x;
        private final BitSet y;
        private final BitSet z;

        Axes() {
            x = new BitSet();
            y = new BitSet();
            z = new BitSet();
        }

        Axes(Axes source) {
            x = (BitSet) source.x.clone();
            y = (BitSet) source.y.clone();
            z = (BitSet) source.z.clone();
        }

        int get(int index) {
            return (x.get(index) ? AXIS_X : 0) | (y.get(index) ? AXIS_Y : 0) | (z.get(index) ? AXIS_Z : 0);
        }

        void set(int index, int mask) {
            if ((mask & ~ALL_AXES) != 0) throw new IllegalArgumentException("Invalid axis mask " + mask);
            x.set(index, (mask & AXIS_X) != 0);
            y.set(index, (mask & AXIS_Y) != 0);
            z.set(index, (mask & AXIS_Z) != 0);
        }

        BitSet nodes(int axis) {
            return switch (axis) {
                case AXIS_X -> x;
                case AXIS_Y -> y;
                case AXIS_Z -> z;
                default -> throw new IllegalArgumentException("Expected one coordinate axis");
            };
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

    private static UniformityAnalysis build(IrGraph graph, Supplier<KernelDependencyAnalysis> dependencies) {
        return new UniformityAnalysis(graph, dependencies, InterproceduralUniformityAnalysis.generic(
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
        return (BitSet) axes.nodes(axis).clone();
    }

    /// Rebind the requested expression for a one-off query. For repeated
    /// queries solve a KernelUniformityContext once and reuse its result.
    public int varyingAxes(int id, IntUnaryOperator argumentAxes) {
        if (revision != graph.modCount()) throw new IllegalStateException("Cannot rebind a stale uniformity snapshot");
        if (isUniform(id)) return 0;
        return InterproceduralUniformityAnalysis.generic(graph, dependencies.get(), argumentAxes, id).get(id);
    }

    @Override
    public UniformityAnalysis remap(NodeIdMapping mapping) {
        final Axes compact = new Axes(axes);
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
                int mask = 0;
                if (node != null) {
                    for (int input : graph.getValue().getOperands(id)) mask |= next.get(input);
                }
                if (mask != next.get(id)) {
                    if (next == axes) next = new Axes(axes);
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
