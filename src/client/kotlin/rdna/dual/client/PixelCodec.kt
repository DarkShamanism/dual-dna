package rdna.dual.client

import com.mojang.blaze3d.opengl.GlStateManager
import org.lwjgl.opengl.GL45C.*

/**
 * Packs finished pixels for the trip between cards. Every 4 pixels take 12 bytes exactly, or 6 when compact:
 * full-resolution brightness with colour shared by 2x2 pixels, as in video.
 */
object PixelCodec {
	/**
	 * Packs compact pixels twice as small again: 8x8 pixels take 48 bytes, four 4x4 blocks of brightness and two of shared colour.
	 * A block is two ends and sixteen 3-bit steps between them, as in BC4 textures.
	 */
	@JvmField @Volatile var tight = System.getProperty("dualrdna.tight") != "0"

	fun bytes(w: Int, rows: Int, compact: Boolean, tight: Boolean): Long =
		if (compact && tight) (w + 7) / 8 * ((rows + 7) / 8) * 48L else (w + 3) / 4 * 12L * (if (compact) (rows + 1) / 2 else rows)

	private const val TIGHT_ENCODER = """
		#version 450
		layout(local_size_x = 8, local_size_y = 8) in;
		layout(binding = UNIT) uniform sampler2D src;
		layout(binding = BLOCK, std430) writeonly buffer Out { uint data[]; };
		layout(location = 0) uniform ivec2 size;
		void put(int at, float v[16]) {
			float lo = 255.0, hi = 0.0;
			for (int i = 0; i < 16; i++) { lo = min(lo, v[i]); hi = max(hi, v[i]); }
			lo = min(floor(lo + 0.5), 255.0); hi = min(floor(hi + 0.5), 255.0);
			float scale = hi > lo ? 7.0 / (hi - lo) : 0.0;
			uvec2 w = uvec2(uint(lo) | uint(hi) << 8, 0u);
			for (int i = 0; i < 16; i++) {
				uint q = uint(clamp((v[i] - lo) * scale + 0.5, 0.0, 7.0));
				int b = 16 + 3 * i;
				if (b < 32) w.x |= q << b;
				if (b == 31) w.y |= q >> 1;
				if (b >= 32) w.y |= q << (b - 32);
			}
			data[at] = w.x; data[at + 1] = w.y;
		}
		void main() {
			ivec2 cell = ivec2(gl_GlobalInvocationID.xy);
			if (any(greaterThanEqual(cell * 8, size))) return;
			int o = (cell.y * ((size.x + 7) / 8) + cell.x) * 12;
			float co[16], cg[16];
			for (int by = 0; by < 2; by++) for (int bx = 0; bx < 2; bx++) {
				float y[16];
				for (int i = 0; i < 4; i++) {
					ivec2 quad = ivec2(i & 1, i >> 1);
					vec2 mean = vec2(0.0);
					for (int j = 0; j < 4; j++) {
						ivec2 p = quad * 2 + ivec2(j & 1, j >> 1);
						vec3 c = texelFetch(src, min(cell * 8 + ivec2(bx, by) * 4 + p, size - 1), 0).rgb * 255.0;
						y[p.y * 4 + p.x] = (c.r + 2.0 * c.g + c.b) * 0.25;
						mean += vec2((c.r - c.b) * 0.5, (2.0 * c.g - c.r - c.b) * 0.25) * 0.25;
					}
					int k = (by * 2 + quad.y) * 4 + bx * 2 + quad.x;
					co[k] = mean.x + 128.0; cg[k] = mean.y + 128.0;
				}
				put(o + (by * 2 + bx) * 2, y);
			}
			put(o + 8, co); put(o + 10, cg);
		}
	"""

	private fun compile(vararg stages: Pair<Int, String>): Int {
		val p = glCreateProgram()
		for ((type, source) in stages) {
			val s = glCreateShader(type)
			glShaderSource(s, source); glCompileShader(s)
			check(glGetShaderi(s, GL_COMPILE_STATUS) != 0) { "pixel codec: " + glGetShaderInfoLog(s) }
			glAttachShader(p, s); glDeleteShader(s)
		}
		glLinkProgram(p)
		check(glGetProgrami(p, GL_LINK_STATUS) != 0) { "pixel codec: " + glGetProgramInfoLog(p) }
		return p
	}

	/** Runs on the helper card. */
	class Encoder(private val unit: Int = 0, private val block: Int = 0) {
		private val program = compile(GL_COMPUTE_SHADER to """
			#version 450
			layout(local_size_x = 8, local_size_y = 8) in;
			layout(binding = UNIT) uniform sampler2D src;
			layout(binding = BLOCK, std430) writeonly buffer Out { uint data[]; };
			layout(location = 0) uniform ivec2 size;
			layout(location = 1) uniform bool compact_;
			vec3 at(ivec2 p) { return floor(texelFetch(src, min(p, size - 1), 0).rgb * 255.0 + 0.5); }
			float luma(vec3 c) { return (c.r + 2.0 * c.g + c.b) * 0.25; }
			uint b(float v) { return uint(clamp(floor(v + 0.5), 0.0, 255.0)); }
			void main() {
				ivec2 cell = ivec2(gl_GlobalInvocationID.xy);
				int cols = (size.x + 3) / 4;
				if (cell.x >= cols || cell.y >= (compact_ ? (size.y + 1) / 2 : size.y)) return;
				int o = (cell.y * cols + cell.x) * 3;
				if (!compact_) {
					uvec3 a = uvec3(at(ivec2(cell.x * 4, cell.y))), c = uvec3(at(ivec2(cell.x * 4 + 1, cell.y)));
					uvec3 d = uvec3(at(ivec2(cell.x * 4 + 2, cell.y))), e = uvec3(at(ivec2(cell.x * 4 + 3, cell.y)));
					data[o] = a.r | a.g << 8 | a.b << 16 | c.r << 24;
					data[o + 1] = c.g | c.b << 8 | d.r << 16 | d.g << 24;
					data[o + 2] = d.b | e.r << 8 | e.g << 16 | e.b << 24;
					return;
				}
				uint words[2] = uint[2](0u, 0u);
				vec3 mean[2] = vec3[2](vec3(0), vec3(0));
				for (int y = 0; y < 2; y++) for (int x = 0; x < 4; x++) {
					vec3 c = at(ivec2(cell.x * 4 + x, cell.y * 2 + y));
					words[y] |= b(luma(c)) << (8 * x);
					mean[x / 2] += c * 0.25;
				}
				data[o] = words[0]; data[o + 1] = words[1];
				uint chroma = 0u;
				for (int i = 0; i < 2; i++) {
					vec3 m = mean[i];
					chroma |= b((m.r - m.b) * 0.5 + 128.0) << (16 * i) | b((2.0 * m.g - m.r - m.b) * 0.25 + 128.0) << (16 * i + 8);
				}
				data[o + 2] = chroma;
			}
		""".trimIndent().replace("UNIT", "$unit").replace("BLOCK", "$block"))

		private val tightProgram = compile(GL_COMPUTE_SHADER to TIGHT_ENCODER.trimIndent().replace("UNIT", "$unit").replace("BLOCK", "$block"))

		fun run(texture: Int, w: Int, rows: Int, compact: Boolean, tight: Boolean, buffer: Int) {
			val small = compact && tight
			glUseProgram(if (small) tightProgram else program)
			glBindTextureUnit(unit, texture); glBindSampler(unit, 0)
			glBindBufferBase(GL_SHADER_STORAGE_BUFFER, block, buffer)
			glUniform2i(0, w, rows)
			if (small) glDispatchCompute((w + 63) / 64, (rows + 63) / 64, 1)
			else { glUniform1i(1, if (compact) 1 else 0); glDispatchCompute(((w + 3) / 4 + 7) / 8, ((if (compact) (rows + 1) / 2 else rows) + 7) / 8, 1) }
			glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT)
		}
	}

	/** Runs on the main card inside Minecraft's OpenGL 3.3 context, through its state tracker, or [raw] in a context of our own. */
	class Decoder(private val raw: Boolean = false) {
		private val program = compile(GL_VERTEX_SHADER to """
			#version 330 core
			void main() { gl_Position = vec4(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0, 0.0, 1.0); }
		""".trimIndent(), GL_FRAGMENT_SHADER to """
			#version 330 core
			uniform usamplerBuffer data;
			uniform ivec2 size;
			uniform bool compact_;
			uniform bool tight;
			out vec4 color;
			int cols;
			float take(ivec2 cell, int block, ivec2 p) {
				int o = (cell.y * ((size.x + 7) / 8) + cell.x) * 12 + block * 2, b = 16 + 3 * (p.y * 4 + p.x);
				uvec2 w = uvec2(texelFetch(data, o).r, texelFetch(data, o + 1).r);
				uint q = b < 32 ? w.x >> b : w.y >> (b - 32);
				if (b == 31) q |= w.y << 1;
				float lo = float(w.x & 255u), hi = float(w.x >> 8 & 255u);
				return lo + float(q & 7u) * (hi - lo) / 7.0;
			}
			vec2 chroma(ivec2 p) {
				p = clamp(p, ivec2(0), (size + 1) / 2 - 1);
				if (tight) return vec2(take(p / 4, 4, p & 3), take(p / 4, 5, p & 3)) - 128.0;
				uint v = texelFetch(data, (p.y * cols + p.x / 2) * 3 + 2).r >> (16 * (p.x & 1));
				return vec2(v & 255u, v >> 8 & 255u) - 128.0;
			}
			void main() {
				ivec2 p = ivec2(gl_FragCoord.xy);
				cols = (size.x + 3) / 4;
				if (!compact_) {
					int o = (p.y * cols + p.x / 4) * 3, byte = (p.x & 3) * 3;
					uvec3 c;
					for (int i = 0; i < 3; i++) c[i] = texelFetch(data, o + (byte + i) / 4).r >> (8 * ((byte + i) & 3)) & 255u;
					color = vec4(vec3(c) / 255.0, 1.0);
					return;
				}
				float y = tight ? take(p / 8, (p.y & 4) / 2 + (p.x & 4) / 4, p & 3) : float(texelFetch(data, (p.y / 2 * cols + p.x / 4) * 3 + (p.y & 1)).r >> (8 * (p.x & 3)) & 255u);
				ivec2 near = p / 2, side = (p & 1) * 2 - 1;
				vec2 c = (chroma(near) * 9.0 + (chroma(near + ivec2(side.x, 0)) + chroma(near + ivec2(0, side.y))) * 3.0 + chroma(near + side)) / 16.0;
				float t = y - c.y;
				color = vec4(clamp(vec3(t + c.x, y + c.y, t - c.x) / 255.0, 0.0, 1.0), 1.0);
			}
		""".trimIndent())
		private val size = glGetUniformLocation(program, "size")
		private val compactAt = glGetUniformLocation(program, "compact_")
		private val tightAt = glGetUniformLocation(program, "tight")
		private val vao = glGenVertexArrays()
		private val views = HashMap<Int, Int>()

		/** Draws [w] columns of [rows] rows from [buffer] into the left of [fbo]. */
		fun run(buffer: Int, w: Int, rows: Int, compact: Boolean, tight: Boolean, fbo: Int) {
			if (raw) glActiveTexture(GL_TEXTURE0) else GlStateManager._activeTexture(GL_TEXTURE0)
			val view = views.getOrPut(buffer) { glGenTextures() }
			glBindTexture(GL_TEXTURE_BUFFER, view)
			glTexBuffer(GL_TEXTURE_BUFFER, GL_R32UI, buffer)
			glBindSampler(0, 0)
			if (raw) { glBindFramebuffer(GL_FRAMEBUFFER, fbo); glViewport(0, 0, w, rows); glUseProgram(program); glBindVertexArray(vao) }
			else {
				GlStateManager._disableBlend(); GlStateManager._disableDepthTest(); GlStateManager._disableCull(); GlStateManager._disableColorLogicOp()
				GlStateManager._disableScissorTest(); GlStateManager._colorMask(true, true, true, true)
				GlStateManager._polygonMode(GL_FRONT_AND_BACK, GL_FILL)
				GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, fbo)
				GlStateManager._viewport(0, 0, w, rows)
				GlStateManager._glUseProgram(program)
				GlStateManager._glBindVertexArray(vao)
			}
			glUniform2i(size, w, rows); glUniform1i(compactAt, if (compact) 1 else 0); glUniform1i(tightAt, if (compact && tight) 1 else 0)
			glDrawArrays(GL_TRIANGLES, 0, 3)
			if (raw) glBindFramebuffer(GL_FRAMEBUFFER, 0) else GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, 0)
			glBindTexture(GL_TEXTURE_BUFFER, 0)
		}
	}
}
