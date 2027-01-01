package rdna.dual.client.mixin.tap;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.opengl.GlTexture;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.CompositeRenderer;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.targets.RenderTarget;
import net.irisshaders.iris.targets.RenderTargets;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.Config;
import rdna.dual.client.RayRegen;
import rdna.dual.client.RayRegenTest;

import java.util.Optional;

/** Lets AMD Ray Regeneration in between a shader pack's reflections and what uses them. */
public class RayMixins {
	@Mixin(value = ProgramSource.class, remap = false)
	public static class Source {
		@Shadow @Final private String name;
		@ModifyReturnValue(method = "getFragmentSource", at = @At("RETURN"))
		private Optional<String> dualrdna$reflections(Optional<String> source) { return source.map(s -> RayRegen.patch(name, s)); }
	}
	@Mixin(value = Iris.class, remap = false)
	public static class Reload {
		@Inject(method = "reload", at = @At("HEAD"))
		private static void dualrdna$loading(CallbackInfo ci) { RayRegen.loading(); }
	}
	@Mixin(targets = "net.irisshaders.iris.pipeline.CompositeRenderer$Pass", remap = false)
	public interface Pass {
		@Accessor("name") String dualrdna$name();
		@Accessor("drawBuffers") int[] dualrdna$writes();
		@Accessor("stageReadsFromAlt") ImmutableSet<Integer> dualrdna$alt();
	}
	@Mixin(value = CompositeRenderer.class, remap = false)
	public static class Passes {
		@Shadow @Final private RenderTargets renderTargets;
		@Shadow @Final private ImmutableList<?> passes;

		@Inject(method = "renderAll", at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/gl/blending/BlendModeOverride;restore()V"))
		private void dualrdna$after(CallbackInfo ci, @Local(index = 5) int i) {
			if (!Config.INSTANCE.getRayRegen() && !Config.bench || !(passes.get(i) instanceof Pass pass) || !RayRegen.PASS.equals(pass.dualrdna$name())) return;
			boolean draws = false;
			for (int b : pass.dualrdna$writes()) draws |= b == 7;
			if (!draws) return;
			RenderTarget r = renderTargets.get(7), n = renderTargets.get(4), s = renderTargets.get(6);
			if (r == null || n == null || s == null) return;
			ImmutableSet<Integer> alt = pass.dualrdna$alt();
			// A pass writes the side it does not read.
			int out = alt.contains(7) ? r.getMainTexture() : r.getAltTexture();
			if (Config.INSTANCE.getRayRegen()) RayRegen.run(out, r.getWidth(), r.getHeight(), ((GlTexture) renderTargets.getDepthTexture()).glId(),
				alt.contains(4) ? n.getAltTexture() : n.getMainTexture(), alt.contains(6) ? s.getAltTexture() : s.getMainTexture(),
				CapturedRenderingState.INSTANCE.getGbufferModelView(), CapturedRenderingState.INSTANCE.getGbufferProjection());
			else RayRegenTest.INSTANCE.look(out, 0, 0, r.getWidth(), r.getHeight(), false);
		}
	}
}
