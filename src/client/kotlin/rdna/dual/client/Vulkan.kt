package rdna.dual.client

import org.lwjgl.opengl.EXTMemoryObject.*
import org.lwjgl.opengl.EXTMemoryObjectWin32
import org.lwjgl.opengl.EXTMemoryObjectWin32.*
import org.lwjgl.opengl.EXTSemaphore.*
import org.lwjgl.opengl.EXTSemaphoreWin32.*
import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryStack.stackPush
import org.lwjgl.vulkan.*
import org.lwjgl.vulkan.KHRExternalMemoryWin32.*
import org.lwjgl.vulkan.KHRExternalSemaphoreWin32.*
import org.lwjgl.vulkan.VK13.*

/** A Vulkan device on the card OpenGL draws with, and images and signals both can use. The same as inside [Fsr], which could move onto this. */
class Vulkan(card: String) {
	class Image(val vk: Long, val memory: Long, val gl: Int, val glMemory: Int, val fbo: Int, val w: Int, val h: Int)
	val device: VkDevice
	val physical: VkPhysicalDevice
	val queue: VkQueue
	val family: Int
	/** Nanoseconds per step of the card's clock. */
	val tick: Float

	fun ok(r: Int, what: String) = check(r == VK_SUCCESS) { "Vulkan $what failed: $r" }

	init {
		val st = stackPush()
		try {
			val app = VkApplicationInfo.calloc(st).`sType$Default`().apiVersion(VK_API_VERSION_1_3)
			val pp = st.mallocPointer(1)
			val ic = VkInstanceCreateInfo.calloc(st).`sType$Default`().pApplicationInfo(app)
			ok(vkCreateInstance(ic, null, pp), "instance")
			val instance = VkInstance(pp[0], ic)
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
		} finally { st.pop() }
	}

	/** A signal both Vulkan and OpenGL understand. */
	fun semaphore(st: MemoryStack): Pair<Long, Int> {
		val lp = st.mallocLong(1); val pp = st.mallocPointer(1)
		val export = VkExportSemaphoreCreateInfo.calloc(st).`sType$Default`().handleTypes(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT)
		ok(vkCreateSemaphore(device, VkSemaphoreCreateInfo.calloc(st).`sType$Default`().pNext(export.address()), null, lp), "semaphore")
		ok(vkGetSemaphoreWin32HandleKHR(device, VkSemaphoreGetWin32HandleInfoKHR.calloc(st).`sType$Default`().semaphore(lp[0]).handleType(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT), pp), "semaphore export")
		val gl = glGenSemaphoresEXT()
		glImportSemaphoreWin32HandleEXT(gl, EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, pp[0])
		return lp[0] to gl
	}

	fun image(format: Int, glFormat: Int, w: Int, h: Int): Image = stackPush().use { st ->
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
		check(e == 0) { "OpenGL could not import the image: $e" }
		Image(image, memory, gl, glMemory, fbo, w, h)
	}
	fun free(i: Image) {
		glDeleteFramebuffers(i.fbo); glDeleteTextures(i.gl); glDeleteMemoryObjectsEXT(i.glMemory)
		vkDestroyImage(device, i.vk, null); vkFreeMemory(device, i.memory, null)
	}

	fun barrier(st: MemoryStack, c: VkCommandBuffer, which: List<Image>, from: Int, to: Int) {
		val b = VkImageMemoryBarrier.calloc(which.size, st)
		which.forEachIndexed { i, x ->
			b[i].`sType$Default`().srcAccessMask(VK_ACCESS_MEMORY_READ_BIT or VK_ACCESS_MEMORY_WRITE_BIT).dstAccessMask(VK_ACCESS_MEMORY_READ_BIT or VK_ACCESS_MEMORY_WRITE_BIT)
				.oldLayout(from).newLayout(to).srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(x.vk)
				.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1)
		}
		vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null as VkMemoryBarrier.Buffer?, null as VkBufferMemoryBarrier.Buffer?, b)
	}
}
