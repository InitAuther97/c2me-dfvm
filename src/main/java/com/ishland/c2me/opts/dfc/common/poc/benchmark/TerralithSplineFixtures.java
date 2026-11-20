package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.util.Identifier;
import net.minecraft.util.function.ToFloatFunction;
import net.minecraft.util.math.Spline;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;

/** Native 26.3 spline tables read from Terralith 2.6.5, preserving every inline endpoint. */
public final class TerralithSplineFixtures {

    private TerralithSplineFixtures() {
    }

    public static <I extends ToFloatFunction<?>> Spline<I> load(Path datapack, String root, Function<String, I> coordinates) {
        final boolean offset = switch (root) {
            case "offset" -> true;
            case "factor", "jaggedness" -> false;
            default -> throw new IllegalArgumentException("Unknown Terralith spline root: " + root);
        };
        final Identifier source = Identifier.of("minecraft:overworld/" + root);
        final Path path = datapack.resolve("data/minecraft/worldgen/density_function/overworld/" + root + ".json");
        if (!Files.isRegularFile(path)) throw new IllegalArgumentException("Missing Terralith spline fixture: " + path.toAbsolutePath());
        final JsonElement resource = TerralithDensityInputs.readResource(datapack, "density_function", source);
        // Exclude the outer cache/blending wrappers and offset bias from the timed spline.
        JsonObject body = resource.getAsJsonObject().getAsJsonObject("input").getAsJsonObject("second");
        if (offset) body = body.getAsJsonObject("right");
        if (!body.get("type").getAsString().equals("minecraft:spline")) {
            throw new IllegalArgumentException("Expected a spline in Terralith density function " + source);
        }
        final Codec<I> coordinateCodec = Codec.STRING.xmap(name -> coordinates.apply(Identifier.of(name).toString()), coordinate -> {
            throw new UnsupportedOperationException("Benchmark fixtures are decode-only");
        });
        return Spline.createCodec(coordinateCodec).parse(JsonOps.INSTANCE, body.get("spline"))
                .getOrThrow(error -> new IllegalArgumentException("Cannot decode Terralith spline " + source + ": " + error));
    }
}
