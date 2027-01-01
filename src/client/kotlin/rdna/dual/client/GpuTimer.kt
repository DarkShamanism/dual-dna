package rdna.dual.client

import org.lwjgl.opengl.GL33C.*

/** Measures a span of GPU work with timestamps, read back a few frames later so it never stalls. */
class GpuTimer {
	private class Slot { val a = glGenQueries(); val b = glGenQueries(); var pending = false }
	private val slots = Array(8) { Slot() }
	private var next = 0
	private var open: Slot? = null
	/** Most recent finished measurement in milliseconds. */
	@Volatile var lastMs = 0.0; private set
	private var sum = 0.0
	private var count = 0

	fun begin() {
		collect()
		val s = slots[next]
		if (s.pending) return
		glQueryCounter(s.a, GL_TIMESTAMP)
		open = s
	}

	fun end() {
		val s = open ?: return
		glQueryCounter(s.b, GL_TIMESTAMP)
		s.pending = true
		open = null
		next = (next + 1) % slots.size
	}

	private fun collect() {
		for (i in slots.indices) {
			val s = slots[(next + i) % slots.size]
			if (!s.pending) continue
			if (glGetQueryObjecti(s.b, GL_QUERY_RESULT_AVAILABLE) == 0) return
			lastMs = (glGetQueryObjecti64(s.b, GL_QUERY_RESULT) - glGetQueryObjecti64(s.a, GL_QUERY_RESULT)) / 1e6
			s.pending = false
			synchronized(this) { sum += lastMs; count++ }
		}
	}

	/** Mean since the last call. */
	fun drainMean(): Double = synchronized(this) {
		val m = if (count == 0) 0.0 else sum / count
		sum = 0.0; count = 0; m
	}
}
