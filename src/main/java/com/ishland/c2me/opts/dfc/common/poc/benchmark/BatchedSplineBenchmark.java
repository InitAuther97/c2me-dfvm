package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import com.ishland.c2me.opts.dfc.common.poc.BatchedSpline;
import net.minecraft.util.function.ToFloatFunction;
import net.minecraft.util.math.Interval;
import net.minecraft.util.math.Spline;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.sampler.SampleBuffer;
import net.minecraft.world.gen.sampler.Sampler;
import net.minecraft.world.gen.sampler.SamplingContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/** In-process spline comparison; each invocation fills one complete prefilled region. */
public final class BatchedSplineBenchmark {

    private static final Logger LOGGER = LogManager.getLogger(BatchedSplineBenchmark.class);

    private BatchedSplineBenchmark() {
    }

    /** Call from an initialized Minecraft environment, or enable the Fabric benchmark entry point. */
    public static void main(String[] args) {
        if (args.length != 0) throw new IllegalArgumentException("Configure the benchmark through c2me.dfc.benchmark.* system properties");
        final String prefix = BenchmarkRunner.PROPERTY_PREFIX;
        final BenchmarkRunner.Config config = BenchmarkRunner.Config.fromSystemProperties();
        final long seed = Long.parseLong(System.getProperty(prefix + "seed", "42"));
        final Path datapack = Path.of(System.getProperty(prefix + "datapack", "../Terralith_v2.6.5+26.3"));
        final String[] roots = System.getProperty(prefix + "roots", "offset,factor,jaggedness").split(",", -1);
        for (String root : roots) run(root.strip(), seed, datapack, config);
    }

    public static List<BenchmarkRunner.Result> run(String root, long seed, Path datapack, BenchmarkRunner.Config config) {
        LOGGER.info("Spline root={}, seed={}, datapack={}", root, seed, datapack.toAbsolutePath());
        Path dir = Path.of(".", "report", root);
        final List<BenchmarkRunner.Result> results = BenchmarkRunner.run(config.withDir(dir), () -> {
            final Workload workload = new Workload(root, seed, datapack);
            workload.setup();
            LOGGER.info("Prefilled region: {}", workload.region);
            return List.of(
                    new BenchmarkRunner.Benchmark<>("vanilla_alloc", new SplineOperation(workload::fillVanilla, workload.output)),
                    new BenchmarkRunner.Benchmark<>("batched_alloc", new SplineOperation(workload::fillBatched, workload.output)));
        }, LOGGER);
        LOGGER.info("{}: vanilla/batched time ratio {}", root,
                results.getFirst().nanosPerOperation() / results.get(1).nanosPerOperation());
        return results;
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
        private final String root;
        private final long seed;
        private final Path datapack;
        private SamplingRegion region;
        private SampleBuffer output;
        private ToFloatFunction<BatchInput> evaluator;
        private BatchedSpline batched;
        private BatchedSpline.Workspace workspace;
        private float[][] batchedInputs;
        private final BatchInput input = new BatchInput();

        private Workload(String root, long seed, Path datapack) {
            this.root = root;
            this.seed = seed;
            this.datapack = datapack;
        }

        private void setup() {
            final SplittableRandom random = new SplittableRandom(seed);
            final int originX = random.nextInt(-7_499_996, 7_499_997) * 4;
            final int originZ = random.nextInt(-7_499_996, 7_499_997) * 4;
            region = new SamplingRegion(5, 49, 5, originX, -64, originZ, 4, 8, 4);
            output = SampleBuffer.withCount(region.getVolume());
            final Map<String, Coordinate> byName = new LinkedHashMap<>();
            final java.util.function.Function<String, Coordinate> coordinateFactory = name ->
                    byName.computeIfAbsent(name, key -> new Coordinate(key, region));
            final Spline<Coordinate> spline = TerralithSplineFixtures.load(datapack, root, coordinateFactory);
            // Publish the actual DF bounds before either evaluator compiles its coordinate ranges.
            // Fill once; every warmup and measurement reuses these arrays.
            final TerralithDensityInputs densityInputs = new TerralithDensityInputs(datapack, byName.keySet(), seed);
            for (Coordinate coordinate : byName.values()) {
                coordinate.range = densityInputs.getRange(coordinate.name);
                densityInputs.fill(coordinate.name, region, coordinate.values);
            }
            evaluator = Spline.toFunction(spline);
            final ArrayList<float[]> compiledInputs = new ArrayList<>();
            batched = new BatchedSpline(spline, coordinate -> {
                compiledInputs.add(coordinate.values);
                return coordinate;
            }); // 64 per batch
            workspace = batched.createWorkspace();
            batchedInputs = compiledInputs.toArray(float[][]::new);

        }

        private void fillVanilla() {
            // Minecraft's recursive evaluator, with each coordinate bound to a prefilled array.
            for (int i = 0; i < output.count(); i++) {
                input.index = i;
                output.set(i, evaluator.apply(input));
            }
        }

        private void fillBatched() {
            batched.fillPrefilled(output, batchedInputs, workspace);
        }
    }

    private static final class Coordinate implements ToFloatFunction<BatchInput>, Sampler {
        private final String name;
        private final SamplingRegion region;
        private final float[] values;
        private Interval range = Interval.UNBOUNDED;

        private Coordinate(String name, SamplingRegion region) {
            this.name = name;
            this.region = region;
            values = new float[region.getVolume()];
        }

        @Override
        public float apply(BatchInput input) {
            return values[input.index];
        }

        @Override
        public Interval getRange() {
            return range;
        }

        @Override
        public void fill(SamplingContext context, SampleBuffer output, SamplingRegion region) {
            throw new UnsupportedOperationException("Benchmark coordinate arrays must be prefilled before evaluation");
        }

        @Override
        public float sample(SamplingContext context, int x, int y, int z) {
            return values[region.getIndexFromBlockCoords(x, y, z)];
        }
    }

    private static final class BatchInput {
        private int index;
    }
}
