package rdna.dual.client

import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.MemoryUtil
import rdna.dual.client.tap.TapReplay
import rdna.dual.client.tap.TapReplayBase

/** Repeats recorded work on the helper card. */
interface Player {
	fun run(b: Batch)
	val out: Outbox
}

/** Finished helper pictures on their way out: waits for the card to finish each one, then passes it on. */
class Outbox(private val engine: CopyEngine) {
	private class Flying(val slot: Slot, val fence: Long, val issued: Long)
	private val flying = ArrayDeque<Flying>()
	val idle get() = flying.isEmpty()

	/** Slot [index] with room for [need] bytes. */
	fun slot(index: Int, need: Long): Slot {
		val s = Helper.slots[index]
		if (s.size < need) {
			s.out?.let(engine::free)
			// The old RAM stays allocated: the main card may still be using it. Only enlarging the window gets here.
			s.size = (need + 0xFFFF) and 0xFFFFL.inv()
			s.ram = MemoryUtil.nmemAlignedAllocChecked(0x10000, s.size)
			s.out = engine.region(s.ram, s.size)
		}
		return s
	}
	fun send(s: Slot) {
		Trace.mark(Helper.slots.indexOf(s), Trace.ISSUED)
		flying.addLast(Flying(s, glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0), System.nanoTime()))
		glFlush()
	}
	fun poll(waitNs: Long = 0) {
		while (true) {
			val f = flying.firstOrNull() ?: return
			val r = glClientWaitSync(f.fence, GL_SYNC_FLUSH_COMMANDS_BIT, waitNs)
			if (r == GL_TIMEOUT_EXPIRED) return
			check(r != GL_WAIT_FAILED) { "waiting for the helper card failed" }
			glDeleteSync(f.fence)
			flying.removeFirst()
			val now = System.nanoTime()
			Helper.stages.addAndGet(1, now - f.issued); Helper.stages.incrementAndGet(3)
			Trace.mark(Helper.slots.indexOf(f.slot), Trace.DRAWN)
			Helper.drawn(f.slot)
		}
	}
}

/** With Iris: draws whole frames from recorded OpenGL calls. */
class TapPlayer(override val out: Outbox) : Player, TapReplayBase.Frames {
	private val replay = TapReplay().also { it.frames = this }
	private val timer = GpuTimer().also { Helper.timer = it }
	// Bindings no shader pack reaches, so ours never disturb recorded state.
	private val encoder = PixelCodec.Encoder(95, 20)
	private var small = 0; private var smallFbo = 0; private var fullFbo = glCreateFramebuffers(); private var smallW = 0; private var smallH = 0

	init { glPixelStorei(GL_UNPACK_ALIGNMENT, 1) }
	override fun run(b: Batch) = replay.run(b)
	override fun begin() {}
	override fun firstDraw() = timer.begin()
	override fun reached(mark: Int) { Helper.marked = mark }
	private val kept = Depth.Keep()
	private val packer by lazy { Distances.Packer() }
	private var scene: Distances.Scene? = null
	private var drawnInto = 0
	override fun keep(texture: Int, w: Int, h: Int, format: Int) = kept.copy(texture, w, h, format)
	override fun distances(depth: Int, kept: Boolean, horizon: Int, near: Float, far: Float, horizonNear: Float, horizonFar: Float) {
		drawnInto = depth
		scene = Distances.Scene().also { it.world = if (kept) this.kept.tex else depth; it.kept = kept; it.horizon = horizon; it.near = near; it.far = far; it.horizonNear = horizonNear; it.horizonFar = horizonFar }
	}
	override fun finish(texture: Int, w: Int, h: Int, outW: Int, outH: Int, slot: Int, compact: Boolean) {
		var from = texture
		val job = Helper.slots[slot].scaleJob
		if (job != null || w != outW || h != outH) {
			if (smallW != outW || smallH != outH) {
				if (small != 0) { glDeleteTextures(small); glDeleteFramebuffers(smallFbo) }
				small = glCreateTextures(GL_TEXTURE_2D); smallFbo = glCreateFramebuffers(); smallW = outW; smallH = outH
				glTextureStorage2D(small, 1, GL_RGBA8, outW, outH)
				glNamedFramebufferTexture(smallFbo, GL_COLOR_ATTACHMENT0, small, 0)
			}
			val scissor = glIsEnabled(GL_SCISSOR_TEST)
			glDisable(GL_SCISSOR_TEST)
			glNamedFramebufferTexture(fullFbo, GL_COLOR_ATTACHMENT0, texture, 0)
			if (!LevelFrame.helperScale.draw(job,scene,drawnInto,texture,w,h,smallFbo,outW,outH)) Resolve.blit(fullFbo, 0, w, h, smallFbo, 0, outW, outH)
			if (scissor) glEnable(GL_SCISSOR_TEST)
			from = small
		}
		val s = out.slot(slot, outW.toLong() * outH * 6)
		s.w = outW; s.rows = outH; s.compact = compact; s.tight = compact && Config.tightFrames && Config.nativeTurns
		s.depth = false; s.far = s.sendDistances && scene != null
		val keep = s.keepHere && scene != null
		encoder.run(from, outW, outH, compact, s.tight, s.out!!.glBuffer)
		if (s.far || keep) scene?.let { packer.run(it, drawnInto, outW, outH, s.out!!.glBuffer, s.pixelBytes) }
		if (keep) {
			if (from == texture) glNamedFramebufferTexture(fullFbo, GL_COLOR_ATTACHMENT0, texture, 0)
			s.own.keep(if (from == texture) fullFbo else smallFbo, outW, outH, s.out!!.glBuffer, s.pixelBytes)
		} else s.own.clear()
		scene = null
		glUseProgram(replay.currentProgram())
		timer.end()
		Helper.drawMs = timer.lastMs
		out.send(s)
	}
}
