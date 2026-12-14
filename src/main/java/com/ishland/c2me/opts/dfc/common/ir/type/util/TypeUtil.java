package com.ishland.c2me.opts.dfc.common.ir.type.util;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.DoubleConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.FPConvertNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.MemoryValueType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.MemoryType;

public final class TypeUtil {

    private TypeUtil() {
    }

    /// Read a stored type and extract its value component, if compound.
    public static IrType getValueType(IrGraph graph, int id) {
        return getValueType(graph.getType(id));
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

    /// Recognizes producers that exclude NaN from the value they produce.
    public static boolean isKnownNonNaN(IrGraph graph, int id) {
        return switch (graph.getNode(id)) {
            case FloatConstantNode(float value) -> !Float.isNaN(value);
            case DoubleConstantNode(double value) -> !Double.isNaN(value);
            case FPConvertNode.I2F, FPConvertNode.I2D -> true;
            default -> false;
        };
    }

    /// Read a stored type and extract its memory component, preserving marker types.
    public static MemoryType getMemoryType(IrGraph graph, int id) {
        final var type = graph.getType(id);
        return type instanceof MemoryValueType mv ? mv.getMemoryType() : (MemoryType) type;
    }
}
