package rdna.dual.client

import com.mojang.blaze3d.systems.RenderPass
import org.joml.Matrix4f
import org.joml.Matrix4fc
import java.util.function.BiConsumer

/** Works out which card needs a chunk section, so neither spends time on the other's part of the picture. */
object Cull {
	const val MAIN = 1
	const val HELPER = 2
	const val BOTH = 3
	/** Models may stick out of their section by up to a block. */
	private const val REACH = 1f

	/** A section's per-draw upload, tagged with the cards that need the draw. */
	class Tagged(@JvmField val cards: Int, private val real: BiConsumer<Any?, RenderPass.UniformUploader>) : BiConsumer<Any?, RenderPass.UniformUploader> {
		override fun accept(value: Any?, uploader: RenderPass.UniformUploader) = real.accept(value, uploader)
	}

	/** Cards needing the draw being issued now. */
	@JvmField var now = BOTH
	private val clip = Matrix4f()
	private var x = 0.0; private var y = 0.0; private var z = 0.0
	@JvmField var active = false
	var mainOnly = 0L; var helperOnly = 0L; var both = 0L

	@JvmStatic fun view(modelView: Matrix4fc, projection: Matrix4fc, cx: Double, cy: Double, cz: Double) {
		active = Mirror.splitting && Config.cull
		projection.mul(modelView, clip)
		x = cx; y = cy; z = cz
	}

	@JvmStatic fun section(bx: Int, by: Int, bz: Int): Int {
		val cards = box(bx, by, bz, 16, 16, 16)
		when (cards) { MAIN -> mainOnly++; HELPER -> helperOnly++; else -> both++ }
		return cards
	}

	@JvmStatic fun box(bx: Int, by: Int, bz: Int, w: Int, h: Int, d: Int): Int {
		if (!active) return BOTH
		val px = (bx - x).toFloat() - REACH; val py = (by - y).toFloat() - REACH; val pz = (bz - z).toFloat() - REACH
		val sx = w + 2 * REACH; val sy = h + 2 * REACH; val sz = d + 2 * REACH
		var lo = Float.POSITIVE_INFINITY; var hi = Float.NEGATIVE_INFINITY
		for (i in 0 until 8) {
			val vx = px + if (i and 1 != 0) sx else 0f
			val vy = py + if (i and 2 != 0) sy else 0f
			val vz = pz + if (i and 4 != 0) sz else 0f
			val q = clip.m03() * vx + clip.m13() * vy + clip.m23() * vz + clip.m33()
			if (q < 0.05f) return BOTH
			val n = (clip.m00() * vx + clip.m10() * vy + clip.m20() * vz + clip.m30()) / q
			if (n < lo) lo = n
			if (n > hi) hi = n
		}
		val cards = (if (hi >= Mirror.clipNdc) MAIN else 0) or (if (lo <= Mirror.helperNdc) HELPER else 0)
		return if (cards == 0) BOTH else cards
	}
}
