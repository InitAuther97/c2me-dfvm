package com.ishland.c2me.opts.dfc.common.ir.stamp;

import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.flowsched.util.Assertions;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.IntFunction;

/// Metadata of a kernel implemented outside this graph: a foreign kernel has
/// only a {@link KernelNode}, no {@link KernelRootNode} or value DAG.
/// Calls into it are emitted as calls into the foreign target, a
/// native C function or a Java method.
///
/// `runtimeParameters` lists the types of the arguments supplied by each call.
/// The constants are compile-time arguments baked into the descriptor, such as
/// the packed lattice data and Y adjustment scale of a legacy Perlin kernel.
/// The foreign target receives the sources `[runtimeArguments...,
/// constants...]` arranged by `argumentPermutation`: `argumentPermutation[j]`
/// is the source feeding the foreign function's parameter `j`.
/// The type rule sees the original HIR slots, including the volume at slot 0.
public record ForeignKernelStamp(
        Kind kind,
        String target,
        List<IrType> runtimeParameters,
        List<Object> constants,
        int[] argumentPermutation,
        TypeRule typeRule
) {

    /// Use a shared rule or an immutable value object so equivalent stamps deduplicate.
    @FunctionalInterface
    public interface TypeRule {
        IrType compute(List<Object> constants, IntFunction<IrType> arguments);
    }

    public record FixedResult(IrType type) implements TypeRule {
        public FixedResult {
            Objects.requireNonNull(type, "type");
        }

        @Override
        public IrType compute(List<Object> constants, IntFunction<IrType> arguments) {
            return type;
        }
    }

    public ForeignKernelStamp {
        Objects.requireNonNull(typeRule, "typeRule");
        runtimeParameters = List.copyOf(runtimeParameters);
        constants = List.copyOf(constants);
        argumentPermutation = argumentPermutation.clone();
        final int sources = runtimeParameters.size() + constants.size();
        for (final int source : argumentPermutation) {
            Assertions.assertTrue(source >= 0 && source < sources,
                    "argument permutation entry " + source + " out of source range [0, " + sources + ")");
        }
    }

    /// A foreign kernel whose argument permutation is the identity.
    public ForeignKernelStamp(Kind kind, String target, List<IrType> runtimeParameters, List<Object> constants, TypeRule typeRule) {
        this(kind, target, runtimeParameters, constants,
                identity(runtimeParameters.size() + constants.size()), typeRule);
    }

    /// The descriptor uses the whole parameter domain. Calls may supply tighter ranges.
    public IrType returnType() {
        return computeType(runtimeParameters::get);
    }

    public IrType computeType(IntFunction<IrType> arguments) {
        return Objects.requireNonNull(typeRule.compute(constants, arguments), "foreign result type");
    }

    @Override
    public int[] argumentPermutation() {
        return argumentPermutation.clone();
    }

    record Template(
            Kind kind,
            List<IrType> runtimeParameters,
            int constants,
            int[] argumentPermutation
    ) {
        public Template(Kind kind, List<IrType> runtimeParameters, int constants) {
            this(kind, runtimeParameters, constants, identity(runtimeParameters.size() + constants));
        }

        public ForeignKernelStamp build(String target, List<Object> constants, TypeRule typeRule) {
            if (constants.size() != this.constants) {
                throw new IllegalArgumentException(target + " requires " + this.constants + " bound constants");
            }
            return new ForeignKernelStamp(kind, target, runtimeParameters, constants, argumentPermutation, typeRule);
        }
    }

    public ForeignKernelStamp withTarget(String target) {
        return new ForeignKernelStamp(
                kind,
                target,
                runtimeParameters,
                constants,
                argumentPermutation,
                typeRule
        );
    }

    private static int[] identity(int size) {
        final int[] permutation = new int[size];
        for (int i = 0; i < size; i++) {
            permutation[i] = i;
        }
        return permutation;
    }

    public enum Kind {
        /// A native function implemented in C.
        C_FUNCTION,
        /// A Java method.
        JAVA_METHOD
    }

    // The record-generated equals/hashCode compare the permutation array by
    // identity; compare it structurally so equivalent metadata deduplicates.
    @Override
    public boolean equals(Object o) {
        return o instanceof ForeignKernelStamp other
                && kind == other.kind
                && Objects.equals(target, other.target)
                && runtimeParameters.equals(other.runtimeParameters)
                && constants.equals(other.constants)
                && typeRule.equals(other.typeRule)
                && Arrays.equals(argumentPermutation, other.argumentPermutation);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, target, runtimeParameters, constants, typeRule) * 31
                + Arrays.hashCode(argumentPermutation);
    }
}
