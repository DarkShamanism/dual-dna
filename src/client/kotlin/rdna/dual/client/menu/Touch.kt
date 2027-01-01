package rdna.dual.client.menu

import net.minecraft.client.gui.GuiGraphics

/** Places that react to the mouse. They are noted down as they are drawn, so what is seen is what is hit. */
class Touch {
	private class Spot(val name: String, val x: Int, val y: Int, val w: Int, val h: Int, val press: (Double, Double, Int) -> Unit)
	private val spots = ArrayList<Spot>()
	/** Follows the mouse until the button is let go. */
	var drag: ((Double, Double) -> Unit)? = null
	var mx = 0; var my = 0

	fun begin(mx: Int, my: Int) { spots.clear(); this.mx = mx; this.my = my }
	fun over(x: Int, y: Int, w: Int, h: Int) = mx in x until x + w && my in y until y + h
	fun spot(name: String, x: Int, y: Int, w: Int, h: Int, press: (Double, Double, Int) -> Unit) { spots.add(Spot(name, x, y, w, h, press)) }
	fun press(x: Double, y: Double, button: Int): Boolean {
		val s = spots.lastOrNull { x >= it.x && y >= it.y && x < it.x + it.w && y < it.y + it.h } ?: return false
		s.press(x, y, button); return true
	}
	/** Where to press for [name], [part] of the way across it. For the unattended test. */
	fun find(name: String, part: Double = 0.5) = spots.firstOrNull { it.name == name }?.let { it.x + it.w * part to it.y + it.h / 2.0 }

	fun button(g: GuiGraphics, x: Int, y: Int, w: Int, h: Int, label: String, enabled: Boolean = true, gold: Boolean = false, name: String = label, act: () -> Unit) {
		g.button(x, y, w, h, label, enabled, over(x, y, w, h), gold)
		if (enabled) spot(name, x, y, w, h) { _, _, b -> if (b == 0) { Theme.click(); act() } }
	}
}
