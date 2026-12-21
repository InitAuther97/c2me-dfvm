package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Finds the first coordinate in a strided scan for which the predicate kernel
/// at association operand 0 returns true.
///
/// Value operands are `[volume, step, cBottom, cTop, aOffset, bOffset, captures...]`.
/// The uniform packed volume describes the two axes orthogonal to the scan
/// axis, in X/Y/Z order. On the scan axis its origin, size, and stride are
/// `(0, 0, 1)`. `aOffset` and `bOffset` are block offsets on the remaining axes
/// in X/Y/Z order. They and `cTop` can vary by search line. `cBottom` is uniform,
/// and `step` is a nonzero compile-time i32 constant.
///
/// A positive step starts at `cBottom` and scans up to `cTop`, inclusive. A
/// negative step starts at `cTop` and scans down to `cBottom`, inclusive,
/// skipping the scan when `cTop <= cBottom`. The result is the first matching
/// coordinate or the destination bound if none matches.
///
/// Each probe passes `[volume, offsetX, offsetY, offsetZ, captures...]` to the
/// predicate. The probe coordinate is inserted in the scan axis's offset slot.
public enum FindFirstNode implements KernelCallNode {

    SCAN_X, SCAN_Y, SCAN_Z;

    public static final int VOLUME_SLOT = 0;
    public static final int STEP_SLOT = 1;
    public static final int BOTTOM_SLOT = 2;
    public static final int TOP_SLOT = 3;
    public static final int FIRST_OFFSET_SLOT = 4;
    public static final int FIRST_CAPTURE_SLOT = 6;

    /// The scan bounds and step contribute directly. The synthesized probe
    /// can inherit those dependencies and introduces no further outer axis.
    @Override
    public int parameterSlot(int operand) {
        if (operand == VOLUME_SLOT) return 0;
        if (operand < FIRST_OFFSET_SLOT) return -1;
        final int offset = operand - FIRST_OFFSET_SLOT;
        return offset < ordinal() ? offset + 1 : offset + 2;
    }

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {
    }

    @Override
    public IrType initialType() {
        return IntegerType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var step = operandType(graph, types, id, STEP_SLOT);
        final var bottom = operandType(graph, types, id, BOTTOM_SLOT);
        final var top = operandType(graph, types, id, TOP_SLOT);
        if (!step.isConstant() || step.min() == 0 || !bottom.isDetermined() || !top.isDetermined()) {
            return IntegerType.TOP;
        }
        // An empty scan returns its destination, even when the start lies beyond it.
        return step.min() < 0
                ? IntegerType.range(bottom.min(), Math.max(bottom.max(), top.max()))
                : IntegerType.range(Math.min(bottom.min(), top.min()), top.max());
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        final TypeProvider types = canonicalizer.types();
        final var step = operandType(graph, types, id, STEP_SLOT);
        final var bottom = operandType(graph, types, id, BOTTOM_SLOT);
        final var top = operandType(graph, types, id, TOP_SLOT);
        if (!step.isConstant() || step.min() == 0 || !bottom.isDetermined() || !top.isDetermined()) return false;
        // At equality even a successful probe can only return the destination.
        if (top.max() > bottom.min()) return false;
        final int destination = IrNode.data(graph, id, step.min() < 0 ? BOTTOM_SLOT : TOP_SLOT);
        IrNode.transferDownstream(graph.getValue(), id, destination, canonicalizer);
        return true;
    }

    private static IntegerType operandType(IrGraph graph, TypeProvider types, int id, int slot) {
        return (IntegerType) TypeUtil.getValueType(types, IrNode.data(graph, id, slot));
    }

    @Override
    public boolean isEqual(IrNode that) {
        return that == this;
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    @Override
    public int getCost() {
        return 0;
    }
}
