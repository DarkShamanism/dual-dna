package rdna.dual.client

import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.MemoryUtil
import kotlin.math.abs

/** Benchmark only: looks at every picture on its way to the window and reports flicker. */
object Watch {
	private const val W = 32; private const val H = 18; private const val BYTES = W * H * 4
	private var tex = 0; private var fbo = 0
	private val big = IntArray(2); private var bigW = 0; private var bigH = 0
	private val pixels = MemoryUtil.memAlloc(BYTES)
	private var last: IntArray? = null
	private var beforeLast: IntArray? = null
	private var count = 0; private var black = 0
	private val steps = ArrayList<Double>(); private val returns = ArrayList<Double>()
	@JvmStatic fun shown(from: Int, w: Int, h: Int) {
		if (!Config.watch) return
		if (tex == 0) { tex = glCreateTextures(GL_TEXTURE_2D); fbo = glCreateFramebuffers(); glTextureStorage2D(tex, 1, GL_RGBA8, W, H); glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, tex, 0) }
		if (bigW != w || bigH != h) {
			if (big[0] != 0) { glDeleteTextures(big[0]); glDeleteFramebuffers(big[1]) }
			bigW = w; bigH = h; big[0] = glCreateTextures(GL_TEXTURE_2D); big[1] = glCreateFramebuffers()
			glTextureStorage2D(big[0], 1 + (31 - Integer.numberOfLeadingZeros(maxOf(w, h))), GL_RGBA8, w, h)
			glNamedFramebufferTexture(big[1], GL_COLOR_ATTACHMENT0, big[0], 0)
		}
		// The game may be in the middle of its own drawing, so leave its state as it was.
		glBlitNamedFramebuffer(from, big[1], 0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST)
		glGenerateTextureMipmap(big[0])
		var level = 0
		while ((w shr (level + 1)) >= W * 2 && (h shr (level + 1)) >= H * 2) level++
		glNamedFramebufferTexture(big[1], GL_COLOR_ATTACHMENT0, big[0], level)
		glBlitNamedFramebuffer(big[1], fbo, 0, 0, w shr level, h shr level, 0, 0, W, H, GL_COLOR_BUFFER_BIT, GL_LINEAR)
		glNamedFramebufferTexture(big[1], GL_COLOR_ATTACHMENT0, big[0], 0)
		val pack = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING)
		if (pack != 0) glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
		val fields = intArrayOf(GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS, GL_PACK_SKIP_PIXELS)
		val old = fields.map { glGetInteger(it) }
		fields.forEach { glPixelStorei(it,0) }
		val read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
		glBindFramebuffer(GL_READ_FRAMEBUFFER,fbo)
		glReadPixels(0,0,W,H,GL_RGBA,GL_UNSIGNED_BYTE,pixels)
		glBindFramebuffer(GL_READ_FRAMEBUFFER,read)
		fields.forEachIndexed { i,field -> glPixelStorei(field,old[i]) }
		if (pack != 0) glBindBuffer(GL_PIXEL_PACK_BUFFER, pack)
		val now = IntArray(W * H) { (pixels.get(it * 4).toInt() and 255) + (pixels.get(it * 4 + 1).toInt() and 255) + (pixels.get(it * 4 + 2).toInt() and 255) }
		count++
		if (now.average() / 3 < 8) black++
		last?.let { steps.add(difference(now, it)) }
		beforeLast?.let { returns.add(difference(now, it)) }
		beforeLast = last; last = now
	}
	private fun difference(a: IntArray, b: IntArray) = a.indices.sumOf { abs(a[it] - b[it]) } / 3.0 / a.size
	private fun ArrayList<Double>.text(): String { sort(); return "%.2f/%.2f/%.2f".format(this[size / 2], this[size * 99 / 100], last()) }
	/** Brightness change out of 255 from each picture to the next, and to the one after it. Flicker between the cards makes the first larger. */
	fun drain(): String {
		if (steps.size < 5 || returns.size < 5) return "nothing"
		val s = "%d pictures, %d black, change to next 50/99/100th %s, to second next %s".format(count, black, steps.text(), returns.text())
		reset(); return s
	}
	fun reset() { count = 0; black = 0; steps.clear(); returns.clear(); last = null; beforeLast = null }
}
