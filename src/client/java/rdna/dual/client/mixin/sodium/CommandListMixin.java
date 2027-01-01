package rdna.dual.client.mixin.sodium;

import net.caffeinemc.mods.sodium.client.gl.buffer.GlBuffer;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBufferUsage;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlMutableBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.RawMirror;

@Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.device.GLRenderDevice$ImmediateCommandList", remap = false)
public class CommandListMixin {
	@Inject(method = "allocateStorage", at = @At("RETURN"))
	private void dualrdna$allocate(GlMutableBuffer buffer, long size, GlBufferUsage usage, CallbackInfo ci) {
		RawMirror.create(buffer.handle(), size);
	}

	@Inject(method = "uploadDataToOffset", at = @At("RETURN"))
	private void dualrdna$upload(GlMutableBuffer buffer, int offset, long data, int size, CallbackInfo ci) {
		RawMirror.write(buffer.handle(), offset, data, size);
	}

	@Inject(method = "copyBufferSubData", at = @At("RETURN"))
	private void dualrdna$copy(GlBuffer from, GlBuffer to, long read, long write, long bytes, CallbackInfo ci) {
		RawMirror.copy(from.handle(), to.handle(), read, write, bytes);
	}

	@Inject(method = "deleteBuffer", at = @At("HEAD"))
	private void dualrdna$delete(GlBuffer buffer, CallbackInfo ci) {
		RawMirror.delete(buffer.handle());
	}
}
