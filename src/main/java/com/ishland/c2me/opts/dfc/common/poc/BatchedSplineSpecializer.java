package com.ishland.c2me.opts.dfc.common.poc;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Compiles and caches Linux x86-64-v3 kernels outside the fill path. */
final class BatchedSplineSpecializer {

    private static final String HEADER = "batched_spline_kernel.h";
    private static final String TARGET = "x86-64-v3";
    // The generated source includes the full graph and scratch schedule. The target is fixed.
    private static final Map<String, MethodHandle> KERNELS = new ConcurrentHashMap<>();

    private BatchedSplineSpecializer() {
    }

    static MethodHandle compile(String source, Linker linker) {
        return KERNELS.computeIfAbsent(source, code -> compileKernel(code, linker));
    }

    private static MethodHandle compileKernel(String source, Linker linker) {
        try {
            final Path directory = Files.createTempDirectory("c2me-spline-kernel-");
            final Path header = directory.resolve(HEADER);
            final Path input = directory.resolve("kernel.c");
            final Path output = directory.resolve("kernel.so");
            final Path log = directory.resolve("clang.log");
            try {
                try (InputStream resource = BatchedSplineSpecializer.class.getResourceAsStream("/native/linux-x86_64/" + HEADER)) {
                    if (resource == null) throw new IOException("Missing native resource " + HEADER);
                    Files.copy(resource, header);
                }
                Files.writeString(input, source);
                final Process clang = new ProcessBuilder("clang", "--target=x86_64-linux-gnu", "-march=" + TARGET,
                        "-std=c17", "-O3", "-ffp-contract=off", "-fPIC", "-fvisibility=hidden", "-shared",
                        "-Wl,-z,defs", "-o", output.toString(), input.toString())
                        .redirectErrorStream(true).redirectOutput(log.toFile()).start();
                final int status;
                try {
                    status = clang.waitFor();
                } catch (InterruptedException cause) {
                    clang.destroyForcibly();
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while compiling the spline kernel", cause);
                }
                if (status != 0) {
                    throw new IllegalStateException("Clang failed to compile the spline kernel (" + status + ")\n"
                            + Files.readString(log));
                }

                final SymbolLookup library = SymbolLookup.libraryLookup(output, Arena.global());
                return linker.downcallHandle(library.findOrThrow("c2me_batched_spline_specialized"),
                        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            } finally {
                Files.deleteIfExists(log);
                Files.deleteIfExists(input);
                Files.deleteIfExists(header);
                Files.deleteIfExists(output);
                Files.deleteIfExists(directory);
            }
        } catch (IOException cause) {
            throw new UncheckedIOException("Could not compile native spline kernel with clang", cause);
        }
    }
}
