package rdna.dual.client

/** Benchmark only: when each stage of a helper frame happened, by slot. */
object Trace {
	const val BEGIN = 0; const val SENT = 1; const val ISSUED = 2; const val DRAWN = 3; const val IN_RAM = 4; const val LANDED = 5; const val WANTED = 6; const val SHOWN = 7
	private val names = listOf("sent", "issued", "drawn", "in RAM", "landed", "wanted", "shown")
	private val at = Array(Helper.RING) { LongArray(8) }
	private val rows = ArrayList<LongArray>()
	fun mark(slot: Int, stage: Int) {
		if (!Config.bench) return
		at[slot][stage] = System.nanoTime()
		if (stage == SHOWN) synchronized(rows) { if (rows.size < 100_000) rows.add(at[slot].copyOf()) }
	}
	/** A picture was given up on: says how far it had come, and how long each step took, with the two before it. */
	fun lost(slot: Int) {
		if (!Config.bench) return
		val s = StringBuilder()
		for (k in 2 downTo 0) {
			val a = at[(slot - k + at.size) % at.size]; val b = a[0]
			s.append(if (k == 0) " LOST" else " before").append(names.indices.filter { it < 6 }.joinToString(" ", "[", "]") { i -> if (a[i + 1] < b) "-" else "%.0f".format((a[i + 1] - b) / 1e6) })
		}
		org.slf4j.LoggerFactory.getLogger("dualrdna-bench").info("BENCH lost sent issued drawn ram landed wanted:{} backlog {} KB", s, Helper.backlog / 1024)
	}
	fun drain(): String = synchronized(rows) {
		val r = rows.toList(); rows.clear()
		if (r.size < 10) return ""
		names.indices.joinToString { i -> val v = r.map { (it[i + 1] - it[0]) / 1e6 }.sorted(); "%s %.1f/%.1f/%.1f".format(names[i], v[v.size / 10], v[v.size / 2], v[v.size * 9 / 10]) }
	}

	// When the main card finished each picture for the screen: what the eye gets, unlike the time the game takes per frame.
	private val times = ArrayList<Long>()
	/** One per OpenGL context that shows pictures. */
	class Screen {
		private val queries = IntArray(64).also { org.lwjgl.opengl.GL33C.glGenQueries(it) }
		private var next = 0L; private var read = 0L
		fun mark() {
			if (!Config.bench) return
			while (read < next && (next - read == 64L || org.lwjgl.opengl.GL33C.glGetQueryObjecti(queries[(read % 64).toInt()], org.lwjgl.opengl.GL33C.GL_QUERY_RESULT_AVAILABLE) != 0)) {
				val t = org.lwjgl.opengl.GL33C.glGetQueryObjecti64(queries[(read++ % 64).toInt()], org.lwjgl.opengl.GL33C.GL_QUERY_RESULT)
				synchronized(times) { times.add(t) }
			}
			org.lwjgl.opengl.GL33C.glQueryCounter(queries[(next++ % 64).toInt()], org.lwjgl.opengl.GL33C.GL_TIMESTAMP)
		}
	}
	private val game by lazy { Screen() }
	fun onScreen() = onScreen(LevelFrame.content)
	fun onScreen(began: Long) { Rates.shown(); game.mark(); Recorder.picture(began) }
	fun screenTimes(): String = synchronized(times) {
		val t = times.sorted(); times.clear()
		if (t.size < 10) return ""
		if (FrameGen.on) org.slf4j.LoggerFactory.getLogger("dualrdna-bench").info("BENCH frame gen gaps by place of four: {}", (0..3).joinToString { k -> val g = (1 until t.size).filter { it % 4 == k }.map { (t[it] - t[it - 1]) / 1e6 }.sorted(); "%.1f/%.1f/%.1f".format(g[g.size / 10], g[g.size / 2], g[g.size * 9 / 10]) })
		val d = (1 until t.size).map { (t[it] - t[it - 1]) / 1e6 }.sorted()
		return "10/50/90/99th %.2f %.2f %.2f %.2f ms, %.1f pictures per second".format(d[d.size / 10], d[d.size / 2], d[d.size * 9 / 10], d[d.size * 99 / 100], 1000 / d.average())
	}
	fun forgetScreen() = synchronized(times) { times.clear() }
}
