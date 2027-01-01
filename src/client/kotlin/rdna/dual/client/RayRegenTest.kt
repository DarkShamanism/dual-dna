package rdna.dual.client

import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.MemoryUtil.*
import java.io.File

/** Benchmark only: saves reflections before and after smoothing, and the average of many raw ones, which is what they should become. */
object RayRegenTest {
	const val STOP = 300
	val on = Config.bench && System.getProperty("dualrdna.rrdump") == "1"
	private var stopped = false
	private const val FROM = 90; private const val MANY = 160
	private var step = -1; private var frame = 0
	private var sum = 0; private var add = 0
	fun step(i: Int) { step = i; frame = 0; stopped = false; if (sum != 0) { glDeleteTextures(sum); sum = 0 } }

	/** [raw] and [clean] are upside down, [result] is the pack's own picture. */
	fun look(result: Int, raw: Int, clean: Int, w: Int, h: Int, ours: Boolean) {
		if (!on || step < 0) return
		frame++
		if (Config.pan && !stopped) {
			if (Bench.step < STOP) return
			stopped = true; frame = 1
			if (ours) { save("raw0", raw, w, h); save("clean0", clean, w, h) } else save("pack0", result, w, h)
		}
		if (ours) {
			if (add == 0) add = Depth.compile("""#version 450 core
layout(local_size_x = 8, local_size_y = 8) in;
layout(binding = 0, rgba16f) uniform readonly image2D raw; layout(binding = 1, rgba32f) uniform image2D sum;
void main() { ivec2 p = ivec2(gl_GlobalInvocationID.xy); vec4 c = imageLoad(raw, p); if (c.a > 0.0) imageStore(sum, p, imageLoad(sum, p) + vec4(c.rgb, 1.0)); }""")
			if (sum == 0) { sum = glCreateTextures(GL_TEXTURE_2D); glTextureStorage2D(sum, 1, GL_RGBA32F, w, h); glClearTexImage(sum, 0, GL_RGBA, GL_FLOAT, null as FloatArray?) }
			if (frame in FROM until FROM + MANY) {
				glUseProgram(add); glBindImageTexture(0, raw, 0, false, 0, GL_READ_ONLY, GL_RGBA16F); glBindImageTexture(1, sum, 0, false, 0, GL_READ_WRITE, GL_RGBA32F)
				glDispatchCompute((w + 7) / 8, (h + 7) / 8, 1); glMemoryBarrier(GL_ALL_BARRIER_BITS)
			}
		}
		// Two in a row, to see how much a still picture changes.
		if (frame == FROM + MANY || frame == FROM + MANY + 1) {
			val n = frame - FROM - MANY + (if (Config.pan) 1 else 0)
			if (ours) { save("raw$n", raw, w, h); save("clean$n", clean, w, h); if (frame == FROM + MANY) save("mean", sum, w, h) } else save("pack$n", result, w, h)
		}
	}
	private fun save(name: String, t: Int, w: Int, h: Int) {
		val b = memAlloc(w * h * 16)
		glGetTextureImage(t, 0, GL_RGBA, GL_FLOAT, b)
		File("dualrdna").mkdirs()
		File("dualrdna/rr-$step-$name-${w}x$h.f32").outputStream().channel.use { it.write(b) }
		memFree(b)
	}
}
