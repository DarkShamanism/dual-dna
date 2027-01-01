package rdna.dual.client.mixin;

import com.mojang.blaze3d.opengl.GlSampler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.Mirror;
import rdna.dual.client.Sharpen;

@Mixin(GlSampler.class)
public class GlSamplerMixin {
	@Inject(method = "close", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL33C;glDeleteSamplers(I)V", remap = false))
	private void dualrdna$close(CallbackInfo ci) {
		Sharpen.remove(((GlSampler) (Object) this).getId());
		Mirror.samplerDel(((GlSampler) (Object) this).getId());
	}
}
