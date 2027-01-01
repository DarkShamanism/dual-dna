package rdna.dual.client.menu

import rdna.dual.client.Helper
import rdna.dual.client.LevelFrame
import rdna.dual.client.Rates
import rdna.dual.client.Remote
import rdna.dual.client.Config

/** The last minute, for the graphs of the overview: two readings a second, newest last. */
object Meter {
	const val SIZE = 120
	val main = FloatArray(SIZE); val helper = FloatArray(SIZE); val rate = FloatArray(SIZE)
	private var ticks = 0
	fun tick() {
		if (++ticks % 10 != 0) return
		add(main, LevelFrame.timer.lastMs)
		add(helper, if (LevelFrame.sharing) Helper.drawMs else if (Config.remote && Remote.ready) Remote.helperMs else 0.0)
		add(rate, Rates.total)
	}
	fun clear() { main.fill(0f); helper.fill(0f); rate.fill(0f) }
	private fun add(a: FloatArray, v: Number) { System.arraycopy(a, 1, a, 0, SIZE - 1); a[SIZE - 1] = v.toFloat().let { if (it.isFinite()) it else 0f } }
}
