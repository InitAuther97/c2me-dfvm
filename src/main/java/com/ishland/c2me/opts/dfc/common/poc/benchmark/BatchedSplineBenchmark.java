package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import com.ishland.c2me.opts.dfc.common.poc.BatchedSpline;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.function.ToFloatFunction;
import net.minecraft.util.math.Interval;
import net.minecraft.util.math.Spline;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.sampler.SampleBuffer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Consumer;

/** In-process spline comparison; each invocation fills one complete prefilled region. */
public final class BatchedSplineBenchmark {

    private static final Logger LOGGER = LogManager.getLogger(BatchedSplineBenchmark.class);

    private BatchedSplineBenchmark() {
    }

    /** Run the configured fixtures using the loaded Overworld. */
    public static void runConfigured(ServerWorld world) {
        final Suite suite = selectSuite(world);
        if (suite == null) return;

        final String prefix = BenchmarkRunner.PROPERTY_PREFIX;
        final BenchmarkRunner.Config config = BenchmarkRunner.Config.fromSystemProperties();
        final long originSeed = Long.parseLong(System.getProperty(prefix + "seed", "42"));
        final String roots = System.getProperty(prefix + "roots", suite.defaultRoots);
        LOGGER.info("Running {} spline benchmarks: {}", suite.packName, roots);
        for (String root : roots.split(",", -1)) run(world, suite, root.strip(), originSeed, config);
    }

    public static List<BenchmarkRunner.Result> run(ServerWorld world, String root, long originSeed, BenchmarkRunner.Config config) {
        final Suite suite = selectSuite(world);
        if (suite == null) {
            throw new IllegalStateException("The spline benchmark requires exactly one of Terralith and JJThunder to the Max");
        }
        return run(world, suite, root, originSeed, config);
    }

    private static Suite selectSuite(ServerWorld world) {
        final Registry<DensityFunction> functions = world.getRegistryManager().getOrThrow(RegistryKeys.DENSITY_FUNCTION);
        final boolean terralith = TerralithSplineFixtures.isLoaded(functions);
        final boolean jjThunder = JJThunderSplineFixtures.isLoaded(functions);
        if (terralith && jjThunder) {
            LOGGER.warn("Skipping spline benchmarks because Terralith and JJThunder to the Max are both enabled");
            return null;
        }
        if (terralith) return Suite.TERRALITH;
        if (jjThunder) return Suite.JJTHUNDER;
        LOGGER.info("Skipping spline benchmarks. Enable Terralith or JJThunder to the Max in the benchmark world.");
        return null;
    }

    private static synchronized List<BenchmarkRunner.Result> run(ServerWorld world, Suite suite, String root, long originSeed,
                                                                 BenchmarkRunner.Config config) {
        LOGGER.info("Spline root={}, world seed={}, origin seed={}", root, world.getSeed(), originSeed);
        final boolean specialize = Boolean.getBoolean(BenchmarkRunner.PROPERTY_PREFIX + "specialize");
        final String variant = specialize ? "specialized" : "batched";
        Path dir = Path.of(".", "report", root);
        final List<BenchmarkRunner.Result> results = BenchmarkRunner.run(config.withDir(dir), () -> {
            final Workload workload = new Workload(world, suite, root, originSeed);
            workload.setup(specialize);
            LOGGER.info("Prefilled region: {}", workload.region);
            return List.of(
                    new BenchmarkRunner.Benchmark<>("vanilla", new SplineOperation(workload::fillVanilla, workload.output)),
                    new BenchmarkRunner.Benchmark<>(variant, new SplineOperation(workload::fillBatched, workload.output)));
        }, LOGGER);
        LOGGER.info("{}: vanilla/{} time ratio {}", root, variant,
                results.getFirst().nanosPerOperation() / results.get(1).nanosPerOperation());
        return results;
    }

    private enum Suite {
        TERRALITH("Terralith", "offset,factor,jaggedness," + TerralithSplineFixtures.FINAL_DENSITY),
        JJTHUNDER("JJThunder to the Max", JJThunderSplineFixtures.UNFIXED_OLD + "," + JJThunderSplineFixtures.CAVE_SMALL);

        private final String packName;
        private final String defaultRoots;

        Suite(String packName, String defaultRoots) {
            this.packName = packName;
            this.defaultRoots = defaultRoots;
        }
    }

    private record SplineOperation(Runnable fill, SampleBuffer output) implements BenchmarkRunner.Operation<float[]> {
        @Override
        public void run() {
            fill.run();
        }

        @Override
        public float[] captureReference() {
            run();
            final float[] reference = new float[output.count()];
            for (int i = 0; i < reference.length; i++) {
                reference[i] = output.get(i);
            }
            return reference;
        }

        @Override
        public void verify(float[] reference) {
            if (output.count() != reference.length) {
                throw new IllegalStateException("Expected " + reference.length + " samples, got " + output.count());
            }
            // The variants share the output buffer. Seed each position with a value that would fail verification.
            for (int i = 0; i < reference.length; i++) {
                output.set(i, Float.isNaN(reference[i]) ? 0.0F : Float.NaN);
            }
            run();
            for (int i = 0; i < reference.length; i++) {
                final float actual = output.get(i);
                if (Float.floatToIntBits(actual) != Float.floatToIntBits(reference[i])) {
                    throw new IllegalStateException("Sample " + i + ": expected " + reference[i] + ", got " + actual);
                }
            }
        }
    }

    private static final class Workload {
        private final ServerWorld world;
        private final Suite suite;
        private final String root;
        private final long originSeed;
        private SamplingRegion region;
        private SampleBuffer output;
        private ToFloatFunction<BatchInput> evaluator;
        private Runnable batchedFill;
        private final BatchInput input = new BatchInput();

        private Workload(ServerWorld world, Suite suite, String root, long originSeed) {
            this.world = world;
            this.suite = suite;
            this.root = root;
            this.originSeed = originSeed;
        }

        private void setup(boolean specialize) {
            final SplittableRandom random = new SplittableRandom(originSeed);
            final int originX = random.nextInt(-7_499_996, 7_499_997) * 4;
            final int originZ = random.nextInt(-7_499_996, 7_499_997) * 4;
            final var registries = world.getRegistryManager();
            final var source = switch (suite) {
                case TERRALITH -> TerralithSplineFixtures.load(registries, root);
                case JJTHUNDER -> JJThunderSplineFixtures.load(registries, root);
            };
            region = switch (suite) {
                case TERRALITH -> TerralithSplineFixtures.samplingRegion(root, originX, originZ);
                case JJTHUNDER -> JJThunderSplineFixtures.samplingRegion(world, originX, originZ);
            };
            output = SampleBuffer.withCount(region.getVolume());
            final SplineDensityInputs densityInputs = new SplineDensityInputs(world.getChunkManager().getNoiseConfig());
            final Map<DensityFunction, Coordinate> coordinates = new HashMap<>();
            final Spline<Coordinate> spline = source
                    .mapLocation(wrapper -> coordinates.computeIfAbsent(wrapper.function(), function ->
                            new Coordinate(function.getRange(), densityInputs.sample(function, region))));
            evaluator = Spline.toFunction(spline);
            final ArrayList<float[]> compiledInputs = new ArrayList<>();
            final Consumer<Coordinate> collectInput = coordinate -> compiledInputs.add(coordinate.values);
            final BatchedSpline batched = specialize ? BatchedSpline.specialized(spline, collectInput)
                    : new BatchedSpline(spline, collectInput);
            batchedFill = batched.prepareFill(output, compiledInputs.toArray(float[][]::new));

        }

        private void fillVanilla() {
            // Minecraft's recursive evaluator, with each coordinate bound to a prefilled array.
            for (int i = 0; i < output.count(); i++) {
                input.index = i;
                output.set(i, evaluator.apply(input));
            }
        }

        private void fillBatched() {
            batchedFill.run();
        }
    }

    private static final class Coordinate implements ToFloatFunction<BatchInput> {
        private final float[] values;
        private final Interval range;

        private Coordinate(Interval range, float[] values) {
            this.range = range;
            this.values = values;
        }

        @Override
        public float apply(BatchInput input) {
            return values[input.index];
        }

        @Override
        public Interval getRange() {
            return range;
        }

    }

    private static final class BatchInput {
        private int index;
    }
}
