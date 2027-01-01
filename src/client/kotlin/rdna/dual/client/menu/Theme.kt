package rdna.dual.client.menu

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.sounds.SoundEvents

/** Colours, sizes and basic pieces of the Farglade client's menus (its ParchmentTheme, UiTheme and TabButton). */
object Theme {
	private fun c(v: Long) = v.toInt()
	val BG_DEEP = c(0xFF1A1A0A); val BG_DARK = c(0xFF2A2A14); val BG_MID = c(0xFF3D3D1E)
	val BG_PANEL = c(0xFFD4D4A0); val BG_PANEL_ALT = c(0xFFE8E8C8); val BG_INSET = c(0xFF2E2E18)
	val ROW_HOVER = c(0x30B8B87A); val ROW_SEL = c(0x60B8B87A)
	val GOLD_LINE = c(0xFFB8B87A); val MUTED_LINE = c(0xFF6B6B35); val FAINT_LINE = c(0xFF4A4A28)
	val LIGHT = c(0xFFC8C8A0); val ACCENT = c(0xFFE8C84A); val SUBTITLE = c(0xFF9A9A70)
	val INK = c(0xFF2A2A10); val INK_MUTED = c(0xFF5A5A30); val INK_GOLD = c(0xFF7A5A10)
	val ERROR = c(0xFFCC4444); val INK_ERROR = c(0xFF962A1E); val GOOD = c(0xFF66BB55); val INK_GOOD = c(0xFF35601F)
	const val ORNAMENT = "- * -"

	val WINDOW = c(0xE61E1E0E); val WINDOW_FOCUS = c(0xF0242414); val TITLE_BAR = BG_DARK; val TITLE_HOVER = c(0xFF3A3A1E)
	val FOCUS_LINE = c(0xFFD4C864); val BTN = c(0xFF2E2E18); val BTN_HOVER = c(0xFF3D3D1E); val BTN_PRESSED = c(0xFF4A4A28); val BTN_OFF = c(0xFF1A1A0E)
	val DOCK = c(0xD01A1A0A); val TOOLTIP = c(0xF014140A)
	/** The two cards: gold for the main card, leaf green for the helper. */
	val LEAF = c(0xFF8FB26A); val LEAF_DARK = c(0xFF4F7A34); val GOLD_DARK = c(0xFF9A7A18)

	val font: Font get() = Minecraft.getInstance().font

	fun click() = Minecraft.getInstance().soundManager.play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1f))
	fun blend(a: Int, b: Int, t: Float): Int {
		fun ch(s: Int) = ((a ushr s and 255) + ((b ushr s and 255) - (a ushr s and 255)) * t).toInt().coerceIn(0, 255) shl s
		return ch(24) or ch(16) or ch(8) or ch(0)
	}
}

fun GuiGraphics.text(s: String, x: Int, y: Int, color: Int, shadow: Boolean = false) = drawString(Theme.font, s, x, y, color, shadow)
fun GuiGraphics.right(s: String, x: Int, y: Int, color: Int, shadow: Boolean = false) = text(s, x - Theme.font.width(s), y, color, shadow)
fun GuiGraphics.middle(s: String, x: Int, y: Int, color: Int, shadow: Boolean = false) = text(s, x - Theme.font.width(s) / 2, y, color, shadow)
fun fit(s: String, w: Int): String {
	if (Theme.font.width(s) <= w) return s
	return Theme.font.plainSubstrByWidth(s, maxOf(0, w - Theme.font.width("..."))).trimEnd() + "..."
}
fun GuiGraphics.outline(x: Int, y: Int, w: Int, h: Int, color: Int) { fill(x, y, x + w, y + 1, color); fill(x, y + h - 1, x + w, y + h, color); fill(x, y + 1, x + 1, y + h - 1, color); fill(x + w - 1, y + 1, x + w, y + h - 1, color) }

/** A tab: raised with gold above and left, sunken when it is the open one. */
fun GuiGraphics.tab(x: Int, y: Int, w: Int, h: Int, label: String, active: Boolean, hovered: Boolean) {
	fill(x, y, x + w, y + h, if (active) Theme.BG_INSET else if (hovered) Theme.BG_PANEL_ALT else Theme.BG_MID)
	val (a, b) = if (active) Theme.BG_DEEP to Theme.FAINT_LINE else Theme.GOLD_LINE to Theme.BG_DEEP
	fill(x, y, x + w, y + 1, a); fill(x, y, x + 1, y + h, a); fill(x, y + h - 1, x + w, y + h, b); fill(x + w - 1, y, x + w, y + h, b)
	val d = if (active) 1 else 0
	middle(fit(label, w - 6), x + w / 2 + d, y + (h - 9) / 2 + 1 + d, if (active) Theme.ACCENT else if (hovered) Theme.INK else Theme.LIGHT)
}
fun GuiGraphics.button(x: Int, y: Int, w: Int, h: Int, label: String, enabled: Boolean, hovered: Boolean, gold: Boolean = false) {
	val hot = enabled && hovered
	fill(x, y, x + w, y + h, if (!enabled) Theme.BTN_OFF else if (gold) (if (hot) Theme.ACCENT else Theme.GOLD_LINE) else if (hot) Theme.BTN_HOVER else Theme.BTN)
	outline(x, y, w, h, if (!enabled) Theme.FAINT_LINE else if (hot || gold) Theme.FOCUS_LINE else Theme.MUTED_LINE)
	middle(fit(label, w - 6), x + w / 2, y + (h - 8) / 2, if (!enabled) Theme.MUTED_LINE else if (gold) Theme.INK else if (hot) Theme.ACCENT else Theme.LIGHT)
}
/** The ground of a text field. The field itself is drawn without a border, a little inside. */
fun GuiGraphics.field(x: Int, y: Int, w: Int, h: Int, focused: Boolean) { fill(x, y, x + w, y + h, Theme.BG_DEEP); outline(x, y, w, h, if (focused) Theme.FOCUS_LINE else Theme.MUTED_LINE) }
/** A bar from 0 to 1, with an optional second part laid over its start. */
fun GuiGraphics.bar(x: Int, y: Int, w: Int, h: Int, v: Double, color: Int, part: Double = 0.0, partColor: Int = 0, ground: Int = Theme.BG_DEEP) {
	fill(x, y, x + w, y + h, ground)
	fill(x, y, x + (w * v.coerceIn(0.0, 1.0)).toInt(), y + h, color)
	if (part > 0) fill(x, y, x + (w * part.coerceIn(0.0, 1.0)).toInt(), y + h, partColor)
}
/** The past minute or two, newest at the right. */
fun GuiGraphics.history(x: Int, y: Int, w: Int, h: Int, max: Double, vararg lines: Pair<FloatArray, Int>, ground: Int = Theme.BG_DEEP) {
	fill(x, y, x + w, y + h, ground)
	for (q in 1..3) fill(x, y + h * q / 4, x + w, y + h * q / 4 + 1, 0x18B8B87A)
	for ((values, color) in lines) {
		var before = -1
		for (px in 0 until w) {
			val v = values[(values.size - 1) * px / maxOf(1, w - 1)]
			val top = (h - 1 - (h - 1) * (v / max).coerceIn(0.0, 1.0)).toInt()
			if (v > 0) fill(x + px, y + top, x + px + 1, y + h, color and 0xffffff or 0x40000000)
			if (before >= 0) fill(x + px, y + minOf(top, before), x + px + 1, y + maxOf(top, before) + 1, color)
			before = top
		}
	}
}
