package rdna.dual.client.mixin.sodium;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.textures.GpuSampler;
import net.caffeinemc.mods.sodium.client.gl.attribute.GlVertexAttributeBinding;
import net.caffeinemc.mods.sodium.client.gl.attribute.GlVertexFormat;
import net.caffeinemc.mods.sodium.client.gl.shader.GlProgram;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.Attribute;
import rdna.dual.client.RawMirror;

import java.util.ArrayList;

@Mixin(value = ShaderChunkRenderer.class, remap = false)
public class ShaderChunkRendererMixin {
	@Shadow @Final protected GlVertexFormat vertexFormat;

	@WrapOperation(method = "begin", at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/gl/shader/GlProgram;bind()V"))
	private void dualrdna$begin(GlProgram<?> program, Operation<Void> original, TerrainRenderPass pass, FogParameters fog, GpuSampler sampler) {
		original.call(program);
		int id = program.handle();
		if (RawMirror.needsProgram(id)) {
			ArrayList<Attribute> list = new ArrayList<>();
			int stride = 0;
			for (GlVertexAttributeBinding b : vertexFormat.getShaderBindings()) {
				list.add(new Attribute(Integer.toString(b.getIndex()), b.getCount(), b.getFormat(), b.isIntType() ? 2 : b.isNormalized() ? 1 : 0, b.getPointer()));
				stride = b.getStride();
			}
			RawMirror.program(id, list, stride);
		}
		RawMirror.begin(id, pass.getPipeline(), pass.getTarget());
	}

	@Inject(method = "end", at = @At("HEAD"))
	private void dualrdna$end(TerrainRenderPass pass, CallbackInfo ci) {
		RawMirror.end();
	}
}
