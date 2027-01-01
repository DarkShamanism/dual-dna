package rdna.dual.client

import net.minecraft.client.Minecraft
import org.lwjgl.glfw.GLFW
import org.lwjgl.opengl.GL45C.*
import kotlin.math.abs

/**
 * Shows the helper's pictures in the middle of the main card's next frame. The main card does its work strictly in order,
 * so shown at the usual moment they would reach the screen right behind the main card's own picture, in pairs.
 */
object Between {
	private var binds = 0; private var target = 0
	private var drawing = false

	// How far through its frame the main card is at each framebuffer change, measured now and then.
	private val queries by lazy { IntArray(400).also { glGenQueries(it) } }
	private var measuring = false; private var measured = 0; private var countdown = 0
	private var progress = DoubleArray(0)

	/** The main card starts a frame. */
	fun begin() {
		drawing = true; binds = 0
		val whole = LevelFrame.timer.lastMs
		val at = if (whole > 0) 1 - Pace.interval / whole else 0.5
		target = progress.indexOfFirst { it >= at }.let { if (it < 0) progress.size else it }
		if (measured > 0) collect()
		if (measured == 0 && --countdown < 0) { countdown = 30; measuring = true; glQueryCounter(queries[0], GL_TIMESTAMP) }
		if (held && at < 0.04) present()
		plan(whole)
	}

	/** With frame generation: at which framebuffer changes to show the waiting pictures. */
	private val moments = ArrayDeque<Int>()
	/** When to show the ones that come after the main card is done with its frame. */
	private val late = ArrayDeque<Long>()
	/** The next of those, 0 without any. */
	val due get() = late.firstOrNull() ?: 0L
	fun showDue() { late.removeFirst(); FrameGen.show() }
	val counts = IntArray(10)
	private fun plan(whole: Double) {
		moments.clear(); late.clear()
		val n = FrameGen.waiting
		if (n == 0) return
		counts[minOf(n, 9)]++
		// Every real picture brings a generated one, so they are half as far apart.
		val sharing = whole > 0 && Pace.interval > 0 && LevelFrame.sharing
		// From this frame of the main card to its next one. Everything has to be shown by then, or the queue and the delay grow.
		val round = if (sharing) Pace.interval / (1 - Pace.share) / whole else 1.0
		val step = if (sharing) minOf(Pace.interval / 2 / whole, round / n) else 1.0 / n
		val start = System.nanoTime()
		var at = LEAD
		for (i in 0 until n) {
			// The card is done before the next frame is due: that time is ours too, but only the clock can tell when.
			if (sharing && at > 0.98) { late.add(start + (minOf(at, round * 0.96) * whole * 1e6).toLong()); at += step; continue }
			// Only a few moments of a frame will do. Each leans on where the one before it went, without drifting off.
			val k = progress.indices.minByOrNull { abs(progress[it] - at) } ?: 0
			moments.add(k)
			at = ((progress.getOrNull(k) ?: at) + step + LEAD + (i + 1) * step) / 2
		}
	}
	/** Room at the start of a frame for the generator to finish, as part of the frame. */
	private const val LEAD = 0.2
	/** The main card is about to draw somewhere else. */
	@JvmStatic fun bind() {
		if (!drawing) return
		binds++
		if (measuring && binds < queries.size - 1) glQueryCounter(queries[binds], GL_TIMESTAMP)
		if (held && binds >= target) present()
		while (moments.isNotEmpty() && binds >= moments.first()) { moments.removeFirst(); FrameGen.show() }
	}
	/** The main card has been given its whole frame. */
	fun end() {
		if (!drawing) return
		drawing = false
		if (measuring) { measured = minOf(binds + 1, queries.size - 1); glQueryCounter(queries[measured], GL_TIMESTAMP); measuring = false }
		if (held) present()
		repeat(moments.size) { FrameGen.show() }
		moments.clear()
	}
	/** For benchmarks: how far through the frame each chance to show a picture comes. */
	fun chances() = progress.map { (it * 100).toInt() }.distinct().joinToString(" ") + "; waiting pictures " + counts.joinToString(" ").also { counts.fill(0) }
	private fun collect() {
		if (glGetQueryObjecti(queries[measured], GL_QUERY_RESULT_AVAILABLE) == 0) return
		val t = LongArray(measured + 1) { glGetQueryObjecti64(queries[it], GL_QUERY_RESULT) }
		val whole = (t.last() - t[0]).toDouble()
		if (whole > 0) progress = DoubleArray(measured) { (t[it] - t[0]) / whole }
		measured = 0
	}

	/** A copy of a finished picture. The game wipes its own at the start of every frame, so waiting ones need a place of their own. */
	private class Kept {
		private var tex = 0; private var fbo = 0; private var w = 0; private var h = 0
		var full = false; private set
		private var direct = false
		private var began = 0L
		/** Puts the picture in the window's own buffer right away, so that only handing it over is left for later. */
		fun place(from: Int, width: Int, height: Int) {
			copy(from, width, height)
			full = true; direct = true; began = LevelFrame.content
		}
		fun keep(texture: Int, width: Int, height: Int) {
			if (w != width || h != height) {
				if (tex != 0) { glDeleteTextures(tex); glDeleteFramebuffers(fbo) }
				tex = glCreateTextures(GL_TEXTURE_2D); fbo = glCreateFramebuffers(); w = width; h = height
				glTextureStorage2D(tex, 1, GL_RGBA8, w, h)
				glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, tex, 0)
			}
			glCopyImageSubData(texture, GL_TEXTURE_2D, 0, 0, 0, 0, tex, GL_TEXTURE_2D, 0, 0, 0, 0, w, h, 1)
			full = true; began = LevelFrame.content
		}
		fun show() {
			if (!full) return
			full = false
			if (direct) { direct = false; swap(began) } else { copy(fbo, w, h); swap(began) }
		}
	}
	/** Shows a picture right now, whatever the game is in the middle of. */
	fun toScreen(fbo: Int, w: Int, h: Int) { copy(fbo, w, h); swap(LevelFrame.content) }
	private fun copy(fbo: Int, w: Int, h: Int) {
		val window = Minecraft.getInstance().window
		val scissor = glIsEnabled(GL_SCISSOR_TEST)
		if (scissor) glDisable(GL_SCISSOR_TEST)
		glBlitNamedFramebuffer(fbo, 0, 0, 0, w, h, 0, 0, window.width, window.height, GL_COLOR_BUFFER_BIT, if (w == window.width && h == window.height) GL_NEAREST else GL_LINEAR)
		Watch.shown(fbo, w, h)
		if (scissor) glEnable(GL_SCISSOR_TEST)
	}
	private fun swap(began: Long) {
		Trace.onScreen(began)
		GLFW.glfwSwapBuffers(Minecraft.getInstance().window.handle())
	}
	private val helpers = Kept()
	private val ours = Kept()
	private val held get() = helpers.full

	/** Keeps the helper's picture for the main card's next frame. */
	fun hold(texture: Int, width: Int, height: Int) { flushHeld(); helpers.keep(texture, width, height) }
	/** Keeps the main card's picture until the next frame has been handed out. */
	fun holdOwn(texture: Int, width: Int, height: Int) { flushHeld(); ours.keep(texture, width, height) }
	/** The same two without the extra copy. Only one picture waits at a time, and nothing else draws to the window meanwhile. */
	fun placeHelpers(from: Int, width: Int, height: Int) { flushHeld(); helpers.place(from, width, height) }
	fun placeOwn(from: Int, width: Int, height: Int) { flushHeld(); ours.place(from, width, height) }
	fun showOwn() = ours.show()
	fun flushHeld() { ours.show(); helpers.show(); FrameGen.flush(); moments.clear(); late.clear() }
	private fun present() = helpers.show()
}
