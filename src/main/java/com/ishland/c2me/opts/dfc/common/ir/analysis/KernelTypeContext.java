package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.FindFirstNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.InterpolatedNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.PackedVolumeNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.hir.VolumeType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.IntUtil;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/// A kernel and its input facts. Slot 0 carries the volume marker. Its
/// component ranges participate in the cache key independently of the marker.
public record KernelTypeContext(int descriptor, List<IrType> arguments, List<IntegerType> volume)
        implements InterproceduralAnalysis.ArgumentContext<KernelTypeContext> {

    public KernelTypeContext {
        arguments = List.copyOf(arguments);
        volume = List.copyOf(volume);
        if (arguments.isEmpty() || arguments.getFirst() != VolumeType.INSTANCE
                || volume.size() != PackedVolumeNode.COMPONENT_COUNT) {
            throw new IllegalArgumentException("Expected a volume formal and nine component ranges");
        }
    }

    public KernelTypeContext(int descriptor, List<IrType> arguments) {
        this(descriptor, arguments, Collections.nCopies(PackedVolumeNode.COMPONENT_COUNT, IntegerType.BOT));
    }

    @Override
    public KernelTypeContext remap(NodeIdMapping mapping) {
        final int next = mapping.map(descriptor);
        return next == descriptor ? this : new KernelTypeContext(next, arguments, volume);
    }

    @Override
    public void validateArgument(KernelNode declaration, int slot) {
        if (!declaration.parameterTypes().get(slot).isSimilar(arguments.get(slot))) {
            throw new IllegalArgumentException("Wrong type for kernel " + descriptor + " slot " + slot);
        }
    }

    static KernelTypeContext bind(IrGraph graph, TypeProvider types, CallSite site, Kernel target) {
        final int id = site.invocation();
        final IrNode node = graph.getNode(id);
        final var inputs = graph.getValue().getOperands(id);
        final var arguments = new ArrayList<>(target.declaration().parameterTypes());
        int pack = -1;
        for (int i = 0; i < inputs.size(); i++) {
            final int slot = CallSite.parameterSlot(node, i);
            if (slot == 0) pack = inputs.getInt(i);
            if (slot >= 0) arguments.set(slot, TypeUtil.getValueType(types, inputs.getInt(i)));
        }

        final var volume = new ArrayList<IntegerType>(PackedVolumeNode.COMPONENT_COUNT);
        for (int component : graph.getValue().getOperands(pack)) {
            final IrType type = TypeUtil.getValueType(types, component);
            volume.add(type instanceof IntegerType range ? range : IntegerType.BOT);
        }
        if (node instanceof FindFirstNode search) {
            final var bottom = (IntegerType) TypeUtil.getValueType(types, inputs.getInt(FindFirstNode.BOTTOM_SLOT));
            final var top = (IntegerType) TypeUtil.getValueType(types, inputs.getInt(FindFirstNode.TOP_SLOT));
            // A predicate sees the probe, not the eventual search result.
            final IntegerType probe = bottom.isDetermined() && top.isDetermined() && bottom.min() <= top.max()
                    ? IntegerType.range(bottom.min(), top.max()) : IntegerType.BOT;
            arguments.set(1 + search.ordinal(), probe);
        } else if (node instanceof InterpolatedNode(int cellSizeXz, int cellSizeY)) {
            // One child fill covers both ends of every sampled cell on each axis.
            for (int axis = 0; axis < 3; axis++) {
                final IntegerType position = (IntegerType) arguments.get(axis + 1);
                final IntegerType size = IntegerType.constant(axis == 1 ? cellSizeY : cellSizeXz);
                final IntegerType cell = IntUtil.div(position, size, IntUtil.Rounding.FLOOR);
                final IntegerType lower = IntUtil.sub(IntUtil.mul(cell, size), volume.get(axis));
                final IntegerType upper = IntUtil.add(lower, size);
                arguments.set(axis + 1, lower.meet(upper));
            }
        }
        return new KernelTypeContext(site.callee(), arguments, volume);
    }
}
