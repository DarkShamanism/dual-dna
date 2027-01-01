package rdna.dual.client.mixin.sodium;

import net.caffeinemc.mods.sodium.client.gl.arena.staging.FallbackStagingBuffer;
import net.caffeinemc.mods.sodium.client.gl.arena.staging.MappedStagingBuffer;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBuffer;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBufferMapping;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBufferStreamer;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlImmutableBuffer;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Unique;
import rdna.dual.client.tap.TapBase;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlMutableBuffer;
import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import net.caffeinemc.mods.sodium.client.render.chunk.SharedQuadIndexBuffer;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import rdna.dual.client.RawMirror;

import java.nio.ByteBuffer;

/** Data on its way to the card is copied for the helper here, while it is still in ordinary memory. */
public class StagingMixins {
	@Mixin(value = MappedStagingBuffer.class, remap = false)
	public static class Mapped {
		@Unique private int dualrdna$buffer;

		@ModifyExpressionValue(method = "<init>(Lnet/caffeinemc/mods/sodium/client/gl/device/CommandList;I)V", at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/gl/device/CommandList;createImmutableBuffer(JLnet/caffeinemc/mods/sodium/client/gl/util/EnumBitField;)Lnet/caffeinemc/mods/sodium/client/gl/buffer/GlImmutableBuffer;"))
		private GlImmutableBuffer dualrdna$remember(GlImmutableBuffer buffer) {
			dualrdna$buffer = buffer.handle();
			return buffer;
		}

		@Inject(method = "addTransfer", at = @At("HEAD"))
		private void dualrdna$transfer(ByteBuffer data, GlBuffer to, long read, long write, CallbackInfo ci) {
			TapBase.write(dualrdna$buffer, read, MemoryUtil.memAddress(data), data.remaining());
			RawMirror.write(to.handle(), write, MemoryUtil.memAddress(data), data.remaining());
		}
	}

	@Mixin(value = FallbackStagingBuffer.class, remap = false)
	public static class Fallback {
		@Inject(method = "enqueueCopy", at = @At("HEAD"))
		private void dualrdna$transfer(CommandList commands, ByteBuffer data, GlBuffer to, long write, CallbackInfo ci) {
			RawMirror.write(to.handle(), write, MemoryUtil.memAddress(data), data.remaining());
		}
	}

	/** Small per-region values written straight into mapped memory. */
	@Mixin(value = GlBufferStreamer.class, remap = false)
	public static class Streamer {
		@Shadow @Final private GlBuffer buffer;
		@Shadow @Final private GlBufferMapping mapping;
		@Shadow @Final private long writeAddress;
		@Shadow @Final private long bufferSize;
		@Shadow private boolean requiresFlush;

		@Inject(method = "<init>", at = @At("TAIL"))
		private void dualrdna$create(CommandList commands, int capacity, int stride, CallbackInfo ci) {
			if (mapping != null) RawMirror.create(buffer.handle(), bufferSize);
			if (mapping != null) TapBase.write(buffer.handle(), 0, writeAddress, bufferSize);
			RawMirror.write(buffer.handle(), 0, writeAddress, bufferSize);
		}

		@Inject(method = "prepare", at = @At("HEAD"))
		private void dualrdna$prepare(CommandList commands, CallbackInfoReturnable<GlBuffer> cir) {
			if (requiresFlush && mapping != null) {
				RawMirror.write(buffer.handle(), 0, writeAddress, bufferSize);
				TapBase.write(buffer.handle(), 0, writeAddress, bufferSize);
			}
		}
	}

	@Mixin(value = SharedQuadIndexBuffer.class, remap = false)
	public static class Quads {
		@Shadow @Final private GlMutableBuffer buffer;

		@Inject(method = "grow", at = @At("TAIL"))
		private void dualrdna$grow(CommandList commands, int quads, CallbackInfo ci) {
			RawMirror.quads(buffer.handle(), quads);
			TapBase.quads(buffer.handle(), quads);
		}
	}
}
