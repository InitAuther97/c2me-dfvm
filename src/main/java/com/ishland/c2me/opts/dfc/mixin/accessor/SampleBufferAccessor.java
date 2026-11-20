package com.ishland.c2me.opts.dfc.mixin.accessor;

import net.minecraft.world.gen.sampler.SampleBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SampleBuffer.class)
public interface SampleBufferAccessor {

    @Accessor("elems")
    float[] c2me$dfc$getElements();
}
