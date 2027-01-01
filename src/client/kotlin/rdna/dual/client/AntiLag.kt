package rdna.dual.client

import org.lwjgl.glfw.GLFW
import org.lwjgl.opengl.GL33C.*
import java.util.concurrent.locks.LockSupport
import kotlin.math.max
import kotlin.math.min

/**
 * Starts each frame just before the card is done with the last one, and reads the mouse then, so that no finished work
 * waits in a queue while the picture gets old. The same idea as AMD's Radeon Anti-Lag 2, which has no version for
 * OpenGL: this one is our own and uses nothing of theirs. Render thread only.
 */
object AntiLag {
	private class Frame { val a = glGenQueries(); val b = glGenQueries(); var input = 0L }
	private val frames by lazy { Array(16) { Frame() } }
	private var put = 0L; private var got = 0L
	private var open = false
	private var input = 0L; private var held = false
	/** The card's clock against ours. */
	private var offset = 0L; private var offsetAt = 0L
	private var lastEnd = 0L
	private class Recent(size: Int, val part: Double) {
		private val v = LongArray(size); private var n = 0
		fun add(x: Long) { v[n++ % v.size] = x }
		fun clear() { n = 0 }
		val typical: Long get() { val k = min(n, v.size); return if (k == 0) 0 else v.copyOf(k).also { it.sort() }[(k * part).toInt()] }
	}
	/** How long the card works on a frame, and how long the game needs from reading the mouse to giving the card work. */
	private val work = Recent(15, 0.4); private val lead = Recent(15, 0.7)
	/** Room for what cannot be foreseen. Less of it made pictures 3 ms fresher but cost 5% of the frames instead of 2%, and longer hitches. */
	private const val ROOM = 6_000_000L
	/** From reading the mouse to the finished picture, in milliseconds, typically. */
	var age = 0.0; private set
	var waited = 0.0; private set
	val holding get() = Config.antiLag && usable
	private val usable get() = !LevelFrame.sharing && !FrameGen.on
	private val measuring get() = holding || Config.bench
	/** What it is doing, for the menu. */
	val status get() = if (!Config.antiLag) "Now: off" else if (FrameGen.on) "Rests while extra frames are on" else if (LevelFrame.sharing) "Only fresher mouse while both cards draw"
		else if (age == 0.0) "Measuring" else "Mouse to finished picture %.0f ms".format(age)

	// Benchmark only
	private val ages = ArrayList<Long>(); private var gaps = 0L; private var gapCount = 0; private var waits = 0L
	fun drain(): String {
		val s = ages.sorted()
		val r = if (s.size < 10) "nothing" else "%s, mouse to finished picture p50 %.1f p98 %.1f ms, held %.1f ms, card idle %.2f ms per frame, n %d".format(
			if (Config.antiLag) "on" else "off", s[s.size / 2] / 1e6, s[s.size * 98 / 100] / 1e6, waits / 1e6 / s.size, gaps / 1e6 / max(1, gapCount), s.size)
		ages.clear(); gaps = 0; gapCount = 0; waits = 0
		return r
	}

	private fun forget() { put = 0; got = 0; open = false; lastEnd = 0; held = false; work.clear(); lead.clear(); age = 0.0 }

	private fun synchronize() {
		val now = System.nanoTime()
		if (offset != 0L && now - offsetAt < 2_000_000_000L) return
		offsetAt = now
		var best = Long.MAX_VALUE
		repeat(3) { val a = System.nanoTime(); val g = glGetInteger64(GL_TIMESTAMP); val b = System.nanoTime(); if (b - a < best) { best = b - a; offset = (a + b) / 2 - g } }
	}

	/** Takes in the frames the card has finished. */
	private fun collect() {
		while (got < put) {
			val f = frames[(got % 16).toInt()]
			if (glGetQueryObjecti(f.b, GL_QUERY_RESULT_AVAILABLE) == 0) return
			val a = glGetQueryObjecti64(f.a, GL_QUERY_RESULT) + offset; val b = glGetQueryObjecti64(f.b, GL_QUERY_RESULT) + offset
			got++
			work.add(b - a)
			if (lastEnd != 0L) {
				val gap = max(0L, a - lastEnd)
				gaps += gap; gapCount++
			}
			lastEnd = b
			val old = b - f.input
			age = if (age == 0.0) old / 1e6 else age + (old / 1e6 - age) * 0.05
			if (Config.bench && ages.size < 100_000) ages.add(old)
		}
	}

	/** Before the game does anything for the next frame. */
	fun next() {
		if (!measuring) { if (put != 0L) forget(); if (Config.antiLag) GLFW.glfwPollEvents(); return }
		if (open) { open = false; got = put }
		held = false
		if (holding && put > got && work.typical > 0) {
			val start = System.nanoTime()
			// The card's own word that it is done ends the wait at once, so a wrong guess costs one frame's overlap at most.
			while (true) {
				collect()
				if (put == got || lastEnd == 0L) break
				val now = System.nanoTime()
				var done = lastEnd
				repeat((put - got).toInt()) { done += work.typical }
				val left = done - lead.typical - ROOM - now
				if (left <= 0 || now - start > 100_000_000) break
				held = true
				if (left > 2_500_000) LockSupport.parkNanos(min(left - 2_000_000, 4_000_000)) else { val t = now + min(left, 150_000); while (System.nanoTime() < t) Thread.onSpinWait() }
			}
			val took = System.nanoTime() - start
			waits += took; waited += (took / 1e6 - waited) * 0.05
		}
		// The game last looked at the mouse before the wait.
		if (Config.antiLag) GLFW.glfwPollEvents()
		input = System.nanoTime()
	}
	/** The world is about to be drawn: the first real work for the card. */
	fun begin() {
		if (!measuring) return
		synchronize(); collect()
		if (put - got >= 15) { got = put; lastEnd = 0 }
		val f = frames[(put % 16).toInt()]
		glQueryCounter(f.a, GL_TIMESTAMP); f.input = input; open = true
		lead.add(System.nanoTime() - input)
	}
	/** The frame is complete and about to be shown. */
	fun end() {
		if (!open) { if (put != 0L && put == got) lastEnd = 0; return }
		glQueryCounter(frames[(put % 16).toInt()].b, GL_TIMESTAMP); put++; open = false
	}
}
