package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.FindFirstNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.ISTable;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.InterpolatedNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.IntervalSelectNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelInvokeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;
import java.util.function.IntUnaryOperator;

/// Tracks which work-item arguments can affect each HIR value within its kernel.
/// Each snapshot describes one revision of the HIR graph.
public final class UniformityAnalysis implements Analysis<UniformityAnalysis> {

    public static final int AXIS_X = 1;
    public static final int AXIS_Y = 2;
    public static final int AXIS_Z = 4;
    public static final int ALL_AXES = AXIS_X | AXIS_Y | AXIS_Z;

    private final BitSet[] varyingSlots;

    private UniformityAnalysis(BitSet[] varyingSlots) {
        this.varyingSlots = varyingSlots;
    }

    /// Builds the analysis for a HIR graph with body roots and argument ownership wired.
    public static UniformityAnalysis build(IrGraph graph) {
        return new Builder(graph).build();
    }

    @Override
    public UniformityAnalysis remap(NodeIdMapping mapping) {
        // Bits identify formal parameter slots. Only the array index is a node ID.
        final var compact = mapping.remap(varyingSlots, BitSet[]::new);
        return compact == varyingSlots ? this : new UniformityAnalysis(compact);
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.kernelLayoutChanged() || changes.controlFlowChanged();
    }

    /// Recompute ordinary expressions from their current inputs so removing
    /// an edge can also remove a dependency. Call summaries are temporary
    /// builder state, so defer to a fresh build if a change crosses a call.
    @Override
    public @Nullable UniformityAnalysis update(GraphContext context, AnalysisChanges changes) {
        if (changes.nextDirtyNode(0) < 0) return this;
        final IrGraph graph = context.getIrGraph();
        final int size = graph.nodes().size();
        BitSet[] slots = size == varyingSlots.length ? varyingSlots : Arrays.copyOf(varyingSlots, size);
        final BitSet pending = changes.copyDirtyNodes();
        while (!pending.isEmpty()) {
            for (int id = pending.nextSetBit(0); id >= 0; id = pending.nextSetBit(id + 1)) {
                pending.clear(id);
                final IrNode node = graph.getNode(id);
                if (node instanceof KernelArgumentNode || Builder.isSummary(node) || isCall(node)) return null;
                BitSet next = null;
                if (node != null) {
                    for (int input : graph.getValue().getOperands(id)) next = union(next, slots[input]);
                    for (int input : graph.getMemory().getOperands(id)) next = union(next, slots[input]);
                }
                if (Objects.equals(slots[id], next)) continue;
                if (node instanceof KernelRootNode) {
                    final int owner = IrNode.memory(graph, id, 0);
                    for (int usage : graph.getMemory().getUsages(owner)) {
                        if (isCall(graph.getNode(usage)) || graph.getNode(usage) instanceof ISTable) return null;
                    }
                }
                if (slots == varyingSlots) slots = varyingSlots.clone();
                slots[id] = next;
                if (node == null) continue;
                for (int usage : graph.getValue().getUsages(id)) pending.set(usage);
                for (int usage : graph.getMemory().getUsages(id)) pending.set(usage);
            }
        }
        return slots == varyingSlots ? this : new UniformityAnalysis(slots);
    }

    private static boolean isCall(IrNode node) {
        return node instanceof KernelInvokeNode || node instanceof InterpolatedNode
                || node instanceof IntervalSelectNode || node instanceof FindFirstNode;
    }

    /// Share immutable sets along chains. Return the original reference when
    /// the incoming set contributes no additional slots.
    private static BitSet union(BitSet result, BitSet incoming) {
        if (incoming == null || incoming == result) return result;
        if (result == null) return incoming;
        int slot = incoming.nextSetBit(0);
        while (slot >= 0 && result.get(slot)) slot = incoming.nextSetBit(slot + 1);
        if (slot < 0) return result;
        final BitSet union = (BitSet) result.clone();
        union.or(incoming);
        return union;
    }

    /// Uniform within the launch, including arguments in the uniform prefix.
    public boolean isUniform(int id) {
        return varyingAxes(id) == 0;
    }

    /// Axes in the owning kernel's standard `[volume, X, Y, Z, captures...]` frame.
    /// A varying capture can depend on any axis until its binding is known.
    public int varyingAxes(int id) {
        return varyingAxes(id, slot -> switch (slot) {
            case 1 -> AXIS_X;
            case 2 -> AXIS_Y;
            case 3 -> AXIS_Z;
            default -> ALL_AXES;
        });
    }

    /// Maps a value to a particular invocation's axes. The mapping takes a formal
    /// argument slot and returns the axis mask of its actual binding. Use this
    /// overload for custom signatures or a callee viewed from a particular caller.
    public int varyingAxes(int id, IntUnaryOperator argumentAxes) {
        final BitSet slots = varyingSlots[id];
        if (slots == null) return 0;
        int axes = 0;
        for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
            axes |= argumentAxes.applyAsInt(slot);
        }
        return axes;
    }

    private static final class Builder {
        private final IrGraph graph;
        private final BitSet[] slots;
        private final IntArrayList pending = new IntArrayList();

        private Builder(IrGraph graph) {
            this.graph = graph;
            this.slots = new BitSet[graph.nodes().size()];
        }

        private UniformityAnalysis build() {
            for (int id = 0; id < slots.length; id++) {
                if (graph.getNode(id) == null) continue;
                final IrNode node = graph.getNode(id);
                if (node instanceof KernelArgumentNode argument) {
                    final var owner = (KernelNode) graph.getNode(IrNode.memory(graph, id, 0));
                    if (argument.slot() >= owner.uniformArgumentCount()) {
                        seed(id, argument.slot(), argument.slot() + 1);
                    }
                } else if (node instanceof KernelNode kernel && kernel.isForeign()) {
                    // A foreign implementation may use every per-item argument.
                    seed(id, kernel.uniformArgumentCount(), kernel.parameterTypes().size());
                }
            }

            // Roots supply implicit result dependencies to callers. Revisit a call
            // whenever either its actual arguments or its callee summary grows.
            while (!pending.isEmpty()) {
                final int id = pending.popInt();
                if (graph.getNode(id) instanceof KernelRootNode) {
                    merge(IrNode.memory(graph, id, 0), id);
                } else {
                    propagate(id, graph.getValue().getUsages(id));
                    propagate(id, graph.getMemory().getUsages(id));
                }
            }

            // The markers themselves are uniform. Only calls use these summaries.
            for (int id = 0; id < slots.length; id++) {
                if (slots[id] != null && isSummary(graph.getNode(id))) slots[id] = null;
            }
            return new UniformityAnalysis(slots);
        }

        private void seed(int id, int first, int end) {
            if (first == end) return;
            slots[id] = new BitSet();
            slots[id].set(first, end);
            pending.add(id);
        }

        private void merge(int target, int source) {
            final BitSet result = union(slots[target], slots[source]);
            if (result == slots[target]) return;
            slots[target] = result;
            pending.add(target);
        }

        private static boolean isSummary(IrNode node) {
            return node instanceof KernelNode || node instanceof ISTable;
        }

        private void propagate(int id, IntList usages) {
            final boolean summary = isSummary(graph.getNode(id));
            for (int usage : usages) {
                final IrNode node = graph.getNode(usage);
                if (isCall(node)) {
                    bindCall(usage, node);
                } else if (!summary || node instanceof ISTable) {
                    // Union branch summaries in the table. Ignore ownership edges
                    // from descriptors to arguments and roots.
                    merge(usage, id);
                }
            }
        }

        private void bindCall(int id, IrNode node) {
            final IntList args = graph.getValue().getOperands(id);
            final IntList memory = graph.getMemory().getOperands(id);
            // The verifier checks call shape after building the analysis.
            if (memory.size() != 1) {
                for (int argument : args) merge(id, argument);
                return;
            }
            final BitSet used = slots[memory.getInt(0)];
            for (int i = 0; i < args.size(); i++) {
                final int slot = parameterSlot(node, i);
                if (slot < 0 || (used != null && used.get(slot))) merge(id, args.getInt(i));
            }
        }

        /// A negative slot means the operation itself consumes the argument,
        /// regardless of which parameters the callee uses.
        private static int parameterSlot(IrNode node, int operand) {
            if (node instanceof IntervalSelectNode) return operand - 1; // Selector precedes the arguments.
            if (node instanceof FindFirstNode search) {
                if (operand < FindFirstNode.FIRST_OFFSET_SLOT) return -1; // Volume, step and bounds.
                // Skip the predicate's volume and its locally supplied scan coordinate.
                final int offset = operand - FindFirstNode.FIRST_OFFSET_SLOT;
                return offset < search.ordinal() ? offset + 1 : offset + 2;
            }
            return operand;
        }
    }
}
