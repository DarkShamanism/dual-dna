package rdna.dual.client.mixin.sodium;

import net.caffeinemc.mods.sodium.client.gl.shader.uniform.*;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rdna.dual.client.RawMirror;

public class UniformMixins {
	@Mixin(value = GlUniformInt.class, remap = false)
	public abstract static class I extends GlUniform<Integer> {
		protected I(int index) { super(index); }
		@Inject(method = "setInt", at = @At("HEAD"))
		private void dualrdna$set(int v, CallbackInfo ci) { RawMirror.uniform(index, v); }
	}
	@Mixin(value = GlUniformBool.class, remap = false)
	public abstract static class B extends GlUniform<Boolean> {
		protected B(int index) { super(index); }
		@Inject(method = "setBool", at = @At("HEAD"))
		private void dualrdna$set(boolean v, CallbackInfo ci) { RawMirror.uniform(index, v ? 1 : 0); }
	}
	@Mixin(value = GlUniformFloat.class, remap = false)
	public abstract static class F1 extends GlUniform<Float> {
		protected F1(int index) { super(index); }
		@Inject(method = "setFloat", at = @At("HEAD"))
		private void dualrdna$set(float v, CallbackInfo ci) { RawMirror.uniform(index, 1, v, 0, 0, 0); }
	}
	@Mixin(value = GlUniformFloat2v.class, remap = false)
	public abstract static class F2 extends GlUniform<float[]> {
		protected F2(int index) { super(index); }
		@Inject(method = "set(FF)V", at = @At("HEAD"))
		private void dualrdna$set(float x, float y, CallbackInfo ci) { RawMirror.uniform(index, 2, x, y, 0, 0); }
		@Inject(method = "set([F)V", at = @At("HEAD"))
		private void dualrdna$set(float[] v, CallbackInfo ci) { RawMirror.uniform(index, 2, v[0], v[1], 0, 0); }
	}
	@Mixin(value = GlUniformFloat3v.class, remap = false)
	public abstract static class F3 extends GlUniform<float[]> {
		protected F3(int index) { super(index); }
		@Inject(method = "set(FFF)V", at = @At("HEAD"))
		private void dualrdna$set(float x, float y, float z, CallbackInfo ci) { RawMirror.uniform(index, 3, x, y, z, 0); }
		@Inject(method = "set([F)V", at = @At("HEAD"))
		private void dualrdna$set(float[] v, CallbackInfo ci) { RawMirror.uniform(index, 3, v[0], v[1], v[2], 0); }
	}
	@Mixin(value = GlUniformFloat4v.class, remap = false)
	public abstract static class F4 extends GlUniform<float[]> {
		protected F4(int index) { super(index); }
		@Inject(method = "set(FFFF)V", at = @At("HEAD"))
		private void dualrdna$set(float x, float y, float z, float w, CallbackInfo ci) { RawMirror.uniform(index, 4, x, y, z, w); }
		@Inject(method = "set([F)V", at = @At("HEAD"))
		private void dualrdna$set(float[] v, CallbackInfo ci) { RawMirror.uniform(index, 4, v[0], v[1], v[2], v[3]); }
	}
	@Mixin(value = GlUniformMatrix4f.class, remap = false)
	public abstract static class M4 extends GlUniform<Matrix4fc> {
		protected M4(int index) { super(index); }
		@Inject(method = "set(Lorg/joml/Matrix4fc;)V", at = @At("HEAD"))
		private void dualrdna$set(Matrix4fc m, CallbackInfo ci) { RawMirror.uniform(index, m); }
	}
}
