package rdna.dual.client.mixin.tap;

import net.irisshaders.iris.compat.dh.DHCompatInternal;
import net.irisshaders.iris.gl.uniform.FloatSupplier;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.irisshaders.iris.pipeline.FinalPassRenderer;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.uniforms.SystemTimeUniforms;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import rdna.dual.client.LevelFrame;
import rdna.dual.client.tap.TapBase;
import rdna.dual.client.tap.Turn;

import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Gives each card its own "previous frame" values in shader packs. */
public class IrisMixins {
	@Mixin(value = net.irisshaders.iris.pathways.HandRenderer.class, remap = false)
	public static class Hand {
		@ModifyArg(method = "setupGlState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/PerspectiveProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;", remap = true), index = 0)
		private Matrix4f dualrdna$hand(Matrix4f m) {
			LevelFrame.jitter(m, false);
			return m;
		}
	}
	@Mixin(value = SystemTimeUniforms.class, remap = false)
	public static class Time {
		@ModifyArg(method = "addSystemTimeUniforms", at = @At(value = "INVOKE", ordinal = 0, target = "Lnet/irisshaders/iris/gl/uniform/UniformHolder;uniform1i(Lnet/irisshaders/iris/gl/uniform/UniformUpdateFrequency;Ljava/lang/String;Ljava/util/function/IntSupplier;)Lnet/irisshaders/iris/gl/uniform/UniformHolder;"), index = 2)
		private static IntSupplier dualrdna$frame(IntSupplier original) { return () -> TapBase.on ? Turn.frame() : original.getAsInt(); }

		@ModifyArg(method = "addSystemTimeUniforms", at = @At(value = "INVOKE", ordinal = 0, target = "Lnet/irisshaders/iris/gl/uniform/UniformHolder;uniform1f(Lnet/irisshaders/iris/gl/uniform/UniformUpdateFrequency;Ljava/lang/String;Lnet/irisshaders/iris/gl/uniform/FloatSupplier;)Lnet/irisshaders/iris/gl/uniform/UniformHolder;"), index = 2)
		private static FloatSupplier dualrdna$seconds(FloatSupplier original) { return () -> TapBase.on ? Turn.seconds() : original.getAsFloat(); }
	}

	@Mixin(targets = "net.irisshaders.iris.uniforms.MatrixUniforms$Previous", remap = false)
	public static class Matrices {
		@Shadow @Final private Supplier<Matrix4fc> parent;
		@Unique private final Matrix4f[] dualrdna$last = {new Matrix4f(), new Matrix4f()};

		@Inject(method = "get()Lorg/joml/Matrix4fc;", at = @At("HEAD"), cancellable = true)
		private void dualrdna$perCard(CallbackInfoReturnable<Matrix4fc> cir) {
			if (!TapBase.on) return;
			Matrix4f now = new Matrix4f(parent.get());
			cir.setReturnValue(dualrdna$last[Turn.card]);
			dualrdna$last[Turn.card] = now;
			if (Turn.both) dualrdna$last[1 - Turn.card] = now;
		}
	}

	@Mixin(targets = "net.irisshaders.iris.uniforms.CameraUniforms$CameraPositionTracker", remap = false)
	public static class Camera {
		@Shadow private Vector3d currentCameraPosition;
		@Shadow private Vector3d currentCameraPositionUnshifted;
		@Unique private final Vector3d[] dualrdna$last = new Vector3d[2], dualrdna$lastUnshifted = new Vector3d[2];

		@Inject(method = "update", at = @At("HEAD"))
		private void dualrdna$load(CallbackInfo ci) {
			if (!TapBase.on || dualrdna$last[Turn.card] == null) return;
			currentCameraPosition = new Vector3d(dualrdna$last[Turn.card]);
			currentCameraPositionUnshifted = new Vector3d(dualrdna$lastUnshifted[Turn.card]);
		}
		@Inject(method = "update", at = @At("TAIL"))
		private void dualrdna$store(CallbackInfo ci) {
			for (int i = 0; i < 2; i++) if (i == Turn.card || Turn.both) {
				dualrdna$last[i] = new Vector3d(currentCameraPosition);
				dualrdna$lastUnshifted[i] = new Vector3d(currentCameraPositionUnshifted);
			}
		}
		@Inject(method = "applyShift", at = @At("HEAD"))
		private void dualrdna$shift(double x, double z, CallbackInfo ci) {
			for (Vector3d v : dualrdna$last) if (v != null) v.add(x, 0, z);
		}
	}

	/** Iris notices a new render target by a number that two targets can share. */
	@Mixin(value = {IrisRenderingPipeline.class, FinalPassRenderer.class, DHCompatInternal.class}, remap = false)
	public static class Targets {
		@ModifyExpressionValue(method = "*", at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/targets/Blaze3dRenderTargetExt;iris$getDepthBufferVersion()I"), require = 0)
		private int dualrdna$depth(int version) { return dualrdna$which(version); }
		@ModifyExpressionValue(method = "*", at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/targets/Blaze3dRenderTargetExt;iris$getColorBufferVersion()I"), require = 0)
		private int dualrdna$color(int version) { return dualrdna$which(version); }
		@Unique private static int dualrdna$which(int version) { return LevelFrame.INSTANCE.getActiveTarget() == null ? version : version + 1_000_000; }
	}
}
