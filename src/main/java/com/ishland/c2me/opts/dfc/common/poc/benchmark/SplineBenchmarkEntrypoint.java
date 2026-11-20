package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Run explicitly during Fabric initialization, before normal gameplay starts. */
public final class SplineBenchmarkEntrypoint implements ModInitializer {

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(executor -> CompletableFuture
                .delayedExecutor(1000, TimeUnit.MILLISECONDS, executor)
                .execute(() -> BatchedSplineBenchmark.main(new String[0])));
    }
}
