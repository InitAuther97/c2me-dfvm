package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.HIRNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Finds the first coordinate in a strided scan for which the predicate kernel
/// at memory operand 0 returns true.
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
public enum FindFirstNode implements HIRNode {

    SCAN_X, SCAN_Y, SCAN_Z;

    public static final int VOLUME_SLOT = 0;
    public static final int STEP_SLOT = 1;
    public static final int BOTTOM_SLOT = 2;
    public static final int TOP_SLOT = 3;
    public static final int FIRST_OFFSET_SLOT = 4;
    public static final int FIRST_CAPTURE_SLOT = 6;

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {
    }

    @Override
    public IrType initialType() {
        return IntegerType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, GraphContext ctx) {
        final var bottom = (IntegerType) TypeUtil.getValueType(graph, IrNode.data(graph, id, BOTTOM_SLOT));
        final var top = (IntegerType) TypeUtil.getValueType(graph, IrNode.data(graph, id, TOP_SLOT));
        if (!bottom.isDetermined() || !top.isDetermined()) {
            return null;
        }
        return IntegerType.range(Math.min(bottom.min(), top.min()), Math.max(bottom.max(), top.max()));
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        return false;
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
