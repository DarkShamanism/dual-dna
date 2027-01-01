package rdna.dual.client

import com.mojang.blaze3d.opengl.GlStateManager
import net.fabricmc.loader.api.FabricLoader
import org.lwjgl.opengl.GL45C.*
import kotlin.math.pow

/**
 * AMD FSR 1: enlarges a finished picture along its edges, then sharpens it. It needs neither depth nor motion, so it works on what
 * Iris and Distant Horizons leave behind, where FSR 4.1 cannot. Follows the EASU and RCAS steps of AMD's ffx_fsr1.h (MIT licence,
 * Copyright (c) 2021 Advanced Micro Devices, Inc.). Main card, render thread, Minecraft's OpenGL 3.3 context.
 */
object Fsr1 {
	/** Takes the place of FSR 4.1. Goes by what is installed: the second card can fail and leave the game to one card, the shaders stay. */
	val instead by lazy { FabricLoader.getInstance().run { isModLoaded("iris") || isModLoaded("distanthorizons") } }

	private class Picture(val w: Int, val h: Int) {
		val tex = glCreateTextures(GL_TEXTURE_2D); val fbo = glCreateFramebuffers()
		init { glTextureStorage2D(tex, 1, GL_RGBA8, w, h); glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, tex, 0) }
		fun free() { glDeleteFramebuffers(fbo); glDeleteTextures(tex) }
	}
	private var small: Picture? = null
	private var large: Picture? = null
	private fun fit(p: Picture?, w: Int, h: Int): Picture = if (p != null && p.w == w && p.h == h) p else { p?.free(); Picture(w, h) }

	/** Where to unpack the helper's picture before [run]. */
	fun input(w: Int, h: Int): Int = fit(small, w, h).also { small = it }.fbo
	val inputTexture get() = small!!.tex

	private const val VERTEX = """#version 330 core
		void main() { gl_Position = vec4(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0, 0.0, 1.0); }"""

	internal const val EASU = """#version 330 core
		uniform sampler2D src;
		uniform vec2 ratio;
		out vec4 color;
		ivec2 last;
		vec3 at(ivec2 p) { return texelFetch(src, clamp(p, ivec2(0), last), 0).rgb; }
		float luma(vec3 c) { return c.r * 0.5 + c.g + c.b * 0.5; }
		// How strongly, and which way, the picture changes around c; a is above it, b left, d right, e below.
		void edge(inout vec2 dir, inout float len, float w, float a, float b, float c, float d, float e) {
			vec2 slope = vec2(d - b, e - a);
			vec2 steep = max(abs(vec2(d - c, e - c)), abs(vec2(c - b, c - a)));
			vec2 l = clamp(abs(slope) / max(steep, vec2(1.0 / 32768.0)), 0.0, 1.0);
			dir += slope * w;
			len += dot(l * l, vec2(w));
		}
		void tap(inout vec4 sum, vec2 off, vec2 dir, vec2 len, float lob, float clp, vec3 c) {
			vec2 v = vec2(dot(off, dir), dot(off, vec2(-dir.y, dir.x))) * len;
			float d = min(dot(v, v), clp);
			float b = 0.4 * d - 1.0, a = lob * d - 1.0;
			float w = (25.0 / 16.0 * b * b - 9.0 / 16.0) * a * a;
			sum += vec4(c * w, w);
		}
		void main() {
			last = textureSize(src, 0) - 1;
			vec2 pp = gl_FragCoord.xy * ratio - 0.5;
			ivec2 o = ivec2(floor(pp));
			pp -= floor(pp);
			//     b c
			//   e f g h
			//   i j k l
			//     n o
			vec3 b = at(o + ivec2(0, -1)), c = at(o + ivec2(1, -1));
			vec3 e = at(o + ivec2(-1, 0)), f = at(o), g = at(o + ivec2(1, 0)), h = at(o + ivec2(2, 0));
			vec3 i = at(o + ivec2(-1, 1)), j = at(o + ivec2(0, 1)), k = at(o + ivec2(1, 1)), l = at(o + ivec2(2, 1));
			vec3 n = at(o + ivec2(0, 2)), p = at(o + ivec2(1, 2));
			float bL = luma(b), cL = luma(c), eL = luma(e), fL = luma(f), gL = luma(g), hL = luma(h);
			float iL = luma(i), jL = luma(j), kL = luma(k), lL = luma(l), nL = luma(n), pL = luma(p);
			vec2 dir = vec2(0.0); float len = 0.0;
			edge(dir, len, (1.0 - pp.x) * (1.0 - pp.y), bL, eL, fL, gL, jL);
			edge(dir, len, pp.x * (1.0 - pp.y), cL, fL, gL, hL, kL);
			edge(dir, len, (1.0 - pp.x) * pp.y, fL, iL, jL, kL, nL);
			edge(dir, len, pp.x * pp.y, gL, jL, kL, lL, pL);
			float size = dot(dir, dir);
			dir = size < 1.0 / 32768.0 ? vec2(1.0, 0.0) : dir * inversesqrt(size);
			len *= 0.5; len *= len;
			float stretch = dot(dir, dir) / max(abs(dir.x), abs(dir.y));
			vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);
			float lob = 0.5 - 0.29 * len, clp = 1.0 / lob;
			vec4 sum = vec4(0.0);
			tap(sum, vec2(0, -1) - pp, dir, len2, lob, clp, b);
			tap(sum, vec2(1, -1) - pp, dir, len2, lob, clp, c);
			tap(sum, vec2(-1, 1) - pp, dir, len2, lob, clp, i);
			tap(sum, vec2(0, 1) - pp, dir, len2, lob, clp, j);
			tap(sum, vec2(0, 0) - pp, dir, len2, lob, clp, f);
			tap(sum, vec2(-1, 0) - pp, dir, len2, lob, clp, e);
			tap(sum, vec2(1, 1) - pp, dir, len2, lob, clp, k);
			tap(sum, vec2(2, 1) - pp, dir, len2, lob, clp, l);
			tap(sum, vec2(2, 0) - pp, dir, len2, lob, clp, h);
			tap(sum, vec2(1, 0) - pp, dir, len2, lob, clp, g);
			tap(sum, vec2(1, 2) - pp, dir, len2, lob, clp, p);
			tap(sum, vec2(0, 2) - pp, dir, len2, lob, clp, n);
			// No brighter or darker than the four nearest pixels, which would show as rings.
			color = vec4(clamp(sum.rgb / sum.a, min(min(f, g), min(j, k)), max(max(f, g), max(j, k))), 1.0);
		}"""

	internal const val RCAS = """#version 330 core
		uniform sampler2D src;
		uniform float amount;
		out vec4 color;
		void main() {
			ivec2 p = ivec2(gl_FragCoord.xy), last = textureSize(src, 0) - 1;
			vec3 b = texelFetch(src, clamp(p + ivec2(0, -1), ivec2(0), last), 0).rgb, d = texelFetch(src, clamp(p + ivec2(-1, 0), ivec2(0), last), 0).rgb;
			vec3 e = texelFetch(src, p, 0).rgb;
			vec3 f = texelFetch(src, clamp(p + ivec2(1, 0), ivec2(0), last), 0).rgb, h = texelFetch(src, clamp(p + ivec2(0, 1), ivec2(0), last), 0).rgb;
			vec3 lo = min(min(b, d), min(f, h)), hi = max(max(b, d), max(f, h));
			// The strongest sharpening that keeps every channel between black and white.
			vec3 low = min(lo, e) / max(4.0 * hi, vec3(1.0 / 1024.0));
			vec3 high = (1.0 - max(hi, e)) / min(4.0 * lo - 4.0, vec3(-1.0 / 1024.0));
			vec3 l = max(-low, high);
			float lobe = clamp(max(l.r, max(l.g, l.b)), -0.1875, 0.0) * amount;
			color = vec4((lobe * (b + d + f + h) + e) / (4.0 * lobe + 1.0), 1.0);
		}"""

	private fun compile(fragment: String): Int {
		val p = glCreateProgram()
		for ((type, source) in listOf(GL_VERTEX_SHADER to VERTEX, GL_FRAGMENT_SHADER to fragment)) {
			val s = glCreateShader(type)
			glShaderSource(s, source); glCompileShader(s)
			check(glGetShaderi(s, GL_COMPILE_STATUS) != 0) { "FSR 1: " + glGetShaderInfoLog(s) }
			glAttachShader(p, s); glDeleteShader(s)
		}
		glLinkProgram(p)
		check(glGetProgrami(p, GL_LINK_STATUS) != 0) { "FSR 1: " + glGetProgramInfoLog(p) }
		return p
	}
	private val easu by lazy { compile(EASU) }
	private val ratioAt by lazy { glGetUniformLocation(easu, "ratio") }
	private val rcas by lazy { compile(RCAS) }
	private val amountAt by lazy { glGetUniformLocation(rcas, "amount") }
	private val vao by lazy { glGenVertexArrays() }
	private val timer by lazy { GpuTimer() }
	/** GPU time of the last finished upscale. */
	val lastMs get() = timer.lastMs

	/** Enlarges [texture] to fill [fbo]. */
	fun run(texture: Int, w: Int, h: Int, fbo: Int, outW: Int, outH: Int) {
		timer.begin()
		GlStateManager._disableScissorTest(); GlStateManager._colorMask(true, true, true, true)
		GlStateManager._disableBlend(); GlStateManager._disableDepthTest(); GlStateManager._disableCull(); GlStateManager._disableColorLogicOp()
		GlStateManager._polygonMode(GL_FRONT_AND_BACK, GL_FILL)
		GlStateManager._viewport(0, 0, outW, outH)
		GlStateManager._glBindVertexArray(vao)
		GlStateManager._activeTexture(GL_TEXTURE0)
		glBindSampler(0, 0)
		var from = texture
		if (w != outW || h != outH) {
			val mid = fit(large, outW, outH).also { large = it }
			GlStateManager._glUseProgram(easu)
			glUniform2f(ratioAt, w.toFloat() / outW, h.toFloat() / outH)
			draw(from, mid.fbo)
			from = mid.tex
		}
		GlStateManager._glUseProgram(rcas)
		// AMD counts sharpness in halvings. The packs sharpen too, so 0 means a gentle half strength and 1 all of it.
		glUniform1f(amountAt, 2f.pow(Config.sharpness - 1))
		draw(from, fbo)
		GlStateManager._bindTexture(0)
		GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, 0)
		timer.end()
	}
	private fun draw(texture: Int, fbo: Int) {
		GlStateManager._bindTexture(texture)
		GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, fbo)
		glDrawArrays(GL_TRIANGLES, 0, 3)
	}
}
