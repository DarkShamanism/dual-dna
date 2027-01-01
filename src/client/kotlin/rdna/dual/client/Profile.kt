package rdna.dual.client

import org.lwjgl.opengl.GL33C.*
import org.slf4j.LoggerFactory

/** With -Ddualrdna.profile=1, logs GPU time between marks for one frame out of every 400. One instance per context. */
class Profile(private val who: String) {
	private val log = LoggerFactory.getLogger("dualrdna-profile")
	private val labels = ArrayList<String>()
	private val queries = ArrayList<Int>()
	private var frame = 0
	private var active = false
	private var cpu = 0L

	fun frame() {
		if (!Config.profile) return
		frame++
		if (frame % 400 == 20 && labels.isNotEmpty()) report()
		if (frame % 400 == 0) { active = true; cpu = System.nanoTime(); mark("start") }
	}
	fun mark(label: String) {
		if (!active) return
		val q = glGenQueries(); glQueryCounter(q, GL_TIMESTAMP)
		labels.add(label); queries.add(q)
	}
	fun end() { if (active) { mark("end"); active = false; cpu = System.nanoTime() - cpu } }

	private fun report() {
		val t = queries.map { glGetQueryObjecti64(it, GL_QUERY_RESULT) }
		val sums = LinkedHashMap<String, Pair<Double, Int>>()
		for (i in 0 until t.size - 1) { val (a, n) = sums[labels[i]] ?: Pair(0.0, 0); sums[labels[i]] = Pair(a + (t[i + 1] - t[i]) / 1e6, n + 1) }
		log.info("{} scale {} cards {} share {} total {} ms, thread {} ms: {}", who, Config.scale, Config.cards, "%.2f".format(LevelFrame.share), "%.2f".format((t.last() - t.first()) / 1e6), "%.2f".format(cpu / 1e6),
			sums.entries.filter { it.value.first > 0.02 }.joinToString { "%s %.2f (%d)".format(it.key, it.value.first, it.value.second) })
		queries.forEach(::glDeleteQueries); queries.clear(); labels.clear()
	}
}
