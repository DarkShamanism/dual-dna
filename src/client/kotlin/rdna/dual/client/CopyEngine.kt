package rdna.dual.client

import org.lwjgl.PointerBuffer
import org.lwjgl.opengl.EXTMemoryObject.*
import org.lwjgl.opengl.EXTMemoryObjectWin32.*
import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryStack.stackPush
import org.lwjgl.vulkan.*
import org.lwjgl.vulkan.EXTExternalMemoryHost.*
import org.lwjgl.vulkan.KHRExternalMemoryWin32.*
import org.lwjgl.vulkan.VK11.*

/**
 * Moves pixels between system RAM and one card on that card's dedicated copy engine, so it keeps drawing meanwhile.
 * OpenGL offers no way to choose that engine on this driver: its copies stall the graphics queue, whatever the context.
 */
class CopyEngine(card: String) {
	/** A block of system RAM and its counterpart in card memory, which OpenGL sees as [glBuffer]. */
	class Region(val glBuffer: Int, val glMemory: Int, val local: Long, val localMemory: Long, val host: Long, val hostMemory: Long, val commands: VkCommandBuffer)

	private val instance: VkInstance
	private val physical: VkPhysicalDevice
	private val device: VkDevice
	private val queue: VkQueue
	private val pool: Long
	private val fence: Long

	init {
		stackPush().use { st ->
			val app = VkApplicationInfo.calloc(st).`sType$Default`().apiVersion(VK_API_VERSION_1_1)
			val pp = st.mallocPointer(1)
			ok(vkCreateInstance(VkInstanceCreateInfo.calloc(st).`sType$Default`().pApplicationInfo(app), null, pp), "instance")
			instance = VkInstance(pp[0], VkInstanceCreateInfo.calloc(st).`sType$Default`().pApplicationInfo(app))
			val n = st.ints(0)
			ok(vkEnumeratePhysicalDevices(instance, n, null), "device count")
			val list = st.mallocPointer(n[0])
			ok(vkEnumeratePhysicalDevices(instance, n, list), "devices")
			val props = VkPhysicalDeviceProperties.malloc(st)
			physical = (0 until n[0]).map { VkPhysicalDevice(list[it], instance) }
				.firstOrNull { vkGetPhysicalDeviceProperties(it, props); props.deviceNameString() == card } ?: error("$card not found in Vulkan")
			vkGetPhysicalDeviceQueueFamilyProperties(physical, n, null)
			val families = VkQueueFamilyProperties.malloc(n[0], st)
			vkGetPhysicalDeviceQueueFamilyProperties(physical, n, families)
			val family = (0 until n[0]).firstOrNull {
				val f = families[it].queueFlags()
				f and VK_QUEUE_TRANSFER_BIT != 0 && f and (VK_QUEUE_GRAPHICS_BIT or VK_QUEUE_COMPUTE_BIT) == 0
			} ?: error("$card has no dedicated copy queue")
			val queues = VkDeviceQueueCreateInfo.calloc(1, st).`sType$Default`().queueFamilyIndex(family).pQueuePriorities(st.floats(1f))
			val info = VkDeviceCreateInfo.calloc(st).`sType$Default`().pQueueCreateInfos(queues)
				.ppEnabledExtensionNames(st.pointers(st.ASCII(VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME), st.ASCII(VK_EXT_EXTERNAL_MEMORY_HOST_EXTENSION_NAME)))
			ok(vkCreateDevice(physical, info, null, pp), "device")
			device = VkDevice(pp[0], physical, info)
			vkGetDeviceQueue(device, family, 0, pp)
			queue = VkQueue(pp[0], device)
			val lp = st.mallocLong(1)
			ok(vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(st).`sType$Default`().queueFamilyIndex(family).flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT), null, lp), "pool")
			pool = lp[0]
			ok(vkCreateFence(device, VkFenceCreateInfo.calloc(st).`sType$Default`(), null, lp), "fence")
			fence = lp[0]
		}
	}

	private fun ok(r: Int, what: String) = check(r == VK_SUCCESS) { "Vulkan $what failed: $r" }

	private fun memoryType(st: MemoryStack, bits: Int, want: Int): Int {
		val m = VkPhysicalDeviceMemoryProperties.malloc(st)
		vkGetPhysicalDeviceMemoryProperties(physical, m)
		return (0 until m.memoryTypeCount()).firstOrNull { bits and (1 shl it) != 0 && m.memoryTypes(it).propertyFlags() and want == want }
			?: error("no memory type for $bits/$want")
	}

	private fun buffer(st: MemoryStack, size: Long, usage: Int, handle: Int): Long {
		val lp = st.mallocLong(1)
		val external = VkExternalMemoryBufferCreateInfo.calloc(st).`sType$Default`().handleTypes(handle)
		ok(vkCreateBuffer(device, VkBufferCreateInfo.calloc(st).`sType$Default`().pNext(external.address()).size(size).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, lp), "buffer")
		return lp[0]
	}

	/** Prepares copying between [ram] (64 KiB aligned) and fresh card memory. Needs an OpenGL context of the same card. */
	@Synchronized fun region(ram: Long, size: Long): Region = stackPush().use { st ->
		val lp = st.mallocLong(1)
		val req = VkMemoryRequirements.malloc(st)

		val host = buffer(st, size, VK_BUFFER_USAGE_TRANSFER_DST_BIT or VK_BUFFER_USAGE_TRANSFER_SRC_BIT, VK_EXTERNAL_MEMORY_HANDLE_TYPE_HOST_ALLOCATION_BIT_EXT)
		vkGetBufferMemoryRequirements(device, host, req)
		val hp = VkMemoryHostPointerPropertiesEXT.calloc(st).`sType$Default`()
		ok(vkGetMemoryHostPointerPropertiesEXT(device, VK_EXTERNAL_MEMORY_HANDLE_TYPE_HOST_ALLOCATION_BIT_EXT, ram, hp), "host pointer")
		val import = VkImportMemoryHostPointerInfoEXT.calloc(st).`sType$Default`().handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_HOST_ALLOCATION_BIT_EXT).pHostPointer(ram)
		ok(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(st).`sType$Default`().pNext(import.address()).allocationSize(size)
			.memoryTypeIndex(memoryType(st, req.memoryTypeBits() and hp.memoryTypeBits(), 0)), null, lp), "RAM import")
		val hostMemory = lp[0]
		ok(vkBindBufferMemory(device, host, hostMemory, 0), "RAM bind")

		val local = buffer(st, size, VK_BUFFER_USAGE_TRANSFER_DST_BIT or VK_BUFFER_USAGE_TRANSFER_SRC_BIT, VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT)
		vkGetBufferMemoryRequirements(device, local, req)
		val dedicated = VkMemoryDedicatedAllocateInfo.calloc(st).`sType$Default`().buffer(local)
		val export = VkExportMemoryAllocateInfo.calloc(st).`sType$Default`().pNext(dedicated.address()).handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT)
		ok(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(st).`sType$Default`().pNext(export.address()).allocationSize(req.size())
			.memoryTypeIndex(memoryType(st, req.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)), null, lp), "card memory")
		val localMemory = lp[0]
		ok(vkBindBufferMemory(device, local, localMemory, 0), "card bind")
		val handle: PointerBuffer = st.mallocPointer(1)
		ok(vkGetMemoryWin32HandleKHR(device, VkMemoryGetWin32HandleInfoKHR.calloc(st).`sType$Default`().memory(localMemory)
			.handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT), handle), "export")

		val glMemory = glCreateMemoryObjectsEXT()
		glMemoryObjectParameteriEXT(glMemory, GL_DEDICATED_MEMORY_OBJECT_EXT, GL_TRUE)
		glImportMemoryWin32HandleEXT(glMemory, req.size(), GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle[0])
		val gl = glCreateBuffers()
		glNamedBufferStorageMemEXT(gl, size, glMemory, 0)
		val e = glGetError()
		check(e == 0) { "OpenGL could not import the copy engine's memory: $e" }

		ok(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(st).`sType$Default`().commandPool(pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), handle), "commands")
		Region(gl, glMemory, local, localMemory, host, hostMemory, VkCommandBuffer(handle[0], device))
	}

	/** Copies the first [bytes] and returns when they have arrived. In pieces: this driver reports copies of 8 MiB and more done too early. */
	@Synchronized fun copy(r: Region, bytes: Long, toRam: Boolean) {
		var at = 0L
		while (at < bytes) { val n = minOf(bytes - at, PIECE); piece(r, at, n, toRam); at += n }
	}
	private fun piece(r: Region, at: Long, bytes: Long, toRam: Boolean) = stackPush().use { st ->
		val c = r.commands
		ok(vkBeginCommandBuffer(c, VkCommandBufferBeginInfo.calloc(st).`sType$Default`().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "begin")
		vkCmdCopyBuffer(c, if (toRam) r.local else r.host, if (toRam) r.host else r.local, VkBufferCopy.calloc(1, st).srcOffset(at).dstOffset(at).size(bytes))
		ok(vkEndCommandBuffer(c), "end")
		ok(vkQueueSubmit(queue, VkSubmitInfo.calloc(st).`sType$Default`().pCommandBuffers(st.pointers(c)), fence), "submit")
		ok(vkWaitForFences(device, fence, true, 2_000_000_000L), "copy")
		ok(vkResetFences(device, fence), "fence reset")
	}
	private companion object {
		const val PIECE = 7L shl 20
	}

	@Synchronized fun free(r: Region) {
		glDeleteBuffers(r.glBuffer); glDeleteMemoryObjectsEXT(r.glMemory)
		vkFreeCommandBuffers(device, pool, r.commands)
		vkDestroyBuffer(device, r.local, null); vkFreeMemory(device, r.localMemory, null)
		vkDestroyBuffer(device, r.host, null); vkFreeMemory(device, r.hostMemory, null)
	}
}
