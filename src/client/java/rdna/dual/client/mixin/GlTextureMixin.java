package rdna.dual.client.mixin;

import com.mojang.blaze3d.opengl.GlTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.Mirror;

@Mixin(GlTexture.class)
public class GlTextureMixin {
	@Inject(method = "destroyImmediately", at = @At("HEAD"))
	private void dualrdna$destroy(CallbackInfo ci) {
		Mirror.texDel(((GlTexture) (Object) this).glId());
	}
}
