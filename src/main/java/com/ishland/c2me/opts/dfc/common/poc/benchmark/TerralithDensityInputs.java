package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.RegistryOps;
import net.minecraft.registry.RegistryView;
import net.minecraft.registry.SimpleRegistry;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Interval;
import net.minecraft.util.math.noise.FractalNoiseParameters;
import net.minecraft.util.math.noise.NoiseSampler;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.util.math.random.CheckedRandom;
import net.minecraft.util.math.random.Random;
import net.minecraft.util.math.random.RandomSplitter;
import net.minecraft.util.math.random.Xoroshiro128PlusPlusRandom;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.DensityFunctionTypes;
import net.minecraft.world.gen.sampler.SampleBuffer;
import net.minecraft.world.gen.sampler.SamplerCache;
import net.minecraft.world.gen.sampler.SamplingContext;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Loads the actual coordinate functions outside benchmark timing in a Minecraft runtime. */
final class TerralithDensityInputs {

    private final Path datapack;
    private final Map<Identifier, JsonElement> functions = new HashMap<>();
    private final Set<Identifier> resolving = new HashSet<>();
    private final SimpleRegistry<FractalNoiseParameters> noises;
    private final Map<String, DensityFunction> decoded = new LinkedHashMap<>();
    private final SamplerCache samplers;

    TerralithDensityInputs(Path datapack, Collection<String> coordinateIds, long seed) {
        this.datapack = datapack;
        if (!Files.isRegularFile(datapack.resolve("pack.mcmeta"))) {
            throw new IllegalArgumentException("Expected an extracted Terralith 2.6.5 for Minecraft 26.3 datapack at " + datapack.toAbsolutePath());
        }
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
        noises = new SimpleRegistry<>(RegistryKeys.NOISE_PARAMETERS, Lifecycle.stable());
        final Map<String, JsonElement> inputs = new LinkedHashMap<>();
        for (String id : coordinateIds) inputs.put(id, resolveFunction(Identifier.of(id)));
        noises.freeze();
        final RegistryOps<JsonElement> ops = RegistryOps.of(JsonOps.INSTANCE, RegistryView.WrapperLookup.of(Stream.of(noises)));
        inputs.forEach((id, json) -> decoded.put(id, DensityFunctionTypes.CODEC.parse(ops, json)
                .getOrThrow(error -> new IllegalArgumentException("Cannot decode coordinate " + id + ": " + error))));

        // Match NoiseConfig's modern Overworld seeding, including each noise's registry ID.
        final RandomSplitter splitter = new Xoroshiro128PlusPlusRandom(seed).nextSplitter();
        final Map<RegistryKey<FractalNoiseParameters>, NoiseSampler> noiseSamplers = new HashMap<>();
        samplers = new SamplerCache(new DensityFunction.CompileContext() {
            @Override
            public NoiseSampler getNoiseSampler(RegistryEntry<FractalNoiseParameters> params) {
                final RegistryKey<FractalNoiseParameters> key = params.getKey().orElseThrow();
                return noiseSamplers.computeIfAbsent(key, ignored -> params.value().createSampler(splitter.split(key.getValue())));
            }

            @Override
            public Random getRandom(Identifier generatorId) {
                return splitter.split(generatorId);
            }

            @Override
            public Random getRandom() {
                return new CheckedRandom(seed);
            }
        });
    }

    Interval getRange(String coordinateId) {
        final DensityFunction function = decoded.get(coordinateId);
        if (function == null) throw new IllegalArgumentException("Unknown coordinate: " + coordinateId);
        return function.getRange();
    }

    void fill(String coordinateId, SamplingRegion region, float[] values) {
        if (values.length != region.getVolume()) throw new IllegalArgumentException("Coordinate array does not match volume");
        final DensityFunction function = decoded.get(coordinateId);
        if (function == null) throw new IllegalArgumentException("Unknown coordinate: " + coordinateId);
        final SampleBuffer buffer = SampleBuffer.withCount(values.length);
        samplers.getOrCompile(function).fill(SamplingContext.EMPTY, buffer, region);
        for (int i = 0; i < values.length; i++) {
            final float value = buffer.get(i);
            if (!Float.isFinite(value)) {
                throw new IllegalStateException("Nonfinite measured input: coordinate=" + coordinateId + ", index=" + i);
            }
            values[i] = value;
        }
    }

    private JsonElement resolveFunction(Identifier id) {
        final JsonElement existing = functions.get(id);
        if (existing != null) return existing;
        if (!resolving.add(id)) throw new IllegalArgumentException("Cyclic density function reference: " + id);
        try {
            final JsonElement result = inlineFunction(readResource(datapack, "density_function", id));
            functions.put(id, result);
            return result;
        } finally {
            resolving.remove(id);
        }
    }

    /** Resolve named operands; native 26.3 JSON is decoded without format conversion. */
    private JsonElement inlineFunction(JsonElement json) {
        if (json.isJsonPrimitive()) {
            return json.getAsJsonPrimitive().isString() ? resolveFunction(Identifier.of(json.getAsString())) : json;
        }
        final JsonObject result = json.getAsJsonObject().deepCopy();
        // Operands used by the selected splines' coordinate-function closure.
        for (String operand : new String[]{"input", "left", "right", "shift_x", "shift_y", "shift_z",
                "when_in_range", "when_out_of_range"}) {
            if (result.has(operand)) result.add(operand, inlineFunction(result.get(operand)));
        }
        if (result.has("noise")) loadNoise(Identifier.of(result.get("noise").getAsString()));
        return result;
    }

    private void loadNoise(Identifier id) {
        if (noises.containsId(id)) return;
        final JsonElement json = readResource(datapack, "noise", id);
        final FractalNoiseParameters parameters = FractalNoiseParameters.CODEC.parse(JsonOps.INSTANCE, json)
                .getOrThrow(error -> new IllegalArgumentException("Cannot decode noise " + id + ": " + error));
        Registry.register(noises, id, parameters);
    }

    static JsonElement readResource(Path datapack, String kind, Identifier id) {
        final String resource = "data/" + id.getNamespace() + "/worldgen/" + kind + "/" + id.getPath() + ".json";
        try {
            // Terralith 2.6.5 for 26.3 has no overlays; pack resources override vanilla.
            final Path path = datapack.resolve(resource);
            if (Files.isRegularFile(path)) {
                try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    return JsonParser.parseReader(reader);
                }
            }
            try (InputStream input = TerralithDensityInputs.class.getClassLoader().getResourceAsStream(resource)) {
                if (input == null) throw new IllegalArgumentException("Missing density input resource: " + resource);
                try (Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                    return JsonParser.parseReader(reader);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read density input resource: " + resource, e);
        }
    }

}
