package rdna.dual.client.mixin.sodium;

import net.caffeinemc.mods.sodium.client.gl.GlObject;
import net.caffeinemc.mods.sodium.client.gl.shader.GlProgram;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.RawMirror;

@Mixin(value = GlProgram.class, remap = false)
public class GlProgramMixin extends GlObject {
	@Inject(method = "delete", at = @At("HEAD"))
	private void dualrdna$delete(CallbackInfo ci) {
		RawMirror.programDeleted(handle());
	}
}
