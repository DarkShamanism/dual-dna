package rdna.dual.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.Window;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import rdna.dual.client.Config;

@Mixin(Window.class)
public class WindowMixin {
	/** Benchmarks run in a window that never appears: their fast changes are unpleasant to look at. */
	@WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J", remap = false))
	private long dualrdna$hidden(int w, int h, CharSequence title, long monitor, long share, Operation<Long> original) {
		if (!Config.INSTANCE.bench) return original.call(w, h, title, monitor, share);
		GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
		GLFW.glfwWindowHint(GLFW.GLFW_FOCUSED, GLFW.GLFW_FALSE);
		// Full screen would ignore the hint.
		long window = original.call(w, h, title, 0L, share);
		GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_TRUE);
		if (window != 0 && GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_VISIBLE) != 0) {
			System.err.println("BENCH ERROR the window is visible, stopping");
			Runtime.getRuntime().halt(3);
		}
		return window;
	}
}
