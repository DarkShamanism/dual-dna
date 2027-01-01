package rdna.dual.client.mixin.sodium;

import com.mojang.blaze3d.opengl.GlSampler;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderTextureSlot;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.DefaultShaderInterface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.RawMirror;

@Mixin(value = DefaultShaderInterface.class, remap = false)
public class DefaultShaderInterfaceMixin {
	@Inject(method = "bindTexture", at = @At("HEAD"))
	private void dualrdna$texture(ChunkShaderTextureSlot slot, GpuTextureView view, GpuSampler sampler, CallbackInfo ci) {
		RawMirror.texture(slot.ordinal(), ((GlTexture) view.texture()).glId(), view.baseMipLevel(), view.mipLevels(), ((GlSampler) sampler).getId());
	}
}
