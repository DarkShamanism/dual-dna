package rdna.dual.client.mixin;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlBuffer;
import com.mojang.blaze3d.opengl.GlConst;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.opengl.GlSampler;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.TextureFormat;
import java.nio.ByteBuffer;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import rdna.dual.client.Mirror;
import rdna.dual.client.Sharpen;

@Mixin(GlDevice.class)
public class GlDeviceMixin {
	@Inject(method = "<init>", at = @At("TAIL"))
	private void dualrdna$start(CallbackInfo ci) {
		Mirror.INSTANCE.start();
	}

	@Inject(method = "createTexture(Ljava/lang/String;ILcom/mojang/blaze3d/textures/TextureFormat;IIII)Lcom/mojang/blaze3d/textures/GpuTexture;", at = @At("RETURN"))
	private void dualrdna$texture(String label, int usage, TextureFormat format, int w, int h, int layers, int mips, CallbackInfoReturnable<GpuTexture> cir) {
		Mirror.texNew(((GlTexture) cir.getReturnValue()).glId(), usage, GlConst.toGlInternalId(format), w, h, mips);
	}

	@Inject(method = "createBuffer(Ljava/util/function/Supplier;IJ)Lcom/mojang/blaze3d/buffers/GpuBuffer;", at = @At("RETURN"))
	private void dualrdna$buffer(Supplier<String> label, int usage, long size, CallbackInfoReturnable<GpuBuffer> cir) {
		Mirror.bufNew(((GlBuffer) cir.getReturnValue()).handle, size, null);
	}

	@Inject(method = "createBuffer(Ljava/util/function/Supplier;ILjava/nio/ByteBuffer;)Lcom/mojang/blaze3d/buffers/GpuBuffer;", at = @At("RETURN"))
	private void dualrdna$bufferData(Supplier<String> label, int usage, ByteBuffer data, CallbackInfoReturnable<GpuBuffer> cir) {
		Mirror.bufNew(((GlBuffer) cir.getReturnValue()).handle, data.remaining(), data);
	}

	@Inject(method = "createSampler", at = @At("RETURN"))
	private void dualrdna$sampler(AddressMode u, AddressMode v, FilterMode min, FilterMode mag, int aniso, OptionalDouble maxLod, CallbackInfoReturnable<GpuSampler> cir) {
		int id = ((GlSampler) cir.getReturnValue()).getId();
		Mirror.samplerNew(id, GlConst.toGl(u), GlConst.toGl(v), min == FilterMode.LINEAR, mag == FilterMode.LINEAR, aniso, (float) maxLod.orElse(-1));
		Sharpen.add(id);
	}

	@Inject(method = "compilePipeline", at = @At("RETURN"))
	private void dualrdna$pipeline(RenderPipeline pipeline, ShaderSource source, CallbackInfoReturnable<GlRenderPipeline> cir) {
		if (cir.getReturnValue().isValid()) Mirror.pipeline(pipeline, source);
	}

	@Inject(method = "clearPipelineCache", at = @At("HEAD"))
	private void dualrdna$clear(CallbackInfo ci) {
		Mirror.pipelinesCleared();
	}
}
