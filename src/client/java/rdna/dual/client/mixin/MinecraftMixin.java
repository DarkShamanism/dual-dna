package rdna.dual.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import rdna.dual.client.Config;
import rdna.dual.client.LevelFrame;
import rdna.dual.client.Trace;
import rdna.dual.client.Watch;

@Mixin(Minecraft.class)
public class MinecraftMixin {
	@Inject(method = "getMainRenderTarget", at = @At("HEAD"), cancellable = true)
	private void dualrdna$levelTarget(CallbackInfoReturnable<RenderTarget> cir) {
		RenderTarget target = LevelFrame.INSTANCE.getActiveTarget();
		if (target != null) cir.setReturnValue(target);
	}

	@Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay(Lcom/mojang/blaze3d/TracyFrameCapture;)V"))
	private void dualrdna$onScreen(boolean bl, CallbackInfo ci) {
		if (!LevelFrame.getShownLater()) Trace.INSTANCE.onScreen();
	}

	@Inject(method = "runTick", at = @At("HEAD"))
	private void dualrdna$tick(boolean bl, CallbackInfo ci) {
		LevelFrame.tick();
	}

	@WrapOperation(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen()V"))
	private void dualrdna$show(RenderTarget target, Operation<Void> original) {
		if (LevelFrame.showLater()) return;
		original.call(target);
		if (Config.INSTANCE.watch) Watch.shown(LevelFrame.INSTANCE.fbo(target), target.width, target.height);
	}
}
