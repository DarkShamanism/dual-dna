package rdna.dual.client

import com.mojang.blaze3d.opengl.GlStateManager
import com.mojang.blaze3d.opengl.GlTexture
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.pipeline.RenderTarget
import org.joml.Matrix4fc
import org.lwjgl.opengl.GL43C.*
import org.lwjgl.system.MemoryUtil

/** A program built outside Minecraft's pipelines. Uniform and block names are paired with the main card's locations. */
class RawSpec(val vertex: String, val fragment: String, val inputs: Map<String, Int>, val attributes: List<Attribute>, val stride: Int, val uniforms: Map<String, Int>, val blocks: Map<String, Int>)

/** Records what Sodium asks of the main card with OpenGL directly. Render thread only. */
object RawMirror {
	private val buffers = HashSet<Int>()
	private val programs = HashSet<Int>()
	private var drawing = false
	private var settings = false
	private var clipped = false
	private var offsetAt = -1; private var timeAt = -1; private var dataAt = 0
	private val locations = HashMap<Int, IntArray>()

	// Buffers

	@JvmStatic fun create(id: Int, size: Long) {
		if (size <= 0) return
		buffers.add(id); Mirror.bufNew(id, size, null)
	}
	@JvmStatic fun delete(id: Int) { if (buffers.remove(id)) Mirror.bufDel(id) }
	@JvmStatic fun write(id: Int, offset: Long, data: Long, size: Long) {
		if (size > 0 && id in buffers) Mirror.bufWrite(id, offset, data, size)
	}
	@JvmStatic fun copy(from: Int, to: Int, read: Long, write: Long, size: Long) {
		// Copies out of upload buffers were already recorded as writes.
		if (from in buffers) Mirror.bufCopy(from, to, read, write, size)
	}
	@JvmStatic fun quads(id: Int, quads: Int) = Mirror.rec { put(Op.QUADS); put(id); put(quads) }

	// Programs

	@JvmStatic fun needsProgram(id: Int) = Mirror.live && id !in programs
	@JvmStatic fun programDeleted(id: Int) { programs.remove(id) }
	@JvmStatic fun program(id: Int, attributes: List<Attribute>, stride: Int) {
		programs.add(id)
		// The shader objects are gone by name but stay attached, so the driver still has their text.
		val shaders = IntArray(8); val n = IntArray(1)
		glGetAttachedShaders(id, n, shaders)
		var vertex = ""; var fragment = ""
		for (i in 0 until n[0]) {
			val text = glGetShaderSource(shaders[i])
			if (glGetShaderi(shaders[i], GL_SHADER_TYPE) == GL_VERTEX_SHADER) vertex = text else fragment = text
		}
		val size = org.lwjgl.BufferUtils.createIntBuffer(1); val type = org.lwjgl.BufferUtils.createIntBuffer(1)
		val inputs = HashMap<String, Int>()
		for (i in 0 until glGetProgrami(id, GL_ACTIVE_ATTRIBUTES)) glGetActiveAttrib(id, i, size, type).let { val at = glGetAttribLocation(id, it); if (at >= 0) inputs[it] = at }
		val uniforms = HashMap<String, Int>()
		for (i in 0 until glGetProgrami(id, GL_ACTIVE_UNIFORMS)) glGetActiveUniform(id, i, size, type).let { val at = glGetUniformLocation(id, it); if (at >= 0) uniforms[it] = at }
		val blocks = HashMap<String, Int>()
		for (i in 0 until glGetProgrami(id, GL_ACTIVE_UNIFORM_BLOCKS)) blocks[glGetActiveUniformBlockName(id, i)] = glGetActiveUniformBlocki(id, i, GL_UNIFORM_BLOCK_BINDING)
		locations[id] = intArrayOf(uniforms["u_RegionOffset"] ?: -1, uniforms["u_CurrentTime"] ?: -1, blocks["ChunkData"] ?: 0)
		Mirror.rec { objects.add(RawSpec(vertex, fragment, inputs, attributes, stride, uniforms, blocks)); put(Op.RAW_PROGRAM); put(id); put(objects.size - 1) }
	}

	// Drawing

	@JvmStatic fun active() = drawing
	@JvmStatic fun begin(id: Int, pipeline: RenderPipeline, target: RenderTarget) {
		val color = (target.colorTexture as GlTexture).glId()
		drawing = Mirror.splitting && Mirror.live
		clipped = drawing && Mirror.isLevel(color)
		if (clipped) {
			GlStateManager._enableScissorTest()
			GlStateManager._scissorBox(Mirror.clipX, 0, 1 shl 15, 1 shl 15)
		} else GlStateManager._disableScissorTest()
		if (Config.profile) Mirror.profile.mark(pipeline.location.path.substringAfterLast('/'))
		if (!drawing) return
		settings = true
		locations[id]!!.let { offsetAt = it[0]; timeAt = it[1]; dataAt = it[2] }
		Mirror.rec {
			put(Op.RAW_BEGIN); put(id); put(Mirror.pipelineId(pipeline)); put(color); put((target.depthTexture as GlTexture?)?.glId() ?: 0)
			put(target.width); put(target.height); put(if (clipped) 1 else 0)
		}
	}
	@JvmStatic fun end() {
		if (clipped) GlStateManager._disableScissorTest()
		drawing = false; settings = false; clipped = false
	}
	@JvmStatic fun texture(unit: Int, id: Int, base: Int, levels: Int, sampler: Int) {
		if (settings) Mirror.rec { put(Op.RAW_TEXTURE); put(unit); put(id); put(base); put(levels); put(sampler) }
	}
	@JvmStatic fun uniform(at: Int, v: Int) { if (settings) Mirror.rec { put(Op.RAW_UNIFORM); put(at); put(0); put(v) } }
	@JvmStatic fun uniform(at: Int, n: Int, x: Float, y: Float, z: Float, w: Float) {
		if (settings) Mirror.rec {
			put(Op.RAW_UNIFORM); put(at); put(n); put(x.toRawBits())
			if (n > 1) put(y.toRawBits()); if (n > 2) put(z.toRawBits()); if (n > 3) put(w.toRawBits())
		}
	}
	private val m = FloatArray(16)
	@JvmStatic fun uniform(at: Int, v: Matrix4fc) {
		if (settings) { v.get(m); Mirror.rec { put(Op.RAW_UNIFORM); put(at); put(16); for (f in m) put(f.toRawBits()) } }
	}

	private var rData = 0; private var rx = 0f; private var ry = 0f; private var rz = 0f; private var rTime = 0
	/** Values of the region about to be drawn. From here on uniforms belong to regions and travel with their draws. */
	@JvmStatic fun region(data: Int, x: Float, y: Float, z: Float, time: Int) { settings = false; rData = data; rx = x; ry = y; rz = z; rTime = time }

	private var draws = IntArray(8192)
	private var n = 0
	private var vertices = 0; private var indices = 0
	@JvmStatic fun open(v: Int, i: Int, max: Int) { vertices = v; indices = i; n = 0; if (draws.size < max * 4) draws = IntArray(max * 4) }
	@JvmStatic fun add(count: Int, base: Int, offset: Long) {
		draws[n] = count; draws[n + 1] = base; draws[n + 2] = offset.toInt(); draws[n + 3] = (offset ushr 32).toInt(); n += 4
	}
	@JvmStatic fun close() {
		if (n > 0) Mirror.rec {
			put(Op.RAW_DRAW); put(vertices); put(indices); put(rData); put(dataAt); put(offsetAt); put(rx.toRawBits()); put(ry.toRawBits()); put(rz.toRawBits())
			put(timeAt); put(rTime); put(this@RawMirror.n / 4); putAll(draws, this@RawMirror.n)
		}
	}
	@JvmStatic fun draw(v: Int, i: Int, counts: Long, bases: Long, offsets: Long, size: Int) {
		open(v, i, size)
		for (k in 0 until size) add(MemoryUtil.memGetInt(counts + k * 4L), MemoryUtil.memGetInt(bases + k * 4L), MemoryUtil.memGetAddress(offsets + k * 8L))
		close()
	}
}
