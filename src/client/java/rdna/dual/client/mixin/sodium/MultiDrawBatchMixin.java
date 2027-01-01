package rdna.dual.client.mixin.sodium;

import net.caffeinemc.mods.sodium.client.gl.device.MultiDrawBatch;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.sodium.SectionTags;

@Mixin(value = MultiDrawBatch.class, remap = false)
public class MultiDrawBatchMixin implements SectionTags {
	@Unique private byte[] dualrdna$sections;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void dualrdna$init(int capacity, CallbackInfo ci) {
		dualrdna$sections = new byte[capacity];
	}

	@Override public byte[] dualrdna$sections() { return dualrdna$sections; }
}
