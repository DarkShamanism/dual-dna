package rdna.dual.client.mixin;

import com.mojang.blaze3d.opengl.GlBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.Mirror;

@Mixin(GlBuffer.class)
public class GlBufferMixin {
	@Inject(method = "close", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/opengl/GlStateManager;_glDeleteBuffers(I)V"))
	private void dualrdna$close(CallbackInfo ci) {
		Mirror.bufDel(((GlBuffer) (Object) this).handle);
	}
}
