package rdna.dual.client

import org.lwjgl.glfw.GLFW
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL45C.*
import org.lwjgl.opengl.WGLAMDGPUAssociation.*
import org.lwjgl.system.MemoryUtil
import org.slf4j.LoggerFactory
import rdna.dual.client.tap.TapBase
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** One in-flight helper image: system RAM both cards can address, and where it ends up on the main card. */
class Slot {
	val ready = Semaphore(0)
	var scaleJob: ScaleJob? = null
	var sendDistances = false
	/** The helper generates too, so it keeps this frame in its own memory. */
	var keepHere = false
	val own = Own()
	var ram = 0L; var size = 0L
	/** [local] is the copy in the main card's own memory. */
	var out: CopyEngine.Region? = null; var local = 0
	var w = 0; var rows = 0; var compact = false; var tight = false
	/** Depth for FSR follows the pixels. */
	var depth = false
	val pixelBytes: Long get() = PixelCodec.bytes(w, rows, compact, tight)
	/** Distances for frame generation do too. */
	var far = false
	val bytes: Long get() = pixelBytes + (if (depth) Depth.bytes(w, rows) else 0L) + if (far) Distances.bytes(w, rows) else 0L
	/** Set by the main card once it has finished reading [local]. */
	@Volatile var released = 0L
}

/** A frame the helper drew, kept there for its frame generator with the distances. Drawing and generating share these between their contexts. */
class Own {
	var tex = 0; private set
	var distances = 0; private set
	private var fbo = 0; private var w = 0; private var h = 0; private var size = 0L
	/** Set once the card has finished the copy. */
	@Volatile var fence = 0L; private set
	/** Changes when the place is used again, 0 without anything in it. */
	@Volatile var number = 0L; private set
	fun clear() { number = 0 }
	/** On the helper's drawing thread. [far] holds the packed distances from [offset] on. */
	fun keep(from: Int, width: Int, height: Int, far: Int, offset: Long) {
		number = 0
		val need = Distances.bytes(width, height)
		if (w != width || h != height) {
			glDeleteTextures(tex); if (fbo == 0) fbo = glCreateFramebuffers()
			w = width; h = height
			tex = glCreateTextures(GL_TEXTURE_2D); glTextureStorage2D(tex, 1, GL_RGBA8, w, h)
			glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, tex, 0)
		}
		if (size != need) { glDeleteBuffers(distances); distances = glCreateBuffers(); glNamedBufferStorage(distances, need, 0); size = need }
		val scissor = glIsEnabled(GL_SCISSOR_TEST)
		if (scissor) glDisable(GL_SCISSOR_TEST)
		glBlitNamedFramebuffer(from, fbo, 0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST)
		if (scissor) glEnable(GL_SCISSOR_TEST)
		glCopyNamedBufferSubData(far, distances, offset, 0, need)
		if (fence != 0L) glDeleteSync(fence)
		fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
		number = ++count
	}
	private companion object { var count = 0L }
}

/** Owns the second card's OpenGL context and the threads that feed it. */
object Helper {
	private val log = LoggerFactory.getLogger("dualrdna")
	/** Frames that can be under way or on screen at once. */
	const val RING = 16
	private val queue = LinkedBlockingQueue<Batch>()
	/** Bytes recorded that the helper has not worked through yet. New terrain can put it seconds behind, over a slow link. */
	private val waiting = AtomicLong()
	private const val MOST = 1L shl 30
	val backlog get() = waiting.get()
	private val free = ConcurrentLinkedQueue<Batch>()
	private val downloads = ArrayBlockingQueue<Slot>(16)
	private val uploads = ArrayBlockingQueue<Slot>(16)
	val slots = Array(RING) { Slot() }
	@Volatile var failed = false; private set
	/** Last [rdna.dual.client.tap.TapBase.mark] the helper has worked through. */
	@Volatile var marked = 0
	@Volatile var timer: GpuTimer? = null
	var mainName = "?"; private set
	var name = "?"; private set
	/** Why the second card is not in use. */
	var reason = "unavailable, see the log"; private set
	var gpuId = 0; private set
	private var context = 0L
	/** For the frame generator, 0 if it could not be made to share with [context]. */
	var frames = 0L; private set
	private var uploadWindow = 0L
	/** Helper GPU time per frame, the copy to RAM, and the copy from there to the main card. */
	@Volatile var drawMs = 0.0; @Volatile var downloadMs = 0.0; @Volatile var uploadMs = 0.0

	/** Benchmark sums in nanoseconds: issuing commands, image issued to landed, idle. */
	val stages = java.util.concurrent.atomic.AtomicLongArray(4)

	/** Call with Minecraft's context current, before it creates any resources. */
	fun start(): Boolean {
		if (!Config.enabled) { reason = "turned off in the settings"; return false }
		val clash = Config.clash
		if (clash.isNotEmpty()) { reason = "not supported together with ${clash.joinToString()} yet"; log.warn("Staying on one card: {}", reason); return false }
		try {
			mainName = glGetString(GL_RENDERER) ?: "?"
			val wgl = GL.getCapabilitiesWGL()
			if (!wgl.WGL_AMD_gpu_association) { log.info("No WGL_AMD_gpu_association, staying on one card"); return false }
			val ids = IntArray(8)
			val n = wglGetGPUIDsAMD(ids)
			val id = (0 until n).map { ids[it] }.firstOrNull { gpuName(it).isNotEmpty() && gpuName(it) != mainName }
			if (id == null) { log.info("Only one card found ({}), staying on it", mainName); return false }
			name = gpuName(id)
			gpuId = id
			context = wglCreateAssociatedContextAttribsAMD(id, 0L, intArrayOf(0x2091, 4, 0x2092, 6, 0x9126, 1, 0))
			check(context != 0L) { "could not create a context on $name" }
			// Made before the other one is in use on its own thread. They share what the helper draws.
			frames = wglCreateAssociatedContextAttribsAMD(id, context, intArrayOf(0x2091, 4, 0x2092, 6, 0x9126, 1, 0))
			if (frames == 0L) log.warn("The helper's contexts cannot share, so its own frames are sent back to it for frame generation")
			val main = GLFW.glfwGetCurrentContext()
			GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE)
			uploadWindow = GLFW.glfwCreateWindow(16, 16, "DualRDNA upload", 0L, main)
			GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_TRUE)
			check(uploadWindow != 0L) { "could not create the upload context" }
			Remote.open()
			thread("DualRDNA helper", ::renderLoop)
			thread("DualRDNA upload", ::uploadLoop)
			log.info("Main card: {}. Helper card: {}", mainName, name)
			return true
		} catch (e: Throwable) {
			log.error("Second card unavailable, staying on one", e)
			return false
		}
	}
	private fun gpuName(id: Int): String {
		val b = MemoryUtil.memCalloc(256)
		try { wglGetGPUInfoAMD(id, WGL_GPU_RENDERER_STRING_AMD, GL_UNSIGNED_BYTE, b); return MemoryUtil.memASCII(MemoryUtil.memAddress(b)) }
		finally { MemoryUtil.memFree(b) }
	}
	private fun thread(name: String, body: () -> Unit) = Thread({
		try { body() } catch (e: InterruptedException) { } catch (e: Throwable) {
			log.error("{} thread stopped, continuing on one card", name, e)
			failed = true
			queue.clear()
			slots.forEach { it.ready.release(100) }
		}
	}, name).apply { isDaemon = true; start() }

	private val spare = AtomicInteger()
	/** For benchmarks: time spent waiting because of [MOST], and the largest [backlog]. */
	var heldUp = 0L; var peak = 0L
	fun freeBatch(): Batch = free.poll()?.also { spare.decrementAndGet() } ?: Batch()
	/** Waits only when the helper is so far behind that memory would run out. */
	fun submit(b: Batch) {
		if (waiting.get() > MOST) { val t = System.nanoTime(); while (!failed && waiting.get() > MOST) Thread.sleep(1); heldUp += System.nanoTime() - t }
		peak = maxOf(peak, waiting.get())
		if (failed) return
		waiting.addAndGet(size(b)); queue.add(b)
	}
	private fun size(b: Batch) = b.bytes + b.n * 4L

	private fun renderLoop() {
		check(wglMakeAssociatedContextCurrentAMD(context)) { "could not activate the helper context" }
		GL.createCapabilities()
		log.info("Helper context: {} / {}", glGetString(GL_RENDERER), glGetString(GL_VERSION))
		val engine = CopyEngine(name)
		thread("DualRDNA download") {
			while (true) {
				val s = downloads.take()
				val t = System.nanoTime()
				if (Config.copy) engine.copy(s.out!!, s.bytes, toRam = true)
				downloadMs = (System.nanoTime() - t) / 1e6
				Trace.mark(slots.indexOf(s), Trace.IN_RAM)
				uploads.put(s)
			}
		}
		val out = Outbox(engine)
		val replay: Player = if (TapBase.on) TapPlayer(out) else Replay(out)
		while (true) {
			// Keep drawing while earlier frames finish on the GPU; hand each on as soon as it is drawn.
			// With shaders, waiting inside OpenGL would hold up the next frame: the driver rounds short waits up to milliseconds.
			out.poll()
			val t0 = System.nanoTime()
			val b = if (out.idle) queue.take().also { stages.addAndGet(2, System.nanoTime() - t0) } else if (TapBase.on) queue.poll(100, TimeUnit.MICROSECONDS) ?: continue
				else queue.poll() ?: run { out.poll(200_000); null } ?: continue
			val t1 = System.nanoTime()
			replay.run(b)
			stages.addAndGet(0, System.nanoTime() - t1)
			waiting.addAndGet(-size(b))
			b.reset()
			if (spare.get() < 64) { spare.incrementAndGet(); free.add(b) } else b.free()
		}
	}
	/** Called on the helper thread once the helper card has finished drawing and packing a frame. */
	fun drawn(s: Slot) { drawnAt = System.nanoTime(); drawnFrames++; downloads.put(s) }
	@Volatile private var drawnAt = 0L; @Volatile private var drawnFrames = 0L
	private var sentAt = 0L; private var sentFrames = 0L
	/** A whole frame is on its way to the helper. Render thread. */
	fun sent() { sentAt = System.nanoTime(); sentFrames++ }
	/** About how many milliseconds of drawing the helper still has before it. */
	fun busyFor(): Double {
		val n = sentFrames - drawnFrames
		if (n <= 0 || drawMs <= 0) return 0.0
		val since = if (n > 1) drawnAt else maxOf(sentAt, drawnAt)
		return (n - 1) * drawMs + maxOf(0.0, drawMs - (System.nanoTime() - since) / 1e6)
	}

	private fun uploadLoop() {
		GLFW.glfwMakeContextCurrent(uploadWindow)
		GL.createCapabilities()
		val engine = CopyEngine(mainName)
		val regions = arrayOfNulls<CopyEngine.Region>(slots.size)
		val pinned = LongArray(slots.size)
		log.info("Copy engine ready on {}", mainName)
		while (true) {
			val s = uploads.take()
			val t = System.nanoTime()
			val i = slots.indexOf(s)
			val done = s.released
			if (done != 0L) { glClientWaitSync(done, 0, 1_000_000_000L); glDeleteSync(done); s.released = 0L }
			if (pinned[i] != s.ram) {
				regions[i]?.let(engine::free)
				regions[i] = engine.region(s.ram, s.size).also { s.local = it.glBuffer }
				pinned[i] = s.ram
			}
			if (Config.copy) engine.copy(regions[i]!!, s.bytes, toRam = false)
			uploadMs = (System.nanoTime() - t) / 1e6
			Pace.landed(i); Trace.mark(i, Trace.LANDED)
			s.ready.release()
		}
	}
}
