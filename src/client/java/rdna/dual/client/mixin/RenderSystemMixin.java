package rdna.dual.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import rdna.dual.client.AntiLag;
import rdna.dual.client.LevelFrame;

@Mixin(value = RenderSystem.class, remap = false)
public class RenderSystemMixin {
	/** Pictures kept for later are shown in the middle of the next frame. */
	@WrapOperation(method = "flipFrame", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
	private static void dualrdna$swap(long window, Operation<Void> original) {
		AntiLag.INSTANCE.end();
		if (!LevelFrame.getShownLater()) original.call(window);
	}
}
