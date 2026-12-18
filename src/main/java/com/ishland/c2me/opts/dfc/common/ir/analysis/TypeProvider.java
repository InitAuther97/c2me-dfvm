package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.type.IrType;

/// Read the complete type of a graph position, including both results of a load.
/// Use TypeUtil to project the component consumed by an operand.
@FunctionalInterface
public interface TypeProvider {
    IrType getType(int id);
}
