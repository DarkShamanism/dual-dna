package rdna.dual.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlBuffer;
import com.mojang.blaze3d.opengl.GlCommandEncoder;
import com.mojang.blaze3d.opengl.GlRenderPass;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import rdna.dual.client.Cull;
import rdna.dual.client.Mirror;

@Mixin(GlCommandEncoder.class)
public class GlCommandEncoderMixin {
	private static final String STATE = "Lcom/mojang/blaze3d/opengl/GlStateManager;";

	@Inject(method = "createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/blaze3d/textures/GpuTextureView;Ljava/util/OptionalInt;Lcom/mojang/blaze3d/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/blaze3d/systems/RenderPass;", at = @At("RETURN"))
	private void dualrdna$pass(Supplier<String> label, GpuTextureView color, OptionalInt clear, GpuTextureView depth, OptionalDouble clearDepth, CallbackInfoReturnable<RenderPass> cir) {
		Mirror.pass(color, clear.isPresent() ? clear.getAsInt() : null, depth, clearDepth.isPresent() ? clearDepth.getAsDouble() : null);
	}

	@Inject(method = "finishRenderPass", at = @At("HEAD"))
	private void dualrdna$passEnd(CallbackInfo ci) {
		Mirror.passEnd();
	}

	@Inject(method = "clearColorTexture", at = @At("RETURN"))
	private void dualrdna$clearColor(GpuTexture color, int argb, CallbackInfo ci) {
		Mirror.clear(color, argb, null, 1, 0, 0, 0, 0);
	}

	@Inject(method = "clearColorAndDepthTextures(Lcom/mojang/blaze3d/textures/GpuTexture;ILcom/mojang/blaze3d/textures/GpuTexture;D)V", at = @At("RETURN"))
	private void dualrdna$clearBoth(GpuTexture color, int argb, GpuTexture depth, double d, CallbackInfo ci) {
		Mirror.clear(color, argb, depth, d, 0, 0, 0, 0);
	}

	@Inject(method = "clearColorAndDepthTextures(Lcom/mojang/blaze3d/textures/GpuTexture;ILcom/mojang/blaze3d/textures/GpuTexture;DIIII)V", at = @At("RETURN"))
	private void dualrdna$clearRegion(GpuTexture color, int argb, GpuTexture depth, double d, int x, int y, int w, int h, CallbackInfo ci) {
		Mirror.clear(color, argb, depth, d, x, y, w, h);
	}

	@Inject(method = "clearDepthTexture", at = @At("RETURN"))
	private void dualrdna$clearDepth(GpuTexture depth, double d, CallbackInfo ci) {
		Mirror.clear(null, 0, depth, d, 0, 0, 0, 0);
	}

	@Inject(method = "writeToBuffer", at = @At("RETURN"))
	private void dualrdna$writeBuffer(GpuBufferSlice slice, ByteBuffer data, CallbackInfo ci) {
		Mirror.bufWrite(((GlBuffer) slice.buffer()).handle, slice.offset(), data);
	}

	@Inject(method = "mapBuffer(Lcom/mojang/blaze3d/buffers/GpuBufferSlice;ZZ)Lcom/mojang/blaze3d/buffers/GpuBuffer$MappedView;", at = @At("RETURN"), cancellable = true)
	private void dualrdna$map(GpuBufferSlice slice, boolean read, boolean write, CallbackInfoReturnable<GpuBuffer.MappedView> cir) {
		if (write && !read) cir.setReturnValue(Mirror.wrapView(cir.getReturnValue(), slice));
	}

	@Inject(method = "copyToBuffer", at = @At("RETURN"))
	private void dualrdna$copyBuffer(GpuBufferSlice from, GpuBufferSlice to, CallbackInfo ci) {
		Mirror.bufCopy(((GlBuffer) from.buffer()).handle, ((GlBuffer) to.buffer()).handle, from.offset(), to.offset(), from.length());
	}

	@Inject(method = "writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIIIIIII)V", at = @At("RETURN"))
	private void dualrdna$writeImage(GpuTexture texture, NativeImage image, int level, int layer, int x, int y, int w, int h, int sx, int sy, CallbackInfo ci) {
		int c = image.format().components();
		int stride = image.getWidth() * c;
		Mirror.texWrite(((GlTexture) texture).glId(), layer, level, x, y, w, h, image.format(), image.getPointer() + (long) sy * stride + (long) sx * c, stride);
	}

	@Inject(method = "writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Ljava/nio/ByteBuffer;Lcom/mojang/blaze3d/platform/NativeImage$Format;IIIIII)V", at = @At("RETURN"))
	private void dualrdna$writeBytes(GpuTexture texture, ByteBuffer data, NativeImage.Format format, int level, int layer, int x, int y, int w, int h, CallbackInfo ci) {
		Mirror.texWrite(((GlTexture) texture).glId(), layer, level, x, y, w, h, format, MemoryUtil.memAddress(data), w * format.components());
	}

	@Inject(method = "copyTextureToTexture", at = @At("RETURN"))
	private void dualrdna$copyTexture(GpuTexture from, GpuTexture to, int level, int dx, int dy, int sx, int sy, int w, int h, CallbackInfo ci) {
		Mirror.texCopy(((GlTexture) from).glId(), ((GlTexture) to).glId(), from.getFormat().hasDepthAspect(), dx, dy, sx, sy, w, h);
	}

	@Inject(method = "trySetup", at = @At(value = "INVOKE", target = "Ljava/util/Set;clear()V"))
	private void dualrdna$setup(GlRenderPass pass, Collection<String> dynamic, CallbackInfoReturnable<Boolean> cir) {
		Mirror.setup(pass);
	}

	@Inject(method = "drawFromBuffers", at = @At("HEAD"), cancellable = true)
	private void dualrdna$draw(GlRenderPass pass, int base, int first, int count, VertexFormat.IndexType type, GlRenderPipeline pipeline, int instances, CallbackInfo ci) {
		int cards = Cull.now;
		Cull.now = Cull.BOTH;
		if ((cards & Cull.HELPER) != 0) Mirror.draw(pass, base, first, count, type, instances);
		if ((cards & Cull.MAIN) == 0) ci.cancel();
	}

	@WrapOperation(method = "executeDrawMultiple", at = @At(value = "INVOKE", target = "Ljava/util/function/BiConsumer;accept(Ljava/lang/Object;Ljava/lang/Object;)V"))
	private void dualrdna$perDraw(BiConsumer<Object, Object> consumer, Object value, Object uploader, Operation<Void> original) {
		RenderPass.UniformUploader real = (RenderPass.UniformUploader) uploader;
		int cards = (Object) consumer instanceof Cull.Tagged t ? t.cards : Cull.BOTH;
		Cull.now = cards;
		original.call(consumer, value, (RenderPass.UniformUploader) (name, slice) -> {
			if ((cards & Cull.MAIN) != 0) real.upload(name, slice);
			if ((cards & Cull.HELPER) != 0) Mirror.uniform(name, slice);
		});
	}

	@WrapOperation(method = "trySetup", at = @At(value = "INVOKE", target = STATE + "_disableScissorTest()V"))
	private void dualrdna$ownColumns(Operation<Void> original) {
		if (Mirror.clipPass) {
			com.mojang.blaze3d.opengl.GlStateManager._enableScissorTest();
			com.mojang.blaze3d.opengl.GlStateManager._scissorBox(Mirror.clipX, 0, 1 << 15, 1 << 15);
		} else original.call();
	}

	@WrapOperation(method = "trySetup", at = @At(value = "INVOKE", target = STATE + "_scissorBox(IIII)V"))
	private void dualrdna$ownColumnsScissored(int x, int y, int w, int h, Operation<Void> original) {
		if (Mirror.clipPass) {
			int right = x + w;
			x = Math.max(x, Mirror.clipX);
			w = Math.max(0, right - x);
		}
		original.call(x, y, w, h);
	}
}
