package rdna.dual.client

import com.mojang.blaze3d.platform.NativeImage
import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.MemoryUtil
import org.slf4j.LoggerFactory
import kotlin.math.abs

/**
 * Benchmark only: leaves every second real picture out, lets the generator fill the gap, and compares what it made with
 * the picture that really belongs there. Slow.
 */
object FrameGenTest {
	@JvmField val on = Config.bench && System.getProperty("dualrdna.fgtest") == "1"
	private val log = LoggerFactory.getLogger("dualrdna-bench")
	private var odd = false; private var count = 0
	private var w = 0; private var h = 0
	private var truth: ByteArray? = null; private var before: ByteArray? = null
	private val made = ArrayList<Double>(); private val repeated = ArrayList<Double>(); private val blended = ArrayList<Double>()

	private fun read(tex: Int): ByteArray {
		glMemoryBarrier(GL_ALL_BARRIER_BITS)
		val b = MemoryUtil.memAlloc(w * h * 4)
		val pack = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING)
		if (pack != 0) glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
		glGetTextureImage(tex, 0, GL_RGBA, GL_UNSIGNED_BYTE, b)
		if (pack != 0) glBindBuffer(GL_PIXEL_PACK_BUFFER, pack)
		return ByteArray(w * h * 4).also { b.get(it); MemoryUtil.memFree(b) }
	}
	/** Whether this picture is the one to leave out. */
	fun skip(tex: Int, w: Int, h: Int): Boolean {
		this.w = w; this.h = h
		odd = !odd
		if (odd) truth = read(tex)
		return odd
	}
	fun compare(out: Int, tex: Int) {
		val now = read(tex); val t = truth; val b = before; before = now
		if (t == null || b == null || t.size != now.size || b.size != now.size) return
		val g = read(out)
		var e = 0L; var r = 0L; var m = 0L
		for (i in now.indices step 7) if (i and 3 != 3) {
			val a = t[i].toInt() and 255; val x = b[i].toInt() and 255; val y = now[i].toInt() and 255
			e += abs((g[i].toInt() and 255) - a); r += abs(x - a); m += abs((x + y) / 2 - a)
		}
		val n = now.size / 7 * 0.75
		made += e / n; repeated += r / n; blended += m / n
		if (count++ in SHOTS) { save(b, "before"); save(g, "made"); save(t, "real"); save(now, "after") }
	}
	private fun save(a: ByteArray, name: String) {
		val f = java.io.File("dualrdna/fg").apply { mkdirs() }.resolve("%03d-%s.png".format(count - 1, name))
		NativeImage(w, h, false).use { img ->
			for (y in 0 until h) for (x in 0 until w) { val o = ((h - 1 - y) * w + x) * 4; img.setPixelABGR(x, y, 0xFF000000.toInt() or ((a[o + 2].toInt() and 255) shl 16) or ((a[o + 1].toInt() and 255) shl 8) or (a[o].toInt() and 255)) }
			img.writeToFile(f)
		}
	}
	fun drain() {
		if (made.isEmpty()) return
		log.info("BENCH generated pictures, mean error of 255 against the real one: %.2f (repeating the last picture %.2f, blending two %.2f), %d compared".format(made.average(), repeated.average(), blended.average(), made.size))
		made.clear(); repeated.clear(); blended.clear()
	}
	private val SHOTS = setOf(20, 60)
}
