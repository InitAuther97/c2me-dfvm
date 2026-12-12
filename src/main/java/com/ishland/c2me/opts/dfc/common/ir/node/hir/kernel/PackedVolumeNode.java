package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.node.hir.MarkerHIRNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.hir.VolumeType;

/// Packs nine uniform i32 value operands in origin, size, stride order,
/// with X, Y, Z within each triple.
public enum PackedVolumeNode implements MarkerHIRNode {

    PACK;

    public static final int COMPONENT_COUNT = 9;

    @Override
    public IrType initialType() {
        return VolumeType.INSTANCE;
    }
}
