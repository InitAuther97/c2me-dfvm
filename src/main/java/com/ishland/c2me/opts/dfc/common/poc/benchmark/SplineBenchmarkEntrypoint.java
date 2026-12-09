package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Run on the server thread after the Overworld and its datapacks are loaded. */
public final class SplineBenchmarkEntrypoint implements ModInitializer {

    @Override
    public void onInitialize() {
        final String densityFunctions = System.getProperty(DensityFunctionRangeReport.PROPERTY);
        if (densityFunctions != null) {
            ServerLifecycleEvents.SERVER_STARTED.register(server ->
                    DensityFunctionRangeReport.log(server.getOverworld(), densityFunctions));
            return;
        }
        ServerLifecycleEvents.SERVER_STARTED.register(server -> CompletableFuture
                .delayedExecutor(1000, TimeUnit.MILLISECONDS, server)
                .execute(() -> BatchedSplineBenchmark.runConfigured(server.getOverworld())));
        ServerLifecycleEvents.SERVER_STOPPING.register(BatchedSplineBenchmark::stopContinuous);
    }
}
