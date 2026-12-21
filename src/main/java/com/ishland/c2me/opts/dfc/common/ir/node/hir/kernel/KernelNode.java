package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.analysis.UniformityAnalysis;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.HIRNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.stamp.ForeignKernelStamp;
import com.ishland.c2me.opts.dfc.common.ir.type.FormalType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.hir.VolumeType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/// The descriptor of a kernel: declares the kernel's name, the assumed
/// return value type (FormalType.TOP by default) used as this node's initial
/// type, and the metadata of a foreign implementation, if any.
///
/// A body kernel gets its result type from its {@link KernelRootNode}.
/// Associations from this descriptor mark argument ownership and call targets.
///
/// Association operands are [constantPool, group, optional body root].
/// The group scopes value numbering
/// and cache sharing. The ordered parameter types describe call operands.
/// Slot 0 is the packed launch volume. The first {@code uniformArgumentCount}
/// slots are bound once per launch.
///
/// For a named entry, {@code exportId} holds the caller's namespaced identifier
/// within its group. Generated callees and anonymous entries leave it null.
///
/// A foreign kernel (non-null {@code foreign}) has no implementation in the
/// graph. Its stamp computes the descriptor's range from the signature and
/// each invocation's range from the supplied arguments.
public record KernelNode(
        String name,
        IrType returnType,
        @Nullable ForeignKernelStamp foreign,
        List<IrType> parameterTypes,
        int uniformArgumentCount,
        @Nullable String exportId
) implements HIRNode {

    public static final int GROUP_SLOT = 1;
    public static final int RESULT_SLOT = 2;

    public KernelNode {
        parameterTypes = List.copyOf(parameterTypes);
        if (uniformArgumentCount < 1 || uniformArgumentCount > parameterTypes.size()) {
            throw new IllegalArgumentException("The uniform argument prefix must include the volume slot");
        }
        if (parameterTypes.getFirst() != VolumeType.INSTANCE || parameterTypes.lastIndexOf(VolumeType.INSTANCE) != 0) {
            throw new IllegalArgumentException("A kernel signature must have exactly one volume parameter at slot 0");
        }
        if (foreign != null) {
            if (!parameterTypes.equals(foreign.runtimeParameters())) {
                throw new IllegalArgumentException("Foreign kernel signature must match its stamp");
            }
            if (exportId != null) {
                throw new IllegalArgumentException("Only body kernels can be exported");
            }
            final IrType bound = foreign.returnType();
            if (returnType != FormalType.TOP && !returnType.equals(bound)) {
                throw new IllegalArgumentException("Foreign kernel return type must match its stamp");
            }
            returnType = bound;
        }
    }

    public KernelNode(String name, IrType returnType, @Nullable ForeignKernelStamp foreign,
                      List<IrType> parameterTypes, int uniformArgumentCount) {
        this(name, returnType, foreign, parameterTypes, uniformArgumentCount, null);
    }

    public KernelNode(String name, List<IrType> parameterTypes, int uniformArgumentCount) {
        this(name, FormalType.TOP, null, parameterTypes, uniformArgumentCount);
    }

    public KernelNode(String name, ForeignKernelStamp foreign, int uniformArgumentCount) {
        this(name, FormalType.TOP, foreign, foreign.runtimeParameters(), uniformArgumentCount);
    }

    public KernelNode(String name, ForeignKernelStamp foreign) {
        this(name, foreign, 1);
    }

    public KernelNode(String name, IrType returnType) {
        this(name, returnType, null, List.of(VolumeType.INSTANCE), 1);
    }

    public KernelNode(String name) {
        this(name, FormalType.TOP);
    }

    /// Prepends the packed launch volume to the remaining parameter types.
    public static List<IrType> launchParameterTypes(List<IrType> workItemTypes) {
        final List<IrType> types = new ArrayList<>(workItemTypes.size() + 1);
        types.add(VolumeType.INSTANCE);
        types.addAll(workItemTypes);
        return List.copyOf(types);
    }

    public boolean isForeign() {
        return foreign != null;
    }

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {
    }

    @Override
    public IrType initialType() {
        return returnType;
    }

    @Override
    public boolean computeVariance(IrGraph graph, int id, int slot, UniformityAnalysis variance) {
        if (slot < uniformArgumentCount || slot >= parameterTypes.size()) return false;
        return isForeign() || variance.variesWith(IrNode.association(graph, id, RESULT_SLOT), slot);
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        if (foreign != null) {
            // The shared descriptor keeps the bound over the whole signature.
            return null;
        }
        final var links = graph.getAssociation().getOperands(id);
        if (links.size() <= RESULT_SLOT) return null; // Still being constructed.
        return TypeUtil.getValueType(types, links.getInt(RESULT_SLOT));
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        return false;
    }

    @Override
    public boolean isEqual(IrNode that) {
        return equals(that);
    }

    @Override
    public int hash() {
        return hashCode();
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    @Override
    public int getCost() {
        return 0;
    }
}
