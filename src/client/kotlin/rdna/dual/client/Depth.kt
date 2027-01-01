package rdna.dual.client

import com.mojang.blaze3d.opengl.GlStateManager
import org.joml.Matrix4d
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.lwjgl.opengl.GL45C.*

/** Where a frame was seen from, so FSR can tell where each pixel was a frame earlier. */
class View {
	/** World directions to clip space, without jitter. */
	val clip = Matrix4d()
	var x = 0.0; var y = 0.0; var z = 0.0
	var jx = 0f; var jy = 0f
	var near = 0.05f; var far = 1000f; var fov = 1.2f
	var level: Any? = null
	/** Where the camera points, for frame generation. */
	val right = org.joml.Vector3f(); val up = org.joml.Vector3f(); val forward = org.joml.Vector3f()
	fun set(o: View) { clip.set(o.clip); x = o.x; y = o.y; z = o.z; jx = o.jx; jy = o.jy; near = o.near; far = o.far; fov = o.fov; level = o.level; right.set(o.right); up.set(o.up); forward.set(o.forward) }
}

/**
 * Distances for FSR in 16 bits per pixel, on a logarithmic scale from the near to the far plane.
 * 0 marks what is drawn after the world: the hand, which stays put on screen while the camera turns.
 */
object Depth {
	fun bytes(w: Int, rows: Int): Long = (w + 1) / 2 * 4L * rows
	fun compile(source: String): Int {
		val p = glCreateProgram(); val s = glCreateShader(GL_COMPUTE_SHADER)
		glShaderSource(s, source); glCompileShader(s)
		check(glGetShaderi(s, GL_COMPILE_STATUS) != 0) { "depth: " + glGetShaderInfoLog(s) }
		glAttachShader(p, s); glDeleteShader(s); glLinkProgram(p)
		check(glGetProgrami(p, GL_LINK_STATUS) != 0) { "depth: " + glGetProgramInfoLog(p) }
		return p
	}

	private const val CODE = """
		layout(binding = 0) uniform sampler2D world;
		layout(binding = 1) uniform sampler2D after;
		layout(location = 0) uniform ivec4 area;
		layout(location = 1) uniform vec2 range;
		uint code(ivec2 p) {
			if (texelFetch(after, p, 0).r < 1.0) return 0u;
			float d = texelFetch(world, p, 0).r;
			if (d >= 1.0) return 65535u;
			float n = range.x, f = range.y;
			float z = 2.0 * f * n / (f + n - (2.0 * d - 1.0) * (f - n));
			return 1u + uint(clamp(log2(z / n) / log2(f / n), 0.0, 1.0) * 65533.0 + 0.5);
		}
	"""

	/** Keeps a copy of the world's depth before the game clears it for the hand. */
	class Keep {
		var tex = 0; private var w = 0; private var h = 0; private var format = 0
		fun copy(from: Int, w: Int, h: Int, format: Int) {
			if (w != this.w || h != this.h || format != this.format) {
				if (tex != 0) glDeleteTextures(tex)
				tex = glCreateTextures(GL_TEXTURE_2D)
				glTextureStorage2D(tex, 1, format, w, h)
				this.w = w; this.h = h; this.format = format
			}
			glCopyImageSubData(from, GL_TEXTURE_2D, 0, 0, 0, 0, tex, GL_TEXTURE_2D, 0, 0, 0, 0, w, h, 1)
		}
	}

	/** Packs the helper's columns into its outgoing buffer. */
	class Packer {
		private val program = compile("""
			#version 450
			layout(local_size_x = 8, local_size_y = 8) in;
			layout(binding = 0, std430) writeonly buffer Out { uint data[]; };
			layout(location = 2) uniform int offset;
			$CODE
			void main() {
				ivec2 c = ivec2(gl_GlobalInvocationID.xy);
				int cols = (area.z + 1) / 2;
				if (c.x >= cols || c.y >= area.w) return;
				ivec2 p = ivec2(c.x * 2, c.y);
				data[offset + c.y * cols + c.x] = code(p) | code(ivec2(min(p.x + 1, area.z - 1), p.y)) << 16;
			}
		""".trimIndent())
		fun run(world: Int, after: Int, w: Int, h: Int, near: Float, far: Float, buffer: Int, offset: Long) {
			glUseProgram(program)
			glBindTextureUnit(0, world); glBindSampler(0, 0); glBindTextureUnit(1, after); glBindSampler(1, 0)
			glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, buffer)
			glUniform4i(0, 0, 0, w, h); glUniform2f(1, near, far); glUniform1i(2, (offset / 4).toInt())
			glDispatchCompute(((w + 1) / 2 + 7) / 8, (h + 7) / 8, 1)
			glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT)
		}
	}

	// The rest runs on the main card, through Minecraft's state tracker.

	private fun texture(unit: Int, id: Int) { GlStateManager._activeTexture(GL_TEXTURE0 + unit); GlStateManager._bindTexture(id); glBindSampler(unit, 0) }

	private val store by lazy { compile("""
		#version 450
		layout(local_size_x = 8, local_size_y = 8) in;
		layout(binding = 0, r16ui) writeonly uniform uimage2D result;
		$CODE
		void main() {
			ivec2 p = ivec2(gl_GlobalInvocationID.xy) + area.xy;
			if (p.x < area.z && p.y < area.w) imageStore(result, p, uvec4(code(p)));
		}
	""".trimIndent()) }
	/** Packs the main card's columns, from [x0] on, into a texture kept until the helper's arrive. */
	fun keep(world: Int, after: Int, x0: Int, w: Int, h: Int, v: View, out: Int) {
		GlStateManager._glUseProgram(store)
		texture(1, after); texture(0, world)
		glBindImageTexture(0, out, 0, false, 0, GL_WRITE_ONLY, GL_R16UI)
		glUniform4i(0, x0, 0, w, h); glUniform2f(1, v.near, v.far)
		glDispatchCompute((w - x0 + 7) / 8, (h + 7) / 8, 1)
		glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)
		texture(1, 0); texture(0, 0)
	}

	private val motion by lazy { compile("""
		#version 450
		layout(local_size_x = 8, local_size_y = 8) in;
		layout(binding = 0, r16ui) readonly uniform uimage2D mine;
		layout(binding = 1, r32f) writeonly uniform image2D depth;
		layout(binding = 2, rg16f) writeonly uniform image2D motion;
		layout(binding = 0, std430) readonly buffer In { uint data[]; };
		layout(location = 0) uniform ivec4 area; // split, offset, w, h
		layout(location = 1) uniform vec2 range;
		layout(location = 2) uniform vec2 jitter;
		layout(location = 3) uniform mat4 back; // this frame's clip space to the previous one's
		void main() {
			ivec2 p = ivec2(gl_GlobalInvocationID.xy);
			if (p.x >= area.z || p.y >= area.w) return;
			uint c;
			if (p.x < area.x) c = data[area.y + p.y * ((area.x + 1) / 2) + p.x / 2] >> (16 * (p.x & 1)) & 65535u;
			else c = imageLoad(mine, p).r;
			float n = range.x, f = range.y;
			if (c == 0u) { imageStore(depth, p, vec4(0.1)); imageStore(motion, p, vec4(0)); return; }
			float z = n * exp2(float(c - 1u) / 65533.0 * log2(f / n));
			vec2 at = vec2(p) + 0.5 - jitter, size = vec2(area.zw);
			vec4 q = back * vec4((at / size * 2.0 - 1.0) * z, ((f + n) * z - 2.0 * f * n) / (f - n), z);
			vec2 m = q.w > 0.0 ? (q.xy / q.w * 0.5 + 0.5) * size - at : vec2(0);
			imageStore(depth, p, vec4(c == 65535u ? 0.0 : n / z));
			imageStore(motion, p, vec4(clamp(m, -size, size), 0, 0));
		}
	""".trimIndent()) }
	private val back = Matrix4d(); private val m = Matrix4f(); private val floats = FloatArray(16)
	/** Works out depth and movement of every pixel for FSR. The helper's columns come from [buffer]. */
	fun motion(split: Int, buffer: Int, offset: Long, mine: Int, w: Int, h: Int, now: View, before: View, depthOut: Int, motionOut: Int) {
		back.set(before.clip).translate(now.x - before.x, now.y - before.y, now.z - before.z).mul(Matrix4d(now.clip).invert())
		m.set(back).get(floats)
		GlStateManager._glUseProgram(motion)
		glBindImageTexture(0, mine, 0, false, 0, GL_READ_ONLY, GL_R16UI)
		glBindImageTexture(1, depthOut, 0, false, 0, GL_WRITE_ONLY, GL_R32F)
		glBindImageTexture(2, motionOut, 0, false, 0, GL_WRITE_ONLY, GL_RG16F)
		glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, buffer)
		glUniform4i(0, split, (offset / 4).toInt(), w, h); glUniform2f(1, now.near, now.far); glUniform2f(2, now.jx, now.jy)
		glUniformMatrix4fv(3, false, floats)
		glDispatchCompute((w + 7) / 8, (h + 7) / 8, 1)
		glMemoryBarrier(GL_ALL_BARRIER_BITS)
	}

	fun clip(projection: Matrix4fc, modelView: Matrix4fc, out: Matrix4d) { out.set(projection).mul(Matrix4d(modelView)) }
}

/** Finer textures while FSR rebuilds detail from several frames, as AMD advises. */
object Sharpen {
	private val samplers = HashSet<Int>()
	private var bias = 0f
	@JvmStatic fun add(id: Int) { samplers.add(id); if (bias != 0f) apply(id) }
	@JvmStatic fun remove(id: Int) { samplers.remove(id) }
	private fun apply(id: Int) { glSamplerParameterf(id, GL_TEXTURE_LOD_BIAS, bias); Mirror.samplerBias(id, bias) }
	fun set(b: Float) { if (b != bias) { bias = b; samplers.forEach(::apply) } }
}
