package com.ishland.c2me.opts.dfc.common.ir.stamp;

import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.flowsched.util.Assertions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/// Metadata of a kernel implemented outside this graph: a foreign kernel has
/// only a {@link KernelNode}, no {@link KernelRootNode} or value DAG.
/// Calls into it are emitted as calls into the foreign target, a
/// native C function or a Java method.
///
/// `runtimeParameters` lists the types of the arguments supplied by each call.
/// The constants are compile-time arguments baked into the descriptor, such as
/// the xzScale, yScale and noise parameter table of a noise kernel.
/// The foreign target receives the sources `[runtimeArguments...,
/// constants...]` arranged by `argumentPermutation`: `argumentPermutation[j]`
/// is the source feeding the foreign function's parameter `j`.
public record ForeignKernelStamp(
        Kind kind,
        String target,
        List<IrType> runtimeParameters,
        List<Object> constants,
        int[] argumentPermutation
) {

    public ForeignKernelStamp {
        runtimeParameters = List.copyOf(runtimeParameters);
        // A Java target may receive null as a constant argument.
        constants = List.copyOf(constants);
        argumentPermutation = argumentPermutation.clone();
        final int sources = runtimeParameters.size() + constants.size();
        for (final int source : argumentPermutation) {
            Assertions.assertTrue(source >= 0 && source < sources,
                    "argument permutation entry " + source + " out of source range [0, " + sources + ")");
        }
    }

    /// A foreign kernel whose argument permutation is the identity.
    public ForeignKernelStamp(Kind kind, String target, List<IrType> runtimeParameters, List<Object> constants) {
        this(kind, target, runtimeParameters, constants,
                identity(runtimeParameters.size() + constants.size()));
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

        public ForeignKernelStamp build(String target, List<Object> constants) {
            return new ForeignKernelStamp(kind, target, runtimeParameters, constants, argumentPermutation);
        }
    }

    public ForeignKernelStamp withTarget(String target) {
        return new ForeignKernelStamp(
                kind,
                target,
                runtimeParameters,
                constants,
                argumentPermutation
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
        return o instanceof ForeignKernelStamp(
                Kind kind1,
                String target1,
                List<IrType> parameters,
                List<Object> constants1,
                int[] permutation)
                && Objects.equals(kind, kind1)
                && Objects.equals(target, target1)
                && Objects.equals(runtimeParameters, parameters)
                && Objects.equals(constants, constants1)
                && Arrays.equals(argumentPermutation, permutation);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, target, runtimeParameters, constants) * 31
                + Arrays.hashCode(argumentPermutation);
    }
}
