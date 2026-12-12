package com.ishland.c2me.opts.dfc.common.ir.type.hir;

import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.TypeRegistry;

/// The singleton HIR type for packed launch geometry.
public final class VolumeType extends IrType {

    private static final byte TYPE = TypeRegistry.register(VolumeType.class);
    public static final VolumeType INSTANCE = new VolumeType();

    private VolumeType() {
        super(TYPE);
    }

    @Override
    protected IrType xmeet(IrType another) {
        return this;
    }

    @Override
    protected IrType dual() {
        return this;
    }

    @Override
    public boolean isDetermined() {
        return true;
    }

    @Override
    protected boolean isSubType(IrType another) {
        return this == another;
    }

    @Override
    protected int hash() {
        return TYPE;
    }

    @Override
    public IrType top() {
        return this;
    }
}
