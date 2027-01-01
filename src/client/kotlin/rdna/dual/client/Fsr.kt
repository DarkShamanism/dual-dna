package rdna.dual.client

import net.fabricmc.loader.api.FabricLoader
import org.lwjgl.opengl.EXTMemoryObject.*
import org.lwjgl.opengl.EXTMemoryObjectWin32
import org.lwjgl.opengl.EXTMemoryObjectWin32.*
import org.lwjgl.opengl.EXTSemaphore.*
import org.lwjgl.opengl.EXTSemaphoreWin32.*
import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.JNI
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryStack.stackPush
import org.lwjgl.system.MemoryUtil.*
import org.lwjgl.system.SharedLibrary
import org.lwjgl.system.windows.WindowsLibrary
import org.lwjgl.vulkan.*
import org.lwjgl.vulkan.KHRExternalMemoryWin32.*
import org.lwjgl.vulkan.KHRExternalSemaphoreWin32.*
import org.lwjgl.vulkan.VK13.*
import org.slf4j.LoggerFactory
import java.nio.file.Files
import kotlin.math.ceil

/** Context creation and destruction share a lock across both cards. Dispatch remains independent. */
object AmdLifecycle
object Fsr : Upscaler()
/** One Vulkan context, owned by the GL thread for its card. */
open class Upscaler {
	private var major = 0
	/** The version [problem] is about; another one may still work. */
	private var troubled = 0
	private val log = LoggerFactory.getLogger("dualrdna")
	val names = listOf("off", "native", "quality", "balanced", "performance")
	private val ratios = floatArrayOf(1f, 1f, 1.5f, 1.7f, 2f)
	/** Output pixels per rendered pixel, along each side. */
	val ratio get() = ratios[if (Config.perCard) Config.quality else Config.fsr]
	var problem: String? = null; private set
	var provider = "not started"; private set
	val on get() = Config.fsr > 0 && problem == null
	/** GPU time of the last finished upscale. */
	var lastMs = 0.0; private set

	private class Image(val vk: Long, val memory: Long, val gl: Int, val glMemory: Int, val fbo: Int, val format: Int, val w: Int, val h: Int, val out: Boolean)
	private class Turn(val commands: VkCommandBuffer, val fence: Long, val start: Long, val glStart: Int, val done: Long, val glDone: Int, val query: Int) { var used = false }

	private lateinit var instance: VkInstance
	private lateinit var physical: VkPhysicalDevice
	private lateinit var device: VkDevice
	private lateinit var queue: VkQueue
	private var family = 0
	private var tick = 0f
	private var pool = 0L; private var queries = 0L
	private lateinit var turns: Array<Turn>
	private var turn = 0
	private var started = false
	private lateinit var library: SharedLibrary
	private var ffxCreate = 0L; private var ffxDestroy = 0L; private var ffxDispatch = 0L; private var ffxQuery = 0L
	private val context = nmemCallocChecked(1, 8)
	private val frame = nmemCallocChecked(1, 432)
	private var images = emptyList<Image>()
	private var w = 0; private var h = 0; private var outW = 0; private var outH = 0

	/** Inputs to fill before [run], and its result. */
	val ready get() = images.isNotEmpty()
	val color get() = images[0].gl
	val colorFbo get() = images[0].fbo
	val depth get() = images[1].gl
	val motion get() = images[2].gl
	val outFbo get() = images[3].fbo

	private fun ok(r: Int, what: String) = check(r == VK_SUCCESS) { "Vulkan $what failed: $r" }

	/** Makes everything ready for this size. Returns false, for good, when FSR cannot run here. */
	fun prepare(w: Int, h: Int, outW: Int, outH: Int, requested: Int = 0): Boolean {
		if (problem != null && requested != troubled) problem = null
		if (problem == null) troubled = requested
		if (requested == 0 && problem == null && Fsr1.instead) { problem = "not supported together with Iris or Distant Horizons yet"; log.warn("FSR stays off: {}", problem) }
		if (problem == null && Config.clash.isNotEmpty()) { problem = "not supported together with ${Config.clash.joinToString()} yet"; log.warn("FSR stays off: {}", problem) }
		if (problem != null) return false
		if (major == requested && w == this.w && h == this.h && outW == this.outW && outH == this.outH) return true
		try {
			synchronized(AmdLifecycle) {
				if (!started) { start(); started = true }
				major = requested
				release()
				create(w, h, outW, outH)
			}
			return true
		} catch (e: Throwable) {
			log.error("FSR unavailable, continuing without it", e)
			problem = e.message ?: e.toString()
			return false
		}
	}

	private fun start() {
		val dir = FabricLoader.getInstance().gameDir.resolve("dualrdna").resolve("fsr-4.1.2")
		Files.createDirectories(dir)
		val files = listOf("amd_fidelityfx_upscaler_vk.dll", "amd_fidelityfx_loader_vk.dll", "LICENSE-AMD-FidelityFX.md").map { name ->
			val to = dir.resolve(name)
			val bytes = Fsr::class.java.getResourceAsStream("/fsr/$name")!!.use { it.readBytes() }
			if (!Files.exists(to) || !Files.readAllBytes(to).contentEquals(bytes)) Files.write(to, bytes)
			to.toAbsolutePath().toString()
		}
		// Loaded first so AMD's loader finds it by name.
		WindowsLibrary(files[0])
		library = WindowsLibrary(files[1])
		fun entry(name: String) = library.getFunctionAddress(name).also { check(it != 0L) { "$name missing from AMD's library" } }
		ffxCreate = entry("ffxCreateContext"); ffxDestroy = entry("ffxDestroyContext"); ffxDispatch = entry("ffxDispatch"); ffxQuery = entry("ffxQuery")

		val card = glGetString(GL_RENDERER)
		stackPush().use { st ->
			val app = VkApplicationInfo.calloc(st).`sType$Default`().apiVersion(VK_API_VERSION_1_3)
			val pp = st.mallocPointer(1)
			val ic = VkInstanceCreateInfo.calloc(st).`sType$Default`().pApplicationInfo(app)
			ok(vkCreateInstance(ic, null, pp), "instance")
			instance = VkInstance(pp[0], ic)
			val n = st.ints(0)
			ok(vkEnumeratePhysicalDevices(instance, n, null), "device count")
			val list = st.mallocPointer(n[0])
			ok(vkEnumeratePhysicalDevices(instance, n, list), "devices")
			val props = VkPhysicalDeviceProperties.malloc(st)
			physical = (0 until n[0]).map { VkPhysicalDevice(list[it], instance) }
				.firstOrNull { vkGetPhysicalDeviceProperties(it, props); props.deviceNameString() == card } ?: error("$card not found in Vulkan")
			tick = props.limits().timestampPeriod()
			vkGetPhysicalDeviceQueueFamilyProperties(physical, n, null)
			val families = VkQueueFamilyProperties.malloc(n[0], st)
			vkGetPhysicalDeviceQueueFamilyProperties(physical, n, families)
			fun flags(i: Int) = families[i].queueFlags()
			// The compute queue keeps the drawing queue free for the game.
			family = (0 until n[0]).firstOrNull { flags(it) and VK_QUEUE_COMPUTE_BIT != 0 && flags(it) and VK_QUEUE_GRAPHICS_BIT == 0 && families[it].timestampValidBits() > 0 }
				?: (0 until n[0]).first { flags(it) and VK_QUEUE_COMPUTE_BIT != 0 }
			val f13 = VkPhysicalDeviceVulkan13Features.calloc(st).`sType$Default`()
			val f12 = VkPhysicalDeviceVulkan12Features.calloc(st).`sType$Default`().pNext(f13.address())
			val f11 = VkPhysicalDeviceVulkan11Features.calloc(st).`sType$Default`().pNext(f12.address())
			val features = VkPhysicalDeviceFeatures2.calloc(st).`sType$Default`().pNext(f11.address())
			vkGetPhysicalDeviceFeatures2(physical, features)
			val queues = VkDeviceQueueCreateInfo.calloc(1, st).`sType$Default`().queueFamilyIndex(family).pQueuePriorities(st.floats(1f))
			val info = VkDeviceCreateInfo.calloc(st).`sType$Default`().pNext(features.address()).pQueueCreateInfos(queues)
				.ppEnabledExtensionNames(st.pointers(st.ASCII(VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME), st.ASCII(VK_KHR_EXTERNAL_SEMAPHORE_WIN32_EXTENSION_NAME)))
			ok(vkCreateDevice(physical, info, null, pp), "device")
			device = VkDevice(pp[0], physical, info)
			vkGetDeviceQueue(device, family, 0, pp)
			queue = VkQueue(pp[0], device)
			val lp = st.mallocLong(1)
			ok(vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(st).`sType$Default`().queueFamilyIndex(family).flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT), null, lp), "pool")
			pool = lp[0]
			ok(vkCreateQueryPool(device, VkQueryPoolCreateInfo.calloc(st).`sType$Default`().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(8), null, lp), "timer")
			queries = lp[0]
		}
		turns = Array(4) { i -> stackPush().use { st ->
			val pp = st.mallocPointer(1); val lp = st.mallocLong(1)
			ok(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(st).`sType$Default`().commandPool(pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), pp), "commands")
			ok(vkCreateFence(device, VkFenceCreateInfo.calloc(st).`sType$Default`(), null, lp), "fence")
			val fence = lp[0]
			val (a, ga) = semaphore(st); val (b, gb) = semaphore(st)
			Turn(VkCommandBuffer(pp[0], device), fence, a, ga, b, gb, i * 2)
		} }
	}

	/** A signal both Vulkan and OpenGL understand. */
	private fun semaphore(st: MemoryStack): Pair<Long, Int> {
		val lp = st.mallocLong(1); val pp = st.mallocPointer(1)
		val export = VkExportSemaphoreCreateInfo.calloc(st).`sType$Default`().handleTypes(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT)
		ok(vkCreateSemaphore(device, VkSemaphoreCreateInfo.calloc(st).`sType$Default`().pNext(export.address()), null, lp), "semaphore")
		ok(vkGetSemaphoreWin32HandleKHR(device, VkSemaphoreGetWin32HandleInfoKHR.calloc(st).`sType$Default`().semaphore(lp[0]).handleType(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT), pp), "semaphore export")
		val gl = glGenSemaphoresEXT()
		glImportSemaphoreWin32HandleEXT(gl, EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, pp[0])
		return lp[0] to gl
	}

	private fun image(format: Int, glFormat: Int, w: Int, h: Int, out: Boolean): Image = stackPush().use { st ->
		val lp = st.mallocLong(1); val pp = st.mallocPointer(1)
		val external = VkExternalMemoryImageCreateInfo.calloc(st).`sType$Default`().handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT)
		val info = VkImageCreateInfo.calloc(st).`sType$Default`().pNext(external.address()).imageType(VK_IMAGE_TYPE_2D).format(format).mipLevels(1).arrayLayers(1)
			.samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL).sharingMode(VK_SHARING_MODE_EXCLUSIVE)
			.usage(VK_IMAGE_USAGE_TRANSFER_SRC_BIT or VK_IMAGE_USAGE_TRANSFER_DST_BIT or VK_IMAGE_USAGE_SAMPLED_BIT or VK_IMAGE_USAGE_STORAGE_BIT or VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)
		info.extent().set(w, h, 1)
		ok(vkCreateImage(device, info, null, lp), "image")
		val image = lp[0]
		val req = VkMemoryRequirements.malloc(st)
		vkGetImageMemoryRequirements(device, image, req)
		val m = VkPhysicalDeviceMemoryProperties.malloc(st)
		vkGetPhysicalDeviceMemoryProperties(physical, m)
		val type = (0 until m.memoryTypeCount()).first { req.memoryTypeBits() and (1 shl it) != 0 && m.memoryTypes(it).propertyFlags() and VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT != 0 }
		val dedicated = VkMemoryDedicatedAllocateInfo.calloc(st).`sType$Default`().image(image)
		val export = VkExportMemoryAllocateInfo.calloc(st).`sType$Default`().pNext(dedicated.address()).handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT)
		ok(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(st).`sType$Default`().pNext(export.address()).allocationSize(req.size()).memoryTypeIndex(type), null, lp), "image memory")
		val memory = lp[0]
		ok(vkBindImageMemory(device, image, memory, 0), "image bind")
		ok(vkGetMemoryWin32HandleKHR(device, VkMemoryGetWin32HandleInfoKHR.calloc(st).`sType$Default`().memory(memory).handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT), pp), "image export")
		while (glGetError() != 0) { }
		val glMemory = glCreateMemoryObjectsEXT()
		glMemoryObjectParameteriEXT(glMemory, GL_DEDICATED_MEMORY_OBJECT_EXT, GL_TRUE)
		glImportMemoryWin32HandleEXT(glMemory, req.size(), EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, pp[0])
		val gl = glCreateTextures(GL_TEXTURE_2D)
		glTextureStorageMem2DEXT(gl, 1, glFormat, w, h, glMemory, 0)
		val fbo = glCreateFramebuffers()
		glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, gl, 0)
		val e = glGetError()
		check(e == 0) { "OpenGL could not import FSR's image: $e" }
		Image(image, memory, gl, glMemory, fbo, format, w, h, out)
	}

	private fun barrier(st: MemoryStack, c: VkCommandBuffer, which: List<Image>, from: Int, to: Int) {
		val b = VkImageMemoryBarrier.calloc(which.size, st)
		which.forEachIndexed { i, x ->
			b[i].`sType$Default`().srcAccessMask(VK_ACCESS_MEMORY_READ_BIT or VK_ACCESS_MEMORY_WRITE_BIT).dstAccessMask(VK_ACCESS_MEMORY_READ_BIT or VK_ACCESS_MEMORY_WRITE_BIT)
				.oldLayout(from).newLayout(to).srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(x.vk)
				.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1)
		}
		vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null as VkMemoryBarrier.Buffer?, null as VkBufferMemoryBarrier.Buffer?, b)
	}

	private fun create(w: Int, h: Int, outW: Int, outH: Int) {
		images = listOf(image(VK_FORMAT_R8G8B8A8_UNORM, GL_RGBA8, w, h, false), image(VK_FORMAT_R32_SFLOAT, GL_R32F, w, h, false),
			image(VK_FORMAT_R16G16_SFLOAT, GL_RG16F, w, h, false), image(VK_FORMAT_R16G16B16A16_SFLOAT, GL_RGBA16F, outW, outH, true))
		stackPush().use { st ->
			val c = turns[0].commands
			ok(vkBeginCommandBuffer(c, VkCommandBufferBeginInfo.calloc(st).`sType$Default`()), "begin")
			barrier(st, c, images, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL)
			ok(vkEndCommandBuffer(c), "end")
			ok(vkQueueSubmit(queue, VkSubmitInfo.calloc(st).`sType$Default`().pCommandBuffers(st.pointers(c)), VK_NULL_HANDLE), "submit")
			ok(vkQueueWaitIdle(queue), "image setup")

			// ffxCreateContextDescUpscale -> ...UpscaleVersion -> ffxCreateBackendVKDesc
			val backend = st.ncalloc(8, 1, 40)
			memPutLong(backend, 0x1000003L)
			memPutAddress(backend + 16, device.address()); memPutAddress(backend + 24, physical.address())
			memPutAddress(backend + 32, VK.getFunctionProvider().getFunctionAddress("vkGetDeviceProcAddr"))
			// Provider IDs from the probe of the bundled 4.1.2 runtime. Never silently choose another major.
			if (major != 0) {
				val id = when (major) {
					2 -> 0xf5a5ca1e00803004uL
					3 -> 0xf5a5ca1e00c01006uL
					4 -> 0xf5a5ca1e01001002uL
					else -> error("Unknown FSR version")
				}
				val overrideDesc = st.ncalloc(8, 1, 24)
				memPutLong(overrideDesc, 5L)
				memPutLong(overrideDesc + 16, id.toLong())
				memPutAddress(backend + 8, overrideDesc)
			}
			val version = st.ncalloc(8, 1, 24)
			memPutLong(version, 0x1000bL); memPutAddress(version + 8, backend); memPutInt(version + 16, 0x1001002)
			val desc = st.ncalloc(8, 1, 48)
			memPutLong(desc, 0x10000L); memPutAddress(desc + 8, version)
			memPutInt(desc + 16, DEPTH_INVERTED or DEPTH_INFINITE or NON_LINEAR)
			memPutInt(desc + 20, w); memPutInt(desc + 24, h); memPutInt(desc + 28, outW); memPutInt(desc + 32, outH)
			memPutAddress(context, 0L)
			// For testing: pretends this version cannot run.
			check(!Config.bench || major == 0 || Integer.getInteger("dualrdna.fsrfail", 0) != major) { "test failure of FSR $major" }
			val r = JNI.callPPPI(context, desc, 0L, ffxCreate)
			check(r == 0) { "AMD's library refused to start FSR ($r)" }
			val query = st.ncalloc(8, 1, 32)
			memPutLong(query, PROVIDER_VERSION)
			provider = if (JNI.callPPI(context, query, ffxQuery) == 0) memASCII(memGetAddress(query + 24)) else "unknown"
		}
		fun resource(at: Int, x: Image, type: Int) {
			val p = frame + at
			memPutAddress(p, x.vk)
			memPutInt(p + 8, 2); memPutInt(p + 12, type); memPutInt(p + 16, x.w); memPutInt(p + 20, x.h); memPutInt(p + 24, 1); memPutInt(p + 28, 1)
			memPutInt(p + 32, 0); memPutInt(p + 36, if (x.out) 2 else 0); memPutInt(p + 40, if (x.out) 2 else 4)
		}
		memSet(frame, 0, 432)
		memPutLong(frame, 0x10001L)
		resource(24, images[0], 10); resource(72, images[1], 28); resource(120, images[2], 18); resource(312, images[3], 4)
		memPutFloat(frame + 368, 1f); memPutFloat(frame + 372, 1f)
		memPutInt(frame + 376, w); memPutInt(frame + 380, h); memPutInt(frame + 384, outW); memPutInt(frame + 388, outH)
		memPutFloat(frame + 404, 1f)
		memPutFloat(frame + 424, 1f); memPutInt(frame + 428, COLOR_SRGB)
		this.w = w; this.h = h; this.outW = outW; this.outH = outH
		log.info("FSR {} ready: {}x{} to {}x{}", provider, w, h, outW, outH)
	}

	private fun release() {
		if (images.isEmpty()) return
		glFinish(); vkDeviceWaitIdle(device)
		if (memGetAddress(context) != 0L) JNI.callPPI(context, 0L, ffxDestroy)
		memPutAddress(context, 0L)
		for (i in images) {
			glDeleteFramebuffers(i.fbo); glDeleteTextures(i.gl); glDeleteMemoryObjectsEXT(i.glMemory)
			vkDestroyImage(device, i.vk, null); vkFreeMemory(device, i.memory, null)
		}
		images = emptyList(); w = 0
	}

	fun phases(): Int = ceil(8 * ratio * ratio).toInt()
	private fun halton(i: Int, base: Int): Float { var f = 1f; var r = 0f; var n = i; while (n > 0) { f /= base; r += f * (n % base); n /= base }; return r }
	/** Shift of the picture for frame [i], in rendered pixels. */
	fun jitterX(i: Int) = halton(i % phases() + 1, 2) - 0.5f
	fun jitterY(i: Int) = halton(i % phases() + 1, 3) - 0.5f

	/** Upscales what is in [color], [depth] and [motion]. OpenGL commands issued afterwards wait for the result. */
	fun run(jx: Float, jy: Float, ms: Float, reset: Boolean, near: Float, fov: Float, sharp: Float = Config.sharpness): Boolean = stackPush().use { st ->
		val t = turns[turn]
		turn = (turn + 1) % turns.size
		if (t.used) {
			ok(vkWaitForFences(device, t.fence, true, 2_000_000_000L), "wait")
			ok(vkResetFences(device, t.fence), "fence")
			val q = st.mallocLong(2)
			if (vkGetQueryPoolResults(device, queries, t.query, 2, q, 8, VK_QUERY_RESULT_64_BIT) == VK_SUCCESS) lastMs = (q[1] - q[0]) * tick / 1e6
		}
		t.used = true
		memPutAddress(frame + 16, t.commands.address())
		memPutFloat(frame + 360, jx); memPutFloat(frame + 364, jy)
		memPutByte(frame + 392, if (sharp > 0) 1 else 0); memPutFloat(frame + 396, sharp)
		memPutFloat(frame + 400, ms); memPutByte(frame + 408, if (reset) 1 else 0)
		// Depth is sent as near / distance: 1 at the near plane and 0 infinitely far away.
		memPutFloat(frame + 412, Float.MAX_VALUE); memPutFloat(frame + 416, near); memPutFloat(frame + 420, fov)
		ok(vkBeginCommandBuffer(t.commands, VkCommandBufferBeginInfo.calloc(st).`sType$Default`().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "begin")
		vkCmdResetQueryPool(t.commands, queries, t.query, 2)
		vkCmdWriteTimestamp(t.commands, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queries, t.query)
		barrier(st, t.commands, images.subList(0, 3), VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
		val r = JNI.callPPI(context, frame, ffxDispatch)
		barrier(st, t.commands, images.subList(0, 3), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL)
		barrier(st, t.commands, images.subList(3, 4), VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL)
		vkCmdWriteTimestamp(t.commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, t.query + 1)
		ok(vkEndCommandBuffer(t.commands), "end")
		if (r != 0) { troubled = major; problem = "FSR stopped with error $r"; log.error("{}, continuing without it", problem); t.used = false; return false }

		val textures = st.ints(images[0].gl, images[1].gl, images[2].gl, images[3].gl)
		val layouts = st.ints(GL_LAYOUT_GENERAL_EXT, GL_LAYOUT_GENERAL_EXT, GL_LAYOUT_GENERAL_EXT, GL_LAYOUT_GENERAL_EXT)
		glSignalSemaphoreEXT(t.glStart, st.mallocInt(0), textures, layouts)
		glFlush()
		ok(vkQueueSubmit(queue, VkSubmitInfo.calloc(st).`sType$Default`().waitSemaphoreCount(1).pWaitSemaphores(st.longs(t.start)).pWaitDstStageMask(st.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
			.pCommandBuffers(st.pointers(t.commands)).pSignalSemaphores(st.longs(t.done)), t.fence), "submit")
		glWaitSemaphoreEXT(t.glDone, st.mallocInt(0), textures, layouts)
		true
	}

	private val DEPTH_INVERTED = 1 shl 3; private val DEPTH_INFINITE = 1 shl 4; private val NON_LINEAR = 1 shl 8
	private val COLOR_SRGB = 1 shl 1
	private val PROVIDER_VERSION = 6L
}
