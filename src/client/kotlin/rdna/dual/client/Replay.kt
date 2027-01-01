package rdna.dual.client

import org.lwjgl.opengl.EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT
import org.lwjgl.opengl.GL45C.*
import org.slf4j.LoggerFactory
import java.lang.Float.intBitsToFloat

/** Executes command batches on the helper card. Object ids in the stream are the main card's; arrays map them to ours. */
class Replay(override val out: Outbox) : Player {
	private val log = LoggerFactory.getLogger("dualrdna")
	private class Tex(val id: Int, val cube: Boolean, val levels: Int) { var base = -1; var max = -1; val fbos = HashMap<Long, Int>() }
	private class Program(val spec: ProgramSpec, val id: Int, val vao: Int, val binding: IntArray, val kind: IntArray, val texel: IntArray, val texelTex: IntArray)

	private class Table<T : Any> {
		var a = arrayOfNulls<Any>(4096)
		@Suppress("UNCHECKED_CAST") operator fun get(i: Int): T? = if (i < a.size) a[i] as T? else null
		operator fun set(i: Int, v: T?) { if (i >= a.size) a = a.copyOf(maxOf(i + 1, a.size * 2)); a[i] = v }
	}
	private val textures = Table<Tex>()
	private val programs = Table<Program>()
	private var buffers = IntArray(4096)
	private var samplers = IntArray(256)
	private val vaos = HashMap<Any, Int>()

	private var program: Program? = null
	private var boundProgram: Program? = null
	private var vao = -1
	private val vaoVertex = HashMap<Int, Int>(); private val vaoIndex = HashMap<Int, Int>()
	private var clip = false
	private var passW = 0; private var passH = 0

	// Current shared frame
	private var target = 0; private var w = 0; private var h = 0; private var outW = 0; private var outH = 0
	private var split = 0; private var column = 0; private var clipW = 0; private var compact = false; private var slot = 0
	private var stripTex = 0; private var stripFbo = 0; private var stripW = 0; private var stripH = 0
	private val timer = GpuTimer()
	private val profile = Profile("helper")
	private var timed = true

	private val encoder = PixelCodec.Encoder()
	private val packer by lazy { Depth.Packer() }
	private val keep = Depth.Keep()
	private var depth: Tex? = null; private var near = 0f; private var far = 0f
	private val depthOnly = glCreateFramebuffers().also { glNamedFramebufferDrawBuffer(it, GL_NONE) }

	init {
		glEnable(GL_TEXTURE_CUBE_MAP_SEAMLESS)
		glEnable(GL_PROGRAM_POINT_SIZE)
		glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
	}

	private fun fbo(t: Tex, mip: Int, depth: Tex?): Int {
		val key = (depth?.id?.toLong() ?: 0L) shl 8 or mip.toLong()
		return t.fbos.getOrPut(key) {
			val f = glCreateFramebuffers()
			glNamedFramebufferTexture(f, GL_COLOR_ATTACHMENT0, t.id, mip)
			if (depth != null) glNamedFramebufferTexture(f, GL_DEPTH_ATTACHMENT, depth.id, 0)
			val s = glCheckNamedFramebufferStatus(f, GL_DRAW_FRAMEBUFFER)
			if (s != GL_FRAMEBUFFER_COMPLETE) log.warn("helper framebuffer incomplete: {}", s)
			f
		}
	}

	override fun run(b: Batch) {
		val a = b.ints
		var p = 0
		fun long(i: Int) = (a[i].toLong() and 0xFFFFFFFFL) or (a[i + 1].toLong() shl 32)
		while (p < b.n) {
			val at = p
			when (a[p]) {
				Op.TEX_NEW -> {
					val cube = a[p + 2] == 1
					val t = glCreateTextures(if (cube) GL_TEXTURE_CUBE_MAP else GL_TEXTURE_2D)
					// Minecraft may ask for more mip levels than a small texture can have; its own path tolerates that, storage does not.
					val levels = minOf(a[p + 6], 32 - Integer.numberOfLeadingZeros(maxOf(a[p + 4], a[p + 5])))
					glTextureStorage2D(t, levels, a[p + 3], a[p + 4], a[p + 5])
					textures[a[p + 1]] = Tex(t, cube, levels)
					p += 7
				}
				Op.TEX_DEL -> {
					val t = textures[a[p + 1]]
					if (t != null) { t.fbos.values.forEach(::glDeleteFramebuffers); glDeleteTextures(t.id); textures[a[p + 1]] = null }
					p += 2
				}
				Op.TEX_WRITE -> {
					val t = textures[a[p + 1]]!!
					val d = long(p + 9)
					if (a[p + 3] >= t.levels) { }
					else if (t.cube) nglTextureSubImage3D(t.id, a[p + 3], a[p + 4], a[p + 5], a[p + 2] % 6, a[p + 6], a[p + 7], 1, a[p + 8], GL_UNSIGNED_BYTE, d)
					else nglTextureSubImage2D(t.id, a[p + 3], a[p + 4], a[p + 5], a[p + 6], a[p + 7], a[p + 8], GL_UNSIGNED_BYTE, d)
					p += 11
				}
				Op.TEX_COPY -> {
					glCopyImageSubData(textures[a[p + 1]]!!.id, GL_TEXTURE_2D, 0, a[p + 6], a[p + 7], 0, textures[a[p + 2]]!!.id, GL_TEXTURE_2D, 0, a[p + 4], a[p + 5], 0, a[p + 8], a[p + 9], 1)
					p += 10
				}
				Op.BUF_NEW -> {
					val id = a[p + 1]
					val g = glCreateBuffers()
					nglNamedBufferStorage(g, long(p + 2), long(p + 4), GL_DYNAMIC_STORAGE_BIT)
					if (id < buffers.size && buffers[id] != 0) dropBuffer(buffers[id])
					if (id >= buffers.size) buffers = buffers.copyOf(maxOf(id + 1, buffers.size * 2))
					buffers[id] = g
					p += 6
				}
				Op.BUF_DEL -> {
					val g = buffers[a[p + 1]]
					dropBuffer(g)
					buffers[a[p + 1]] = 0
					p += 2
				}
				Op.BUF_WRITE -> { profile.mark("write"); nglNamedBufferSubData(buffers[a[p + 1]], long(p + 2), long(p + 4), long(p + 6)); p += 8 }
				Op.BUF_COPY -> { glCopyNamedBufferSubData(buffers[a[p + 1]], buffers[a[p + 2]], long(p + 3), long(p + 5), long(p + 7)); p += 9 }
				Op.SAMPLER_NEW -> {
					val s = glCreateSamplers()
					glSamplerParameteri(s, GL_TEXTURE_WRAP_S, a[p + 2]); glSamplerParameteri(s, GL_TEXTURE_WRAP_T, a[p + 3])
					glSamplerParameteri(s, GL_TEXTURE_MIN_FILTER, a[p + 4]); glSamplerParameteri(s, GL_TEXTURE_MAG_FILTER, a[p + 5])
					if (a[p + 6] > 1) glSamplerParameterf(s, GL_TEXTURE_MAX_ANISOTROPY_EXT, a[p + 6].toFloat())
					val lod = intBitsToFloat(a[p + 7])
					if (lod >= 0) glSamplerParameterf(s, GL_TEXTURE_MAX_LOD, lod)
					if (a[p + 1] >= samplers.size) samplers = samplers.copyOf(a[p + 1] * 2)
					samplers[a[p + 1]] = s
					p += 8
				}
				Op.SAMPLER_DEL -> { glDeleteSamplers(samplers[a[p + 1]]); p += 2 }
				Op.PROGRAM -> { programs[a[p + 1]] = build(b.objects[a[p + 2]] as ProgramSpec); p += 3 }
				Op.PROGRAMS_CLEAR -> {
					for (i in programs.a.indices) { programs[i]?.let { glDeleteProgram(it.id) }; programs[i] = null }
					program = null; boundProgram = null
					p += 1
				}
				Op.PASS -> {
					profile.mark("pass")
					val f = fbo(textures[a[p + 1]]!!, a[p + 2], if (a[p + 3] == 0) null else textures[a[p + 3]])
					glBindFramebuffer(GL_FRAMEBUFFER, f)
					passW = a[p + 4]; passH = a[p + 5]
					val flags = a[p + 6]
					if (flags and 3 != 0) clearBound(if (flags and 1 != 0) a[p + 7] else null, if (flags and 2 != 0) intBitsToFloat(a[p + 8]) else null)
					clip = flags and 4 != 0
					glViewport(0, 0, passW, passH)
					program = null
					p += 9
				}
				Op.PIPE -> {
					val n = programs[a[p + 1]]
					program = n
					if (n != null) profile.mark(n.spec.name.substringAfterLast('/'))
					if (n != null && n !== boundProgram) { apply(n); boundProgram = n }
					p += 2
				}
				Op.UNIFORM -> {
					val g = program
					if (g != null && a[p + 1] < g.binding.size) {
						val i = a[p + 1]
						when (g.kind[i]) {
							1 -> glBindBufferRange(GL_UNIFORM_BUFFER, g.binding[i], buffers[a[p + 2]], long(p + 3), long(p + 5))
							2 -> { glTextureBuffer(g.texelTex[i], g.texel[i], buffers[a[p + 2]]); glBindTextureUnit(g.binding[i], g.texelTex[i]); glBindSampler(g.binding[i], 0) }
						}
					}
					p += 7
				}
				Op.TEXTURE -> {
					val g = program
					val t = textures[a[p + 2]]
					if (g != null && t != null && a[p + 1] < g.binding.size && g.kind[a[p + 1]] == 3) {
						val unit = g.binding[a[p + 1]]
						bind(unit, t, a[p + 3], a[p + 4], samplers[a[p + 5]])
					}
					p += 6
				}
				Op.SCISSOR -> { scissor(a[p + 1] == 1, a[p + 2], a[p + 3], a[p + 4], a[p + 5]); p += 6 }
				Op.DRAW -> {
					// Time from the first draw: before it the card mostly waits for Minecraft to work out what is visible.
					if (!timed) { timed = true; timer.begin() }
					program?.let { draw(it, a, p) }
					p += 8
				}
				Op.CLEAR -> {
					profile.mark("clear")
					val c = if (a[p + 1] == 0) null else textures[a[p + 1]]
					val d = if (a[p + 3] == 0) null else textures[a[p + 3]]
					val value = intBitsToFloat(a[p + 4])
					if (c != null) {
						glBindFramebuffer(GL_FRAMEBUFFER, fbo(c, 0, d))
						if (a[p + 7] > 0) { glEnable(GL_SCISSOR_TEST); glScissor(a[p + 5], a[p + 6], a[p + 7], a[p + 8]) } else glDisable(GL_SCISSOR_TEST)
						glColorMask(true, true, true, true); glDepthMask(true)
						color(a[p + 2]); glClearDepth(value.toDouble())
						glClear(GL_COLOR_BUFFER_BIT or (if (d != null) GL_DEPTH_BUFFER_BIT else 0))
					} else if (d != null) {
						// glClearTexImage takes over a millisecond at this size; a framebuffer clear is nearly free.
						glBindFramebuffer(GL_FRAMEBUFFER, depthOnly)
						glNamedFramebufferTexture(depthOnly, GL_DEPTH_ATTACHMENT, d.id, 0)
						glDisable(GL_SCISSOR_TEST); glDepthMask(true); glClearDepth(value.toDouble())
						glClear(GL_DEPTH_BUFFER_BIT)
					}
					boundProgram = null
					p += 9
				}
				Op.RAW_PROGRAM -> { raw.program(a[p + 1], b.objects[a[p + 2]] as RawSpec); p += 3 }
				Op.RAW_BEGIN -> {
					val f = fbo(textures[a[p + 3]]!!, 0, if (a[p + 4] == 0) null else textures[a[p + 4]])
					glBindFramebuffer(GL_FRAMEBUFFER, f)
					passW = a[p + 5]; passH = a[p + 6]; clip = a[p + 7] == 1
					glViewport(0, 0, passW, passH); scissor(false, 0, 0, 0, 0)
					val state = programs[a[p + 2]]
					if (state != null) { profile.mark(state.spec.name.substringAfterLast('/')); apply(state) }
					program = null; boundProgram = null; vao = -1
					raw.begin(a[p + 1])
					p += 8
				}
				Op.RAW_TEXTURE -> { textures[a[p + 2]]?.let { bind(a[p + 1], it, a[p + 3], a[p + 4], samplers[a[p + 5]]) }; p += 6 }
				Op.RAW_UNIFORM -> { raw.uniform(a, p); p += 3 + maxOf(1, a[p + 2]) }
				Op.RAW_DRAW -> {
					if (!timed) { timed = true; timer.begin() }
					raw.draw(a, p, buffers[a[p + 1]], buffers[a[p + 2]], buffers[a[p + 3]])
					p += 12 + 4 * a[p + 11]
				}
				Op.KEEP_DEPTH -> {
					val d = textures[a[p + 1]]!!
					keep.copy(d.id, a[p + 2], a[p + 3], a[p + 4])
					depth = d; near = intBitsToFloat(a[p + 5]); far = intBitsToFloat(a[p + 6])
					p += 7
				}
				Op.SAMPLER_BIAS -> { glSamplerParameterf(samplers[a[p + 1]], GL_TEXTURE_LOD_BIAS, intBitsToFloat(a[p + 2])); p += 3 }
				Op.QUADS -> { raw.quads(buffers[a[p + 1]], a[p + 2]); p += 3 }
				Op.FRAME -> {
					target = a[p + 1]; w = a[p + 2]; h = a[p + 3]; outW = a[p + 4]; outH = a[p + 5]
					split = a[p + 6]; column = a[p + 7]; clipW = a[p + 8]; slot = a[p + 9]; compact = a[p + 10] == 1
					timed = false; depth = null; profile.frame()
					p += 11
				}
				Op.FRAME_END -> { finish(); p += 1 }
				else -> error("bad command ${a[p]} at $p of ${b.n}")
			}
			if (Config.debug) {
				val e = glGetError()
				if (e != 0 && errors++ < 10) log.warn("helper GL error 0x{} in command {} args {} pipeline {}", Integer.toHexString(e), a[at], a.copyOfRange(at + 1, p).toList(), program?.spec?.name)
			}
		}
		val e = glGetError()
		if (e != 0 && errors++ < 10) log.warn("helper GL error 0x{} after a batch of {} ints", Integer.toHexString(e), b.n)
		glFlush()
	}
	private var errors = 0
	private val raw = RawReplay()

	private fun dropBuffer(g: Int) {
		glDeleteBuffers(g)
		vaoVertex.values.removeIf { it == g }; vaoIndex.values.removeIf { it == g }
		raw.dropped(g)
	}
	private fun bind(unit: Int, t: Tex, base: Int, levels: Int, sampler: Int) {
		val max = base + levels - 1
		if (t.base != base) { glTextureParameteri(t.id, GL_TEXTURE_BASE_LEVEL, base); t.base = base }
		if (t.max != max) { glTextureParameteri(t.id, GL_TEXTURE_MAX_LEVEL, max); t.max = max }
		glBindTextureUnit(unit, t.id); glBindSampler(unit, sampler)
	}

	private fun color(c: Int) = glClearColor((c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f, (c ushr 24) / 255f)
	private fun clearBound(c: Int?, d: Float?) {
		glDisable(GL_SCISSOR_TEST); glColorMask(true, true, true, true); glDepthMask(true)
		if (c != null) color(c)
		if (d != null) glClearDepth(d.toDouble())
		glClear((if (c != null) GL_COLOR_BUFFER_BIT else 0) or (if (d != null) GL_DEPTH_BUFFER_BIT else 0))
		boundProgram = null
	}
	private fun scissor(on: Boolean, x: Int, y: Int, sw: Int, sh: Int) {
		if (!on && !clip) { glDisable(GL_SCISSOR_TEST); return }
		glEnable(GL_SCISSOR_TEST)
		val x0 = if (on) x else 0
		val x1 = minOf(if (on) x + sw else passW, if (clip) clipW else passW)
		glScissor(x0, if (on) y else 0, maxOf(0, x1 - x0), if (on) maxOf(0, sh) else passH)
	}

	private fun apply(g: Program) {
		val s = g.spec
		glUseProgram(g.id)
		if (s.depthFunc != 0) { glEnable(GL_DEPTH_TEST); glDepthFunc(s.depthFunc) } else glDisable(GL_DEPTH_TEST)
		if (s.cull) glEnable(GL_CULL_FACE) else glDisable(GL_CULL_FACE)
		val bl = s.blend
		if (bl != null) { glEnable(GL_BLEND); glBlendFuncSeparate(bl[0], bl[1], bl[2], bl[3]) } else glDisable(GL_BLEND)
		glPolygonMode(GL_FRONT_AND_BACK, s.polygon)
		glDepthMask(s.writeDepth)
		glColorMask(s.writeColor, s.writeColor, s.writeColor, s.writeAlpha)
		if (s.biasScale == 0f && s.biasConstant == 0f) glDisable(GL_POLYGON_OFFSET_FILL)
		else { glPolygonOffset(s.biasScale, s.biasConstant); glEnable(GL_POLYGON_OFFSET_FILL) }
		if (s.orReverse) { glEnable(GL_COLOR_LOGIC_OP); glLogicOp(GL_OR_REVERSE) } else glDisable(GL_COLOR_LOGIC_OP)
	}

	private fun draw(g: Program, a: IntArray, p: Int) {
		if (vao != g.vao) { glBindVertexArray(g.vao); vao = g.vao }
		if (a[p + 1] != 0) {
			val v = buffers[a[p + 1]]
			if (vaoVertex.put(vao, v) != v) glVertexArrayVertexBuffer(vao, 0, v, 0L, g.spec.stride)
		}
		val base = a[p + 4]; val first = a[p + 5]; val count = a[p + 6]; val inst = a[p + 7]
		if (a[p + 2] == 0) { if (inst > 1) glDrawArraysInstanced(g.spec.mode, base, count, inst) else glDrawArrays(g.spec.mode, base, count); return }
		val i = buffers[a[p + 2]]
		if (vaoIndex.put(vao, i) != i) glVertexArrayElementBuffer(vao, i)
		val offset = first.toLong() * (if (a[p + 3] == GL_UNSIGNED_SHORT) 2 else 4)
		if (inst > 1) glDrawElementsInstancedBaseVertex(g.spec.mode, count, a[p + 3], offset, inst, base)
		else if (base > 0) glDrawElementsBaseVertex(g.spec.mode, count, a[p + 3], offset, base)
		else glDrawElements(g.spec.mode, count, a[p + 3], offset)
	}

	private fun shader(type: Int, source: String, name: String): Int {
		val s = glCreateShader(type)
		glShaderSource(s, source); glCompileShader(s)
		if (glGetShaderi(s, GL_COMPILE_STATUS) == 0) error("helper could not compile $name: ${glGetShaderInfoLog(s)}")
		return s
	}
	private fun build(s: ProgramSpec): Program {
		val id = glCreateProgram()
		val v = shader(GL_VERTEX_SHADER, s.vertex, s.name); val f = shader(GL_FRAGMENT_SHADER, s.fragment, s.name)
		s.attributes.forEachIndexed { i, x -> glBindAttribLocation(id, i, x.name) }
		glAttachShader(id, v); glAttachShader(id, f); glLinkProgram(id)
		glDeleteShader(v); glDeleteShader(f)
		if (glGetProgrami(id, GL_LINK_STATUS) == 0) error("helper could not link ${s.name}: ${glGetProgramInfoLog(id)}")
		val n = (s.names.values.maxOrNull() ?: -1) + 1
		val binding = IntArray(n); val kind = IntArray(n); val texel = IntArray(n); val texelTex = IntArray(n)
		var blocks = 0; var units = 0
		fun block(name: String, index: Int) { val i = s.names[name] ?: return; glUniformBlockBinding(id, index, blocks); binding[i] = blocks++; kind[i] = 1 }
		for (u in s.uniforms) {
			if (u.texel == 0) { val k = glGetUniformBlockIndex(id, u.name); if (k != -1) block(u.name, k) }
			else {
				val loc = glGetUniformLocation(id, u.name); if (loc == -1) continue
				val i = s.names[u.name]!!
				binding[i] = units; kind[i] = 2; texel[i] = u.texel; texelTex[i] = glCreateTextures(GL_TEXTURE_BUFFER)
				glProgramUniform1i(id, loc, units++)
			}
		}
		for (name in s.samplers) {
			val loc = glGetUniformLocation(id, name); if (loc == -1) continue
			val i = s.names[name]!!
			binding[i] = units; kind[i] = 3
			glProgramUniform1i(id, loc, units++)
		}
		for (k in 0 until glGetProgrami(id, GL_ACTIVE_UNIFORM_BLOCKS)) {
			val name = glGetActiveUniformBlockName(id, k)
			val i = s.names[name] ?: continue
			if (kind[i] == 0) block(name, k)
		}
		return Program(s, id, vaos.getOrPut(s.formatKey) { layout(s) }, binding, kind, texel, texelTex)
	}
	private fun layout(s: ProgramSpec): Int {
		val v = glCreateVertexArrays()
		s.attributes.forEachIndexed { i, x ->
			glEnableVertexArrayAttrib(v, i)
			if (x.kind == 2) glVertexArrayAttribIFormat(v, i, x.count, x.type, x.offset)
			else glVertexArrayAttribFormat(v, i, x.count, x.type, x.kind == 1, x.offset)
			glVertexArrayAttribBinding(v, i, 0)
		}
		return v
	}

	/** Shrinks our columns to output size, sends them to RAM, and passes them on. */
	private fun finish() {
		if (stripW != outW || stripH != outH) {
			if (stripTex != 0) { glDeleteTextures(stripTex); glDeleteFramebuffers(stripFbo) }
			stripTex = glCreateTextures(GL_TEXTURE_2D); stripFbo = glCreateFramebuffers()
			stripW = outW; stripH = outH
			glTextureStorage2D(stripTex, 1, GL_RGBA8, stripW, stripH)
			glNamedFramebufferTexture(stripFbo, GL_COLOR_ATTACHMENT0, stripTex, 0)
		}
		glDisable(GL_SCISSOR_TEST); glColorMask(true, true, true, true)
		boundProgram = null
		val t = textures[target]!!
		profile.mark("resolve")
		Resolve.blit(fbo(t, 0, null), 0, column, h, stripFbo, 0, split, outH)
		profile.mark("encode")
		val s = out.slot(slot, outW.toLong() * outH * 6)
		s.w = split; s.rows = outH; s.compact = compact; s.tight = PixelCodec.tight; s.depth = depth != null
		encoder.run(stripTex, split, outH, compact, s.tight, s.out!!.glBuffer)
		depth?.let { packer.run(keep.tex, it.id, split, outH, near, far, s.out!!.glBuffer, PixelCodec.bytes(split, outH, compact, s.tight)) }
		timer.end(); profile.end()
		Helper.drawMs = timer.lastMs
		out.send(s)
	}
}
