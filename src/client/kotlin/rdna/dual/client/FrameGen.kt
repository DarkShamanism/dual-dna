package rdna.dual.client

import net.fabricmc.loader.api.FabricLoader
import org.lwjgl.opengl.EXTSemaphore.*
import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.JNI
import org.lwjgl.system.MemoryStack.stackPush
import org.lwjgl.system.MemoryUtil.*
import org.lwjgl.system.SharedLibrary
import org.lwjgl.system.windows.WindowsLibrary
import org.lwjgl.vulkan.*
import org.lwjgl.vulkan.VK13.*
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import kotlin.math.abs

/**
 * One AMD frame generator per card. Each instance stays on the thread owning its OpenGL context.
 */
class Generator(private val remote: Boolean = false) {
	private val log = LoggerFactory.getLogger("dualrdna")
	var problem: String? = null; private set
	var provider = "not started"; private set
	/** Needs the recorded frames of Iris or Distant Horizons: those have the places in a frame where a picture can be shown. */
	var on = false; private set
	/** Card time of the last finished picture. */
	var lastMs = 0.0; private set
	/** Since the last call to [drain]. */
	private var made = 0; private var real = 0

	/** Everything one picture needs, so the next ones can be prepared while the card still works on it. */
	private class Work(val vk: Vulkan, val i: Int, w: Int, h: Int, dw: Int, dh: Int, val commands: VkCommandBuffer) {
		/** With the menus and bars, and before them. */
		val color = vk.image(VK_FORMAT_R8G8B8A8_UNORM, GL_RGBA8, w, h); val world = vk.image(VK_FORMAT_R8G8B8A8_UNORM, GL_RGBA8, w, h)
		val depth = vk.image(VK_FORMAT_R32_SFLOAT, GL_R32F, Distances.across(dw), Distances.across(dh))
		val motion = vk.image(VK_FORMAT_R16G16_SFLOAT, GL_RG16F, Distances.across(dw), Distances.across(dh))
		val out = vk.image(VK_FORMAT_R8G8B8A8_UNORM, GL_RGBA8, w, h)
		val inputs = listOf(color, world, depth, motion); val all = inputs + out
		val fence: Long; val start: Pair<Long, Int>; val done: Pair<Long, Int>
		/** The card has work under way that OpenGL has not waited for yet. */
		var running = false; var used = false
		init {
			stackPush().use { st ->
				val lp = st.mallocLong(1)
				vk.ok(vkCreateFence(vk.device, VkFenceCreateInfo.calloc(st).`sType$Default`(), null, lp), "fence")
				fence = lp[0]; start = vk.semaphore(st); done = vk.semaphore(st)
			}
		}
		fun await() {
			if (!running) return
			running = false
			stackPush().use { st -> glWaitSemaphoreEXT(done.second, st.mallocInt(0), textures(st), layouts(st)) }
		}
		fun textures(st: org.lwjgl.system.MemoryStack) = st.ints(*IntArray(all.size) { all[it].gl })
		fun layouts(st: org.lwjgl.system.MemoryStack) = st.ints(*IntArray(all.size) { GL_LAYOUT_GENERAL_EXT })
		fun free() {
			all.forEach(vk::free)
			vkDestroyFence(vk.device, fence, null)
			for (s in listOf(start, done)) { glDeleteSemaphoresEXT(s.second); vkDestroySemaphore(vk.device, s.first, null) }
		}
	}
	private class Shot(val work: Work, val generated: Boolean)

	@Volatile private var vk: Vulkan? = null
	private var pool = 0L; private var queries = 0L
	private lateinit var commands: Array<VkCommandBuffer>
	private var ffxCreate = 0L; private var ffxDestroy = 0L; private var ffxDispatch = 0L; private var ffxQuery = 0L; private var ffxConfigure = 0L
	private val context = nmemCallocChecked(1, 8)
	private val configure = nmemCallocChecked(1, 144); private val prepare = nmemCallocChecked(1, 232); private val generate = nmemCallocChecked(1, 312)
	private var works = emptyList<Work>()
	private var w = 0; private var h = 0
	/** Size the world was drawn at, or sent from the helper. */
	private var drawnW = 0; private var drawnH = 0
	private var next = 0
	private var frame = 0L
	private val shots = ArrayDeque<Shot>()
	val waiting get() = shots.size

	private val motion by lazy { Distances.Motion(remote) }
	private val seen = View(); private var seenAt = 0L
	private val view = View()
	/** A new world picture is in the current [Work], with depth and motion. */
	private var fresh = false

	private val COUNT = if (remote) 2 else 6
	/** For testing: pretends the card failed at this picture. */
	private val failAt = if (Config.bench) java.lang.Long.getLong("dualrdna.fgfail", 0L) else 0L

	/** Work that can take many seconds the first time, kept off the render thread. */
	private var job: CompletableFuture<Void>? = null
	private fun aside(work: () -> Unit) { job = CompletableFuture.runAsync({ work() }) { Thread(it, "DualRDNA frame generation").apply { isDaemon = true; start() } } }

	/** Which of AMD's generators to use, by the first digit of its version. 0 leaves it to AMD. */
	private var major = 0
	/**
	 * Call before every world frame. [wanted] says whether it may run, the sizes are the window's and the drawn world's.
	 * True once everything is ready; until then the game goes on without it.
	 */
	fun prepare(enabled: Boolean, wanted: Boolean, w: Int, h: Int, dw: Int, dh: Int, version: Int = 0): Boolean {
		on = false; fresh = false
		if (problem != null || !wanted && enabled) return false
		try {
			job?.let { if (!it.isDone) return false; job = null; it.get() }
			if (!enabled) { if (shots.isEmpty()) release(); return false }
			val vk = vk ?: glGetString(GL_RENDERER)!!.let { card -> aside { synchronized(AmdLifecycle) { vk = start(card) } }; return false }
			if (works.isEmpty() || w != this.w || h != this.h || dw != drawnW || dh != drawnH || version != major) {
				release()
				major = version
				this.w = w; this.h = h; drawnW = dw; drawnH = dh
				images(vk)
				aside { synchronized(AmdLifecycle) { create(vk) } }
				return false
			}
			on = true
		} catch (e: Throwable) {
			fail((e as? java.util.concurrent.ExecutionException)?.cause ?: e)
		}
		return on
	}
	/** Ends it until the game restarts. What it holds stays: the card may still be using it, and waiting for that could take forever. */
	private fun fail(e: Throwable) {
		log.error("Frame generation unavailable, continuing without it", e)
		problem = e.message ?: e.toString()
		on = false; fresh = false; shots.clear()
	}

	private fun start(card: String): Vulkan {
		val dir = FabricLoader.getInstance().gameDir.resolve("dualrdna").resolve("framegen-4.0.2")
		Files.createDirectories(dir)
		val files = listOf("amd_fidelityfx_framegeneration_vk.dll", "amd_fidelityfx_loader_vk.dll", "LICENSE-AMD-FidelityFX.md").map { name ->
			val to = dir.resolve(name)
			val bytes = FrameGen::class.java.getResourceAsStream("/fsr/$name")!!.use { it.readBytes() }
			if (!Files.exists(to) || !Files.readAllBytes(to).contentEquals(bytes)) Files.write(to, bytes)
			to.toAbsolutePath().toString()
		}
		// Loaded first so AMD's loader finds it by name.
		WindowsLibrary(files[0])
		val library: SharedLibrary = WindowsLibrary(files[1])
		fun entry(name: String) = library.getFunctionAddress(name).also { check(it != 0L) { "$name missing from AMD's library" } }
		ffxCreate = entry("ffxCreateContext"); ffxDestroy = entry("ffxDestroyContext"); ffxDispatch = entry("ffxDispatch"); ffxQuery = entry("ffxQuery"); ffxConfigure = entry("ffxConfigure")
		val vk = Vulkan(card)
		stackPush().use { st ->
			val lp = st.mallocLong(1); val pp = st.mallocPointer(COUNT)
			vk.ok(vkCreateCommandPool(vk.device, VkCommandPoolCreateInfo.calloc(st).`sType$Default`().queueFamilyIndex(vk.family).flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT), null, lp), "pool")
			pool = lp[0]
			vk.ok(vkCreateQueryPool(vk.device, VkQueryPoolCreateInfo.calloc(st).`sType$Default`().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(COUNT * 2), null, lp), "timer")
			queries = lp[0]
			vk.ok(vkAllocateCommandBuffers(vk.device, VkCommandBufferAllocateInfo.calloc(st).`sType$Default`().commandPool(pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(COUNT), pp), "commands")
			commands = Array(COUNT) { VkCommandBuffer(pp[it], vk.device) }
		}
		return vk
	}

	private fun resource(p: Long, x: Vulkan.Image, format: Int, out: Boolean) {
		memPutAddress(p, x.vk)
		memPutInt(p + 8, 2); memPutInt(p + 12, format); memPutInt(p + 16, x.w); memPutInt(p + 20, x.h); memPutInt(p + 24, 1); memPutInt(p + 28, 1)
		memPutInt(p + 32, 0); memPutInt(p + 36, if (out) 2 else 0); memPutInt(p + 40, if (out) 2 else 4)
	}

	private fun images(vk: Vulkan) {
		works = List(COUNT) { Work(vk, it, w, h, drawnW, drawnH, commands[it]) }
		stackPush().use { st ->
			val c = commands[0]
			vk.ok(vkBeginCommandBuffer(c, VkCommandBufferBeginInfo.calloc(st).`sType$Default`()), "begin")
			for (x in works) vk.barrier(st, c, x.all, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL)
			vk.ok(vkEndCommandBuffer(c), "end")
			vk.ok(vkQueueSubmit(vk.queue, VkSubmitInfo.calloc(st).`sType$Default`().pCommandBuffers(st.pointers(c)), VK_NULL_HANDLE), "submit")
			vk.ok(vkQueueWaitIdle(vk.queue), "image setup")
		}
	}
	/** The id AMD's library gives the wanted version, null if this card does not have it. */
	private fun choice(st: org.lwjgl.system.MemoryStack, vk: Vulkan): Long? {
		// ffxQueryDescGetVersions: what for, device, how many, ids, names
		val device = st.ncalloc(8, 1, 24)
		memPutAddress(device, vk.device.address()); memPutAddress(device + 8, vk.physical.address())
		memPutAddress(device + 16, VK.getFunctionProvider().getFunctionAddress("vkGetDeviceProcAddr"))
		val count = st.ncalloc(8, 1, 8); val query = st.ncalloc(8, 1, 56)
		memPutLong(query, 4L); memPutLong(query + 16, 0x20001L); memPutAddress(query + 24, device); memPutAddress(query + 32, count)
		if (JNI.callPPI(0L, query, ffxQuery) != 0) return null
		val n = memGetLong(count).toInt()
		if (n !in 1..32) return null
		val names = st.ncalloc(8, n, 8); val ids = st.ncalloc(8, n, 8)
		memPutAddress(query + 40, ids); memPutAddress(query + 48, names)
		if (JNI.callPPI(0L, query, ffxQuery) != 0) return null
		return (0 until n).firstOrNull { memASCII(memGetAddress(names + it * 8L)).startsWith("$major.") }?.let { memGetLong(ids + it * 8L) }
			?: null.also { log.warn("Frame generation {} is not offered on this card", major) }
	}
	private fun create(vk: Vulkan) {
		stackPush().use { st ->
			// ffxCreateContextDescFrameGeneration -> ...Hudless -> ...Version -> ffxCreateBackendVKDesc
			val backend = st.ncalloc(8, 1, 40)
			memPutLong(backend, 0x1000003L)
			memPutAddress(backend + 16, vk.device.address()); memPutAddress(backend + 24, vk.physical.address())
			memPutAddress(backend + 32, VK.getFunctionProvider().getFunctionAddress("vkGetDeviceProcAddr"))
			if (major != 0) choice(st, vk)?.let { id ->
				val override = st.ncalloc(8, 1, 24)
				memPutLong(override, 5L); memPutLong(override + 16, id); memPutAddress(backend + 8, override)
			}
			val version = st.ncalloc(8, 1, 24)
			memPutLong(version, 0x2000eL); memPutAddress(version + 8, backend); memPutInt(version + 16, 0x1000002)
			val hudless = st.ncalloc(8, 1, 24)
			memPutLong(hudless, 0x20009L); memPutAddress(hudless + 8, version); memPutInt(hudless + 16, RGBA8)
			val desc = st.ncalloc(8, 1, 40)
			memPutLong(desc, 0x20001L); memPutAddress(desc + 8, hudless)
			memPutInt(desc + 16, ASYNC or DEPTH_INVERTED or DEPTH_INFINITE)
			memPutInt(desc + 20, w); memPutInt(desc + 24, h); memPutInt(desc + 28, Distances.across(drawnW)); memPutInt(desc + 32, Distances.across(drawnH))
			memPutInt(desc + 36, RGBA8)
			memPutAddress(context, 0L)
			val r = JNI.callPPPI(context, desc, 0L, ffxCreate)
			check(r == 0) { "AMD's library refused to start frame generation ($r)" }
			val query = st.ncalloc(8, 1, 32)
			memPutLong(query, 6L)
			provider = if (JNI.callPPI(context, query, ffxQuery) == 0) memASCII(memGetAddress(query + 24)) else "unknown"
		}
		memSet(configure, 0, 144); memPutLong(configure, 0x20002L)
		memPutByte(configure + 56, 1); memPutByte(configure + 57, 1); memPutInt(configure + 112, NO_SWAPCHAIN)
		memPutInt(configure + 128, w); memPutInt(configure + 132, h)
		memSet(prepare, 0, 232); memPutLong(prepare, 0x2000cL)
		memPutInt(prepare + 40, Distances.across(drawnW)); memPutInt(prepare + 44, Distances.across(drawnH))
		memPutFloat(prepare + 56, 1f); memPutFloat(prepare + 60, 1f); memPutFloat(prepare + 84, 1f)
		memSet(generate, 0, 312); memPutLong(generate, 0x20003L)
		memPutInt(generate + 264, 1); memPutInt(generate + 292, w); memPutInt(generate + 296, h)
		next = 0; seen.level = null
		log.info("Frame generation {} ready: {}x{}", provider, w, h)
	}

	private fun release() {
		if (works.isEmpty()) return
		shots.clear(); fresh = false
		works.forEach { it.await() }
		glFinish(); vkDeviceWaitIdle(vk!!.device)
		if (memGetAddress(context) != 0L) synchronized(AmdLifecycle) { JNI.callPPI(context, 0L, ffxDestroy) }
		memPutAddress(context, 0L)
		works.forEach { it.free() }
		works = emptyList(); w = 0
	}

	/** Takes a finished world picture before menus are drawn over it, with the distances packed in [buffer]. */
	fun world(texture: Int, w: Int, h: Int, dw: Int, dh: Int, buffer: Int, offset: Long, v: View, farthest: Float) {
		if (!on || w != this.w || h != this.h || dw != drawnW || dh != drawnH) return
		val x = free()
		view.set(v)
		try { motion.motion(buffer, offset, dw, dh, view, farthest, if (jumped()) view else seen, x.depth.gl, x.motion.gl) } catch (e: Throwable) { fail(e); return }
		glCopyImageSubData(texture, GL_TEXTURE_2D, 0, 0, 0, 0, x.world.gl, GL_TEXTURE_2D, 0, 0, 0, 0, w, h, 1)
		fresh = true
	}
	/** The next place for a picture. Anything still waiting in it would be five pictures old. */
	private fun free(): Work {
		val x = works[next]
		if (shots.any { it.work === x }) Between.flushHeld()
		x.await()
		return x
	}
	/** Old pictures say nothing about a new place. */
	private fun jumped() = view.level !== seen.level || System.nanoTime() - seenAt > 500_000_000 || abs(view.x - seen.x) + abs(view.y - seen.y) + abs(view.z - seen.z) > 32

	/** Takes the complete picture and starts generating the one before it. False if it has to be shown some other way. */
	fun finished(texture: Int, w: Int, h: Int): Boolean {
		if (!on || w != this.w || h != this.h) return false
		val x = free()
		glCopyImageSubData(texture, GL_TEXTURE_2D, 0, 0, 0, 0, x.color.gl, GL_TEXTURE_2D, 0, 0, 0, 0, w, h, 1)
		next = (next + 1) % works.size
		if (fresh) {
			fresh = false
			if (!remote && FrameGenTest.on && FrameGenTest.skip(x.color.gl, w, h)) return true
			val reset = jumped()
			val now = System.nanoTime()
			try { generate(x, ((now - seenAt) / 1e6).toFloat().coerceIn(0.1f, 100f), reset) } catch (e: Throwable) { fail(e); return false }
			if (!reset) {
				if (!remote && FrameGenTest.on) { x.await(); FrameGenTest.compare(x.out.gl, x.color.gl) }
				shots.add(Shot(x, true)); made++
			}
			seen.set(view); seenAt = now
		}
		shots.add(Shot(x, false)); real++
		return true
	}

	private fun generate(x: Work, ms: Float, reset: Boolean) = stackPush().use { st ->
		val vk = x.vk; val c = x.commands; val q = x.i * 2
		if (x.used) {
			vk.ok(vkWaitForFences(vk.device, x.fence, true, 2_000_000_000L), "wait")
			vk.ok(vkResetFences(vk.device, x.fence), "fence")
			val t = st.mallocLong(2)
			if (vkGetQueryPoolResults(vk.device, queries, q, 2, t, 8, VK_QUERY_RESULT_64_BIT) == VK_SUCCESS) lastMs = (t[1] - t[0]) * vk.tick / 1e6
			x.used = false
		}
		frame++
		resource(configure + 64, x.world, RGBA8, false); memPutLong(configure + 136, frame)
		var r = JNI.callPPI(context, configure, ffxConfigure)

		memPutLong(prepare + 16, frame); memPutAddress(prepare + 32, c.address())
		memPutFloat(prepare + 64, ms); memPutByte(prepare + 68, if (reset) 1 else 0)
		// Depth is given as near / distance: 1 at the near plane and 0 infinitely far away.
		memPutFloat(prepare + 72, Float.MAX_VALUE); memPutFloat(prepare + 76, view.near); memPutFloat(prepare + 80, view.fov)
		resource(prepare + 88, x.depth, R32F, false); resource(prepare + 136, x.motion, RG16F, false)
		for ((i, a) in floatArrayOf(view.x.toFloat(), view.y.toFloat(), view.z.toFloat()).withIndex()) memPutFloat(prepare + 184 + i * 4L, a)
		// OpenGL's first row is the bottom one, so the picture's up is the world's down.
		for (i in 0..2) { memPutFloat(prepare + 196 + i * 4L, -view.up[i]); memPutFloat(prepare + 208 + i * 4L, view.right[i]); memPutFloat(prepare + 220 + i * 4L, view.forward[i]) }

		memPutAddress(generate + 16, c.address()); resource(generate + 24, x.color, RGBA8, false); resource(generate + 72, x.out, RGBA8, true)
		memPutByte(generate + 268, if (reset) 1 else 0); memPutLong(generate + 304, frame)

		vk.ok(vkBeginCommandBuffer(c, VkCommandBufferBeginInfo.calloc(st).`sType$Default`().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "begin")
		vkCmdResetQueryPool(c, queries, q, 2)
		vkCmdWriteTimestamp(c, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queries, q)
		vk.barrier(st, c, x.inputs, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
		if (r == 0) r = JNI.callPPI(context, prepare, ffxDispatch)
		if (r == 0) r = JNI.callPPI(context, generate, ffxDispatch)
		vk.barrier(st, c, x.inputs, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL)
		vk.barrier(st, c, listOf(x.out), VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL)
		vkCmdWriteTimestamp(c, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, q + 1)
		vk.ok(vkEndCommandBuffer(c), "end")
		check(r == 0 && (failAt == 0L || frame < failAt)) { "AMD's library stopped with error $r" }

		glSignalSemaphoreEXT(x.start.second, st.mallocInt(0), x.textures(st), x.layouts(st))
		glFlush()
		vk.ok(vkQueueSubmit(vk.queue, VkSubmitInfo.calloc(st).`sType$Default`().waitSemaphoreCount(1).pWaitSemaphores(st.longs(x.start.first)).pWaitDstStageMask(st.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
			.pCommandBuffers(st.pointers(c)).pSignalSemaphores(st.longs(x.done.first)), x.fence), "submit")
		x.running = true; x.used = true
	}

	/** Puts the oldest waiting picture on screen. */
	fun consume(present: (Int, Int, Boolean) -> Unit) {
		while (shots.isNotEmpty()) {
			val s = shots.removeFirst()
			s.work.await()
			val image = if (s.generated) s.work.out else s.work.color
			present(image.gl,image.fbo,s.generated)
		}
	}
	fun invalidate() { seen.level = null; fresh = false }
	fun show() {
		val s = shots.removeFirstOrNull() ?: return
		s.work.await()
		if (s.generated) Rates.generated()
		Between.toScreen(if (s.generated) s.work.out.fbo else s.work.color.fbo, w, h)
	}
	fun flush() { while (shots.isNotEmpty()) show() }
	fun drain(): String = "$made generated, $real real, %.2f ms each".format(lastMs).also { made = 0; real = 0 }

	private val RGBA8 = 10; private val R32F = 28; private val RG16F = 18
	private val ASYNC = 1; private val DEPTH_INVERTED = 1 shl 3; private val DEPTH_INFINITE = 1 shl 4
	private val NO_SWAPCHAIN = 1 shl 3
}
