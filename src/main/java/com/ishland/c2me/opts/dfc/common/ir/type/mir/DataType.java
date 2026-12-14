package com.ishland.c2me.opts.dfc.common.ir.type.mir;

import com.ishland.c2me.opts.dfc.common.ir.type.IrType;

public abstract class DataType extends IrType {
    protected DataType(byte type) {
        super(type);
    }

    /// Returns whether the type describes a single constant value.
    public abstract boolean isConstant();
}
