package rdna.dual.client

import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.MemoryUtil
import java.lang.Float.intBitsToFloat

/** Repeats Sodium's terrain drawing on the helper card. */
class RawReplay {
	private class Raw(val id: Int, val vao: Int, val stride: Int, val at: IntArray) { var vertices = 0; var indices = 0 }
	private val programs = HashMap<Int, Raw>()
	private var now: Raw? = null
	private var capacity = 2048
	private var counts = MemoryUtil.nmemAllocChecked(capacity * 4L)
	private var bases = MemoryUtil.nmemAllocChecked(capacity * 4L)
	private var offsets = MemoryUtil.nmemAllocChecked(capacity * 8L)

	fun program(key: Int, s: RawSpec) {
		programs.remove(key)?.let { glDeleteProgram(it.id); glDeleteVertexArrays(it.vao) }
		val id = glCreateProgram()
		for ((type, text) in listOf(GL_VERTEX_SHADER to s.vertex, GL_FRAGMENT_SHADER to s.fragment)) {
			val x = glCreateShader(type)
			glShaderSource(x, text); glCompileShader(x)
			if (glGetShaderi(x, GL_COMPILE_STATUS) == 0) error("helper could not compile Sodium's shader: ${glGetShaderInfoLog(x)}")
			glAttachShader(id, x); glDeleteShader(x)
		}
		s.inputs.forEach { (name, at) -> glBindAttribLocation(id, at, name) }
		glLinkProgram(id)
		if (glGetProgrami(id, GL_LINK_STATUS) == 0) error("helper could not link Sodium's shader: ${glGetProgramInfoLog(id)}")
		val at = IntArray((s.uniforms.values.maxOrNull() ?: -1) + 1) { -1 }
		s.uniforms.forEach { (name, main) -> at[main] = glGetUniformLocation(id, name) }
		s.blocks.forEach { (name, binding) -> val i = glGetUniformBlockIndex(id, name); if (i != -1) glUniformBlockBinding(id, i, binding) }
		val v = glCreateVertexArrays()
		for (x in s.attributes) {
			val i = x.name.toInt()
			glEnableVertexArrayAttrib(v, i)
			if (x.kind == 2) glVertexArrayAttribIFormat(v, i, x.count, x.type, x.offset) else glVertexArrayAttribFormat(v, i, x.count, x.type, x.kind == 1, x.offset)
			glVertexArrayAttribBinding(v, i, 0)
		}
		programs[key] = Raw(id, v, s.stride, at)
	}

	fun begin(key: Int) {
		val g = programs[key]
		now = g ?: return
		glUseProgram(g.id); glBindVertexArray(g.vao)
	}
	fun dropped(buffer: Int) { for (g in programs.values) { if (g.vertices == buffer) g.vertices = 0; if (g.indices == buffer) g.indices = 0 } }

	private val m = FloatArray(16)
	fun uniform(a: IntArray, p: Int) {
		val at = now?.at?.getOrNull(a[p + 1]) ?: return
		fun f(i: Int) = intBitsToFloat(a[p + 3 + i])
		when (a[p + 2]) {
			0 -> glUniform1i(at, a[p + 3])
			1 -> glUniform1f(at, f(0))
			2 -> glUniform2f(at, f(0), f(1))
			3 -> glUniform3f(at, f(0), f(1), f(2))
			4 -> glUniform4f(at, f(0), f(1), f(2), f(3))
			16 -> { for (i in 0 until 16) m[i] = f(i); glUniformMatrix4fv(at, false, m) }
		}
	}

	fun draw(a: IntArray, p: Int, vertices: Int, indices: Int, data: Int) {
		val g = now ?: return
		if (vertices == 0 || indices == 0) return
		if (g.vertices != vertices) { glVertexArrayVertexBuffer(g.vao, 0, vertices, 0L, g.stride); g.vertices = vertices }
		if (g.indices != indices) { glVertexArrayElementBuffer(g.vao, indices); g.indices = indices }
		if (data != 0) glBindBufferBase(GL_UNIFORM_BUFFER, a[p + 4], data)
		if (a[p + 5] >= 0) glUniform3f(g.at[a[p + 5]], intBitsToFloat(a[p + 6]), intBitsToFloat(a[p + 7]), intBitsToFloat(a[p + 8]))
		if (a[p + 9] >= 0) glUniform1i(g.at[a[p + 9]], a[p + 10])
		val n = a[p + 11]
		if (n > capacity) {
			capacity = n * 2
			counts = MemoryUtil.nmemReallocChecked(counts, capacity * 4L); bases = MemoryUtil.nmemReallocChecked(bases, capacity * 4L); offsets = MemoryUtil.nmemReallocChecked(offsets, capacity * 8L)
		}
		var q = p + 12
		for (i in 0 until n) {
			MemoryUtil.memPutInt(counts + i * 4L, a[q]); MemoryUtil.memPutInt(bases + i * 4L, a[q + 1])
			MemoryUtil.memPutLong(offsets + i * 8L, (a[q + 2].toLong() and 0xFFFFFFFFL) or (a[q + 3].toLong() shl 32))
			q += 4
		}
		nglMultiDrawElementsBaseVertex(GL_TRIANGLES, counts, GL_UNSIGNED_INT, offsets, n, bases)
	}

	/** Two triangles per four corners, the same list for every chunk; quicker to make here than to send. */
	fun quads(buffer: Int, quads: Int) {
		val size = quads * 24L
		val p = MemoryUtil.nmemAllocChecked(size)
		var q = p
		for (i in 0 until quads) {
			val v = i * 4
			MemoryUtil.memPutInt(q, v); MemoryUtil.memPutInt(q + 4, v + 1); MemoryUtil.memPutInt(q + 8, v + 2)
			MemoryUtil.memPutInt(q + 12, v + 2); MemoryUtil.memPutInt(q + 16, v + 3); MemoryUtil.memPutInt(q + 20, v)
			q += 24
		}
		nglNamedBufferSubData(buffer, 0, size, p)
		MemoryUtil.nmemFree(p)
	}
}
