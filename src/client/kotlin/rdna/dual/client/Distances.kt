package rdna.dual.client

import com.mojang.blaze3d.opengl.GlStateManager
import com.seibel.distanthorizons.api.DhApi
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderPassEvent
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam
import net.fabricmc.loader.api.FabricLoader
import org.joml.Matrix4d
import org.joml.Matrix4f
import org.lwjgl.opengl.GL45C.*

/** Terrain that Distant Horizons draws, which has a depth buffer and range of its own. Render thread only. */
object Horizon {
	private val installed = FabricLoader.getInstance().isModLoaded("distanthorizons")
	var near = 0f; private set
	var far = 0f; private set
	private var drawn = false
	/** Its depth texture if it drew anything this frame, else 0. */
	val texture get() = if (installed && drawn) Api.texture() else 0
	fun begin() { drawn = false; if (installed) Api.listen }

	/** Apart, so its classes are only looked for when they are there. */
	private object Api {
		val listen by lazy { DhApi.events.bind(DhApiBeforeRenderPassEvent::class.java, Listener()) }
		fun texture(): Int = DhApi.Delayed.renderProxy?.dhDepthTextureGlId?.let { if (it.success) it.payload else null } ?: 0
	}
	class Listener : DhApiBeforeRenderPassEvent() {
		override fun beforeRender(e: DhApiEventParam<DhApiRenderParam>) { near = e.value.nearClipPlane; far = e.value.farClipPlane; drawn = true }
	}
}

/**
 * How far away things are, for frame generation: one of every four pixels, 16 bits each, on a logarithmic scale.
 * 0 is the hand, which stays put on screen, and 65535 the sky. Works on either card.
 */
object Distances {
	fun across(w: Int) = (w + 1) / 2
	fun bytes(w: Int, h: Int): Long = (across(w) + 1) / 2 * 4L * across(h)

	// Bindings no shader pack reaches, so recorded state on the helper stays as it is.
	private const val UNIT = 21; private const val BLOCK = 94

	/** What [Packer] needs to know about a frame. */
	class Scene {
		var world = 0; var kept = false; var horizon = 0
		var near = 0.05f; var far = 1000f; var horizonNear = 0f; var horizonFar = 0f
		val farthest get() = if (horizon != 0) maxOf(far, horizonFar) else far
	}

	class Packer {
		private val program = Depth.compile("""
			#version 450
			layout(local_size_x = 8, local_size_y = 8) in;
			layout(binding = $UNIT) uniform sampler2D world;
			layout(binding = ${UNIT + 1}) uniform sampler2D after;
			layout(binding = ${UNIT + 2}) uniform sampler2D horizon;
			layout(binding = $BLOCK, std430) writeonly buffer Out { uint data[]; };
			layout(location = 0) uniform ivec3 grid; // size, and where to write
			layout(location = 1) uniform vec3 range; // near, far, farthest of all
			layout(location = 2) uniform vec2 beyond; // the same for Distant Horizons, 0 without it
			layout(location = 3) uniform bool kept;
			float away(float d, float n, float f) { return 2.0 * f * n / (f + n - (2.0 * d - 1.0) * (f - n)); }
			uint code(ivec2 c) {
				vec2 at = (vec2(min(c, grid.xy - 1)) + 0.5) / vec2(grid.xy);
				ivec2 p = ivec2(at * vec2(textureSize(world, 0)));
				if (kept && texelFetch(after, p, 0).r < 1.0) return 0u;
				float d = texelFetch(world, p, 0).r, z;
				// Iris draws the hand squeezed into this nearest part, closer than anything else can be.
				if (d < 0.57) return 0u;
				if (d < 1.0) z = away(d, range.x, range.y);
				else {
					if (beyond.y <= 0.0) return 65535u;
					d = texelFetch(horizon, ivec2(at * vec2(textureSize(horizon, 0))), 0).r;
					if (d <= 0.0 || d >= 1.0) return 65535u;
					z = away(d, beyond.x, beyond.y);
				}
				return 1u + uint(clamp(log2(z / range.x) / log2(range.z / range.x), 0.0, 1.0) * 65533.0 + 0.5);
			}
			void main() {
				ivec2 c = ivec2(gl_GlobalInvocationID.xy);
				int cols = (grid.x + 1) / 2;
				if (c.x >= cols || c.y >= grid.y) return;
				data[grid.z + c.y * cols + c.x] = code(ivec2(c.x * 2, c.y)) | code(ivec2(c.x * 2 + 1, c.y)) << 16;
			}
		""".trimIndent())
		/** [w] and [h] are the picture's. [after] is what the hand was drawn into, if that is separate. Leaves another program in use. */
		fun run(s: Scene, after: Int, w: Int, h: Int, buffer: Int, offset: Long) {
			glUseProgram(program)
			glBindTextureUnit(UNIT, s.world); glBindTextureUnit(UNIT + 1, after); glBindTextureUnit(UNIT + 2, s.horizon)
			for (i in 0..2) glBindSampler(UNIT + i, 0)
			glBindBufferBase(GL_SHADER_STORAGE_BUFFER, BLOCK, buffer)
			glUniform3i(0, across(w), across(h), (offset / 4).toInt())
			glUniform3f(1, s.near, s.far, s.farthest)
			if (s.horizon != 0) glUniform2f(2, s.horizonNear, s.horizonFar) else glUniform2f(2, 0f, 0f)
			glUniform1i(3, if (s.kept) 1 else 0)
			glDispatchCompute(((across(w) + 1) / 2 + 7) / 8, (across(h) + 7) / 8, 1)
			glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT or GL_SHADER_STORAGE_BARRIER_BIT)
			for (i in 0..2) glBindTextureUnit(UNIT + i, 0)
		}
	}

	class Motion(private val raw: Boolean = false) {
	private val motion by lazy { Depth.compile("""
		#version 450
		layout(local_size_x = 8, local_size_y = 8) in;
		layout(binding = 6, r32f) writeonly uniform image2D depth;
		layout(binding = 7, rg16f) writeonly uniform image2D motion;
		layout(binding = $BLOCK, std430) readonly buffer In { uint data[]; };
		layout(location = 0) uniform ivec3 grid;
		layout(location = 1) uniform vec3 range;
		layout(location = 2) uniform mat4 back; // this picture's clip space to the previous one's
		void main() {
			ivec2 p = ivec2(gl_GlobalInvocationID.xy);
			if (p.x >= grid.x || p.y >= grid.y) return;
			uint c = data[grid.z + p.y * ((grid.x + 1) / 2) + p.x / 2] >> (16 * (p.x & 1)) & 65535u;
			float n = range.x, f = range.y;
			if (c == 0u) { imageStore(depth, p, vec4(0.5)); imageStore(motion, p, vec4(0)); return; }
			float z = n * exp2(float(c - 1u) / 65533.0 * log2(range.z / n));
			vec2 at = vec2(p) + 0.5, size = vec2(grid.xy);
			vec4 q = back * vec4((at / size * 2.0 - 1.0) * z, ((f + n) * z - 2.0 * f * n) / (f - n), z);
			vec2 m = q.w > 0.0 ? (q.xy / q.w * 0.5 + 0.5) * size - at : vec2(0);
			imageStore(depth, p, vec4(c == 65535u ? 0.0 : n / z));
			imageStore(motion, p, vec4(clamp(m, -size, size), 0, 0));
		}
	""".trimIndent()) }
	private val back = Matrix4d(); private val m = Matrix4f(); private val floats = FloatArray(16)
	/** Works out depth and movement since [before] of every fourth pixel. Main card, through Minecraft's state tracker. */
	fun motion(buffer: Int, offset: Long, w: Int, h: Int, now: View, farthest: Float, before: View, depthOut: Int, motionOut: Int) {
		back.set(before.clip).translate(now.x - before.x, now.y - before.y, now.z - before.z).mul(Matrix4d(now.clip).invert())
		m.set(back).get(floats)
		if (raw) glUseProgram(motion) else GlStateManager._glUseProgram(motion)
		glBindImageTexture(6, depthOut, 0, false, 0, GL_WRITE_ONLY, GL_R32F)
		glBindImageTexture(7, motionOut, 0, false, 0, GL_WRITE_ONLY, GL_RG16F)
		glBindBufferBase(GL_SHADER_STORAGE_BUFFER, BLOCK, buffer)
		glUniform3i(0, across(w), across(h), (offset / 4).toInt()); glUniform3f(1, now.near, now.far, farthest)
		glUniformMatrix4fv(2, false, floats)
		glDispatchCompute((across(w) + 7) / 8, (across(h) + 7) / 8, 1)
		glMemoryBarrier(GL_ALL_BARRIER_BITS)
	}
	}
}
