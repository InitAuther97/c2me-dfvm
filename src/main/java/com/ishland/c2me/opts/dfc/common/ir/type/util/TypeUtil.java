package com.ishland.c2me.opts.dfc.common.ir.type.util;

import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.type.FormalType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.MemoryValueType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.MemoryType;

public final class TypeUtil {

    private TypeUtil() {
    }

    /// Read a stored type and extract its value component, if compound.
    public static IrType getValueType(TypeProvider types, int id) {
        return getValueType(types.getType(id));
    }

    /// Extract the value component of a type, if compound.
    public static IrType getValueType(IrType type) {
        return type instanceof MemoryValueType mv ? mv.getValueType() : type;
    }

    /// Returns whether two determined floating-point intervals are strictly ordered.
    public static boolean isStrictlyBelow(IrType lower, IrType higher) {
        if (!lower.isDetermined() || !higher.isDetermined()) return false;
        return switch (lower) {
            case FloatType lo when higher instanceof FloatType hi -> lo.max() < hi.min();
            case DoubleType lo when higher instanceof DoubleType hi -> lo.max() < hi.min();
            default -> false;
        };
    }

    /// Project the memory result, including the memory lattice bounds for unresolved inputs.
    public static MemoryType getMemoryType(TypeProvider types, int id) {
        final var type = types.getType(id);
        if (type == FormalType.TOP) return MemoryType.TOP;
        if (type == FormalType.BOT) return MemoryType.BOT;
        return type instanceof MemoryValueType mv ? mv.getMemoryType() : (MemoryType) type;
    }
}
