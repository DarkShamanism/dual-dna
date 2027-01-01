package rdna.dual.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.CachedPerspectiveProjectionMatrixBuffer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.PerspectiveProjectionMatrixBuffer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.LevelFrame;
import rdna.dual.client.tap.TapBase;

@Mixin(GameRenderer.class)
public class GameRendererMixin {
	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void dualrdna$begin(DeltaTracker deltaTracker, CallbackInfo ci) {
		LevelFrame.INSTANCE.begin();
	}

	@Inject(method = "renderLevel", at = @At("TAIL"))
	private void dualrdna$end(DeltaTracker deltaTracker, CallbackInfo ci) {
		LevelFrame.INSTANCE.end();
	}

	@WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/PerspectiveProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"))
	private GpuBufferSlice dualrdna$jitter(PerspectiveProjectionMatrixBuffer buffer, Matrix4f projection, Operation<GpuBufferSlice> original) {
		LevelFrame.jitter(projection, true);
		return original.call(buffer, projection);
	}

	/** The hand is part of the picture FSR gets, so it needs the same shift. */
	@WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/CachedPerspectiveProjectionMatrixBuffer;getBuffer(IIF)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"))
	private GpuBufferSlice dualrdna$jitterHand(CachedPerspectiveProjectionMatrixBuffer buffer, int w, int h, float fov, Operation<GpuBufferSlice> original) {
		if (!LevelFrame.INSTANCE.getUpscaling()) return original.call(buffer, w, h, fov);
		if (dualrdna$hand == null) dualrdna$hand = new PerspectiveProjectionMatrixBuffer("dualrdna hand");
		Matrix4f m = new Matrix4f().perspective(fov * (float) (Math.PI / 180), (float) w / h, 0.05F, 100);
		LevelFrame.jitter(m, false);
		return dualrdna$hand.getBuffer(m);
	}
	@Unique private PerspectiveProjectionMatrixBuffer dualrdna$hand;

	@WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/CommandEncoder;clearDepthTexture(Lcom/mojang/blaze3d/textures/GpuTexture;D)V"))
	private void dualrdna$keepDepth(CommandEncoder encoder, GpuTexture depth, double value, Operation<Void> original) {
		LevelFrame.worldDrawn(depth);
		original.call(encoder, depth, value);
	}

	@Inject(method = "render", at = @At("HEAD"))
	private void dualrdna$menus(DeltaTracker deltaTracker, boolean level, CallbackInfo ci) {
		LevelFrame.menus();
	}

	/** Brightness per light level only changes now and then, and later frames on either card need it. */
	@WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LightTexture;updateLightTexture(F)V"))
	private void dualrdna$light(LightTexture light, float f, Operation<Void> original) {
		boolean main = TapBase.main, helper = TapBase.helper;
		LevelFrame.everything();
		original.call(light, f);
		if (!TapBase.created) { TapBase.main = main; TapBase.helper = helper; }
	}
}
