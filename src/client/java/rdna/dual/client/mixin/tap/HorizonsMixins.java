package rdna.dual.client.mixin.tap;

import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.common.render.openGl.postProcessing.antialiasing.GlDhTaaRenderer;
import com.seibel.distanthorizons.common.render.openGl.postProcessing.antialiasing.GlDhTaaShader;
import com.seibel.distanthorizons.common.render.openGl.terrain.GlDhTerrainShaderProgram;
import com.seibel.distanthorizons.core.render.RenderParams;
import com.seibel.distanthorizons.core.util.math.DhMat4f;
import com.seibel.distanthorizons.core.util.math.DhVec3d;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.tap.TapBase;
import rdna.dual.client.tap.Turn;

/** Distant Horizons smooths over several frames too, so each card gets its own history. */
public class HorizonsMixins {
	/** It swaps between two textures, one with the past and one for the result. */
	@Mixin(value = GlDhTaaRenderer.class, remap = false)
	public static class Swap {
		@Shadow private boolean textureAIsHistory;
		@Unique private final boolean[] dualrdna$a = {true, true};

		@Inject(method = "render", at = @At("HEAD"))
		private void dualrdna$load(RenderParams params, CallbackInfo ci) { if (TapBase.on) textureAIsHistory = dualrdna$a[Turn.card]; }
		@Inject(method = "render", at = @At("RETURN"))
		private void dualrdna$store(RenderParams params, CallbackInfo ci) {
			dualrdna$a[Turn.card] = textureAIsHistory;
			if (Turn.both) dualrdna$a[1 - Turn.card] = textureAIsHistory;
		}
	}

	/** Where the camera was in that past. */
	@Mixin(value = GlDhTaaShader.class, remap = false)
	public static class Past {
		@Shadow @Final private DhMat4f previousDhProjMvmMatrix;
		@Shadow @Final private DhVec3d previousCameraPos;
		@Unique private final DhMat4f[] dualrdna$matrix = {new DhMat4f(), new DhMat4f()};
		@Unique private final DhVec3d[] dualrdna$camera = {new DhVec3d(0, 0, 0), new DhVec3d(0, 0, 0)};

		@Inject(method = "onApplyUniforms", at = @At("HEAD"))
		private void dualrdna$load(RenderParams params, CallbackInfo ci) {
			if (!TapBase.on) return;
			previousDhProjMvmMatrix.set(dualrdna$matrix[Turn.card]);
			previousCameraPos.set(dualrdna$camera[Turn.card]);
		}
		@Inject(method = "savePostRenderUniformObjects", at = @At("RETURN"))
		private void dualrdna$store(RenderParams params, CallbackInfo ci) {
			for (int i = 0; i < 2; i++) if (i == Turn.card || Turn.both) {
				dualrdna$matrix[i].set(previousDhProjMvmMatrix);
				dualrdna$camera[i].set(previousCameraPos);
			}
		}
	}

	/** The part-of-a-pixel shift that goes with it. */
	@Mixin(value = GlDhTerrainShaderProgram.class, remap = false)
	public static class Shift {
		@Shadow private int frameIndexMod8;
		@Unique private final int[] dualrdna$index = new int[2];

		@Inject(method = "fillUniformData", at = @At("HEAD"))
		private void dualrdna$load(DhApiRenderParam params, CallbackInfo ci) { if (TapBase.on) frameIndexMod8 = dualrdna$index[Turn.card]; }
		@Inject(method = "fillUniformData", at = @At("RETURN"))
		private void dualrdna$store(DhApiRenderParam params, CallbackInfo ci) {
			dualrdna$index[Turn.card] = frameIndexMod8;
			if (Turn.both) dualrdna$index[1 - Turn.card] = frameIndexMod8;
		}
	}
}
