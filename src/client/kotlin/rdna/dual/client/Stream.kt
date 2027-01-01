package rdna.dual.client

import org.lwjgl.system.MemoryUtil

/** Operation codes of the command stream sent to the helper card. */
object Op {
	const val TEX_NEW = 1; const val TEX_DEL = 2; const val TEX_WRITE = 3; const val TEX_COPY = 4
	const val BUF_NEW = 5; const val BUF_DEL = 6; const val BUF_WRITE = 7; const val BUF_COPY = 8
	const val SAMPLER_NEW = 9; const val SAMPLER_DEL = 10
	const val PROGRAM = 11; const val PROGRAMS_CLEAR = 12
	const val PASS = 13; const val PIPE = 14; const val UNIFORM = 15; const val TEXTURE = 16
	const val SCISSOR = 17; const val DRAW = 18; const val CLEAR = 19
	const val FRAME = 20; const val FRAME_END = 21
	// Sodium's own OpenGL
	const val RAW_PROGRAM = 22; const val RAW_BEGIN = 23; const val RAW_TEXTURE = 24; const val RAW_UNIFORM = 25; const val RAW_DRAW = 26; const val QUADS = 27
	// FSR
	const val KEEP_DEPTH = 28; const val SAMPLER_BIAS = 29
}

/** A run of commands plus the bytes they refer to. Byte blocks never move, so addresses stay valid until reset. */
class Batch {
	@JvmField var ints = IntArray(1 shl 15)
	@JvmField var n = 0
	@JvmField val objects = ArrayList<Any>()
	private val blocks = ArrayList<Long>()
	private val large = ArrayList<Long>()
	private var used = 0
	private var offset = 0L
	var bytes = 0L; private set

	fun put(v: Int) {
		if (n == ints.size) ints = ints.copyOf(n * 2)
		ints[n++] = v
	}
	fun putAll(v: IntArray, count: Int) {
		if (n + count > ints.size) ints = ints.copyOf(maxOf(n + count, n * 2))
		System.arraycopy(v, 0, ints, n, count); n += count
	}
	fun putLong(v: Long) { put(v.toInt()); put((v ushr 32).toInt()) }

	fun alloc(len: Long): Long {
		bytes += len
		if (len > BLOCK / 4) return MemoryUtil.nmemAllocChecked(len).also { large.add(it) }
		if (used == 0 || offset + len > BLOCK) {
			if (used == blocks.size) blocks.add(MemoryUtil.nmemAllocChecked(BLOCK))
			used++; offset = 0
		}
		val p = blocks[used - 1] + offset
		offset += (len + 15) and 15L.inv()
		return p
	}

	fun reset() {
		n = 0; objects.clear(); used = 0; offset = 0; bytes = 0
		large.forEach(MemoryUtil::nmemFree); large.clear()
	}
	fun free() { reset(); blocks.forEach(MemoryUtil::nmemFree); blocks.clear() }
	private companion object { const val BLOCK = 1L shl 20 }
}

/** Everything the helper needs to build a pipeline without touching Minecraft's classes from its thread. */
class ProgramSpec(
	val name: String, val vertex: String, val fragment: String,
	val attributes: List<Attribute>, val stride: Int, val formatKey: Any,
	val uniforms: List<UniformSpec>, val samplers: List<String>,
	val mode: Int, val depthFunc: Int, val cull: Boolean, val blend: IntArray?, val polygon: Int,
	val writeDepth: Boolean, val writeColor: Boolean, val writeAlpha: Boolean,
	val biasScale: Float, val biasConstant: Float, val orReverse: Boolean,
	val names: Map<String, Int>,
)
class Attribute(val name: String, val count: Int, val type: Int, val kind: Int, val offset: Int)
/** texel = 0 for a uniform block, otherwise the texel buffer's internal format. */
class UniformSpec(val name: String, val texel: Int)
