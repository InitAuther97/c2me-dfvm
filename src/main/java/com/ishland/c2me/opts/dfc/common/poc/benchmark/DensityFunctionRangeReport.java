package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import com.ishland.c2me.opts.dfc.common.ir.AstToIR;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.hir.HIRCanonicalizationPhase;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

final class DensityFunctionRangeReport {

    static final String PROPERTY = "c2me.dfc.range.densityFunction";
    private static final Logger LOGGER = LogManager.getLogger(DensityFunctionRangeReport.class);

    private DensityFunctionRangeReport() {
    }

    static void log(ServerWorld world, String names) {
        final var compileContext = world.getChunkManager().getNoiseConfig().cache.context;
        for (String name : names.split(",", -1)) {
            logRange(world, name.strip(), compileContext);
        }
    }

    private static void logRange(ServerWorld world, String name, DensityFunction.CompileContext compileContext) {
        final Identifier id = Identifier.tryParse(name);
        if (name.isBlank() || id == null) {
            LOGGER.warn("Invalid density function identifier '{}' in {}", name, PROPERTY);
            return;
        }
        final DensityFunction function = world.getRegistryManager().getOrThrow(RegistryKeys.DENSITY_FUNCTION).get(id);
        if (function == null) {
            LOGGER.warn("Density function {} is missing from the loaded Overworld registry", id);
            return;
        }

        try {
            LOGGER.info("Overworld density function {} Vanilla range {}", id, function.getRange());
        } catch (RuntimeException | AssertionError e) {
            LOGGER.warn("Failed to read Vanilla range of Overworld density function " + id, e);
        }
        try {
            final IrType type = inferType(function, compileContext);
            if (type instanceof FloatType range && range.isDetermined()) {
                LOGGER.info("Overworld density function {} HIR range [{}, {}]", id, range.min(), range.max());
            } else {
                LOGGER.info("Overworld density function {} HIR range undetermined", id);
            }
        } catch (UnsupportedOperationException e) {
            LOGGER.info("Overworld density function {} HIR range unavailable ({})", id, e.getMessage());
        } catch (RuntimeException | AssertionError e) {
            LOGGER.warn("Failed to infer HIR range of Overworld density function " + id, e);
        }
    }

    private static IrType inferType(DensityFunction function, DensityFunction.CompileContext compileContext) {
        final var context = AstToIR.lower(function, compileContext);
        final var graph = context.getIrGraph();

        final var canonicalizer = new Canonicalizer(context);
        for (int id = 0; id < graph.nodes().size(); id++) {
            canonicalizer.addToWorkQueue(id);
        }
        canonicalizer.run();
        new HIRCanonicalizationPhase(context).run();

        for (int root : graph.getControl().getUsages(context.getProgramStart())) {
            if (graph.getNode(root) instanceof KernelRootNode) {
                return TypeUtil.getValueType(graph, IrNode.memory(graph, root, 0));
            }
        }
        throw new IllegalStateException("Missing root kernel for density function");
    }
}
