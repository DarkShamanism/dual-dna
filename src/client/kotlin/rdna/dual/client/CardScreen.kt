package rdna.dual.client

import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW
import rdna.dual.client.menu.*
import rdna.dual.client.tap.TapBase
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The settings menu, laid out like the Farglade codex and DualDiffusion: search, tabs, sections, a list on the left, parchment on the right. */
class CardScreen : Screen(Component.literal("DualRDNA settings")) {
	/** A line of the list. */
	private sealed class Row(val id: String, val title: String, val section: String, val words: String)
	private class Dial(val s: Setting) : Row(s.id, s.title, s.section, "${s.title} ${s.section} ${s.help} ${s.page.title} ${s.names?.joinToString(" ") ?: ""}")
	private class Ready(val p: Preset) : Row("preset:" + p.name, p.name, "Preset", "${p.name} ${p.about} preset")

	private var live = Choices.current()
	private var want = Choices.draft()
	private val settings = Setting.all()
	private val presets = Preset.all()
	private val main = Setting.card(Helper.mainName); private val helper = Setting.card(Helper.name)

	private val touch = Touch()
	private lateinit var search: EditBox
	private var rows: List<Row> = emptyList()
	private var selected: Row? = null
	private var scroll = 0; private var textScroll = 0; private var textMax = 0
	private var status = ""; private var statusAt = 0L
	private val opened = System.nanoTime()

	private var left = 0; private var w = 0; private var top = 0; private var h = 0
	private var listW = 0; private var detailX = 0; private var detailW = 0; private var rowH = 20

	private fun say(s: String) { status = s; statusAt = System.nanoTime() }
	private fun changed(s: Setting) = s.get(want) != s.get(live)
	/** The two shares are one choice. */
	private fun changes() = settings.count { it.id != "shareA" && changed(it) }
	private fun apply() {
		val n = changes()
		if (n == 0) return
		want.apply()
		live = Choices.current(); want = live
		DualRDNAClient.reportSoon()
		say(if (n == 1) "One change applied" else "$n changes applied"); look()
	}

	override fun init() {
		val query = if (::search.isInitialized) search.value else ""
		w = min(980, width - 16); left = width / 2 - w / 2
		search = EditBox(font, left + 5, 15, w - 10, 10, Component.literal("Search settings"))
		search.setMaxLength(80); search.setHint(Component.literal("Search every setting...").withColor(Theme.SUBTITLE and 0xffffff)); search.value = query
		search.setResponder { refresh() }
		search.isBordered = false; addRenderableWidget(search)
		rowH = if (height < 330) 17 else 20
		top = 10 + 26 + 20 + 4 + 16 + 6; h = height - top - 36
		listW = w * 2 / 5; detailX = left + listW + 6; detailW = w - listW - 6
		refresh(false); look()
	}

	private val searching get() = search.value.isNotBlank()
	private fun all(p: Page): List<Row> = if (p == Page.PRESETS) presets.map(::Ready) else settings.filter { it.page == p }.map(::Dial)
	private fun sections(): List<String> { val s = all(page).map { it.section }.distinct(); return if (s.size > 1) listOf("All") + s else emptyList() }
	private fun refresh(start: Boolean = true) {
		if (section != "All" && section !in sections()) section = "All"
		val q = search.value.trim().lowercase()
		rows = if (q.isNotEmpty()) Page.entries.flatMap(::all).filter { r -> q.split(' ').all { it in r.words.lowercase() } }.sortedBy { q !in it.title.lowercase() }
			else all(page).filter { section == "All" || it.section == section }
		selected = rows.firstOrNull { it.id == selected?.id } ?: rows.firstOrNull()
		if (start) { scroll = 0; textScroll = 0 }
	}
	private fun show(p: Page) { page = p; section = "All"; if (search.value.isNotEmpty()) search.value = ""; refresh() }
	private fun choose(r: Row) { if (selected?.id != r.id) { selected = r; textScroll = 0; Theme.click() } }

	private fun about(p: Page) = when (p) {
		Page.OVERVIEW -> "What the cards are doing right now. F8 in game switches the $helper off and on."
		Page.CARDS -> "Which card draws, and how FSR enlarges its frames."
		Page.FRAMES -> "Extra frames between the real ones."
		Page.WORKLOAD -> "How the cards divide the real frames."
		Page.PACING -> "How evenly and how quickly frames reach the screen."
		Page.RAYS -> "Cleaner reflections with Complementary shaders."
		Page.PRESETS -> "Each one fills in several choices. Nothing changes until you apply them."
	}
	/** What stands in the way of everything here, if anything does. */
	private fun trouble() = when {
		!TapBase.on -> "These settings need Iris or Distant Horizons and both cards working. They have no effect right now." + (if (!Mirror.live) " Second card: ${Helper.reason}." else "")
		Helper.failed -> "The $helper stopped working. The log says why."
		else -> null
	}
	/** Something about the draft to be careful with. */
	private fun warning(): String? {
		val two = want.cards != 1
		return when {
			two && (want.a == 0) != (want.b == 0) -> "Careful: the card without FSR only stretches its frames, so this mix can flicker fast."
			two && want.a != want.b -> "Careful: different FSR versions on the two cards can flicker fast. The same on both is safer."
			two && want.genB && want.b == 0 -> "Without FSR the $helper cannot keep up with drawing and generating at once. Turn FSR on, or let only the $main draw."
			else -> null
		}
	}

	override fun onClose() { minecraft.setScreen(null) }
	override fun renderBackground(g: GuiGraphics, mx: Int, my: Int, delta: Float) = g.fill(0, 0, width, height, 0x70101008)

	override fun render(g: GuiGraphics, mx: Int, my: Int, delta: Float) {
		touch.begin(mx, my)
		g.field(left, 10, w, 18, search.isFocused)
		val tabs = Page.entries
		tabs.forEachIndexed { i, p ->
			val x = left + i * (w + 4) / tabs.size; val tw = left + (i + 1) * (w + 4) / tabs.size - 4 - x
			g.tab(x, 36, tw, 20, (listOf(p.title) + p.shorter).let { names -> names.firstOrNull { font.width(it) <= tw - 6 } ?: names.last() }, p == page && !searching, touch.over(x, 36, tw, 20))
			touch.spot("tab:$p", x, 36, tw, 20) { _, _, _ -> Theme.click(); show(p) }
		}
		val subs = if (searching) emptyList() else sections()
		if (subs.isNotEmpty()) subs.forEachIndexed { i, s ->
			val x = left + i * (w + 3) / subs.size; val sw = left + (i + 1) * (w + 3) / subs.size - 3 - x; val on = s == section
			g.fill(x, 60, x + sw, 76, if (on) Theme.BG_MID else Theme.BG_DARK); if (!on && touch.over(x, 60, sw, 16)) g.fill(x, 60, x + sw, 76, Theme.ROW_HOVER)
			g.middle(fit(s, sw - 4), x + sw / 2, 64, if (on) Theme.ACCENT else Theme.SUBTITLE)
			touch.spot("section:$s", x, 60, sw, 16) { _, _, _ -> Theme.click(); section = s; refresh() }
		} else { g.fill(left, 60, left + w, 76, Theme.BG_DARK); g.middle(fit(if (searching) "${rows.size} found" else about(page), w - 8), width / 2, 64, Theme.SUBTITLE) }

		g.fill(left - 2, top - 2, left + w + 2, top + h + 2, Theme.GOLD_LINE)
		g.fill(left, top, left + listW, top + h, Theme.BG_INSET)
		g.fill(detailX, top, detailX + detailW, top + h, Theme.BG_PANEL)
		if (page == Page.OVERVIEW && !searching) overview(g) else { list(g); detail(g) }
		buttons(g)
		super.render(g, mx, my, delta)
		val age = (System.nanoTime() - opened) / 180e6
		if (age < 1) g.fill(0, 0, width, height, ((1 - age) * 200).toInt() shl 24 or 0x1A1A0A)
	}

	// The list ---------------------------------------------------------------------------------------------------------

	private fun list(g: GuiGraphics) {
		val seen = max(1, h / rowH); val most = max(0, rows.size - seen)
		scroll = scroll.coerceIn(0, most)
		val rw = listW - if (most > 0) 5 else 0
		for (v in 0 until min(seen, rows.size - scroll)) {
			val r = rows[v + scroll]; val y = top + v * rowH; val on = r === selected
			g.fill(left, y, left + rw, y + rowH - 1, Theme.BG_DARK)
			if (on) g.fill(left, y, left + rw, y + rowH - 1, Theme.ROW_SEL) else if (touch.over(left, y, rw, rowH)) g.fill(left, y, left + rw, y + rowH - 1, Theme.ROW_HOVER)
			touch.spot("row:${r.id}", left, y, rw, rowH) { _, _, _ -> choose(r) }
			val ty = y + (rowH - 9) / 2; val cw = min(90, rw / 3); val ink = if (on) Theme.ACCENT else Theme.LIGHT
			when (r) {
				is Dial -> {
					if (r.s.color != 0) g.fill(left + 3, y + 4, left + 6, y + rowH - 5, r.s.color)
					if (changed(r.s)) g.fill(left, y, left + 2, y + rowH - 1, Theme.LIGHT)
					g.text(fit(r.title, rw - cw - 18), left + 10, ty, ink)
					control(g, r.s, left + rw - cw - 4, y + (rowH - 14) / 2, cw, 13)
				}
				is Ready -> { val use = r.p.change(want) == want; g.text(fit(r.title, rw - (if (use) font.width("Chosen") + 22 else 14)), left + 10, ty, ink); if (use) g.right("Chosen", left + rw - 6, ty, Theme.LEAF) }
			}
		}
		if (rows.isEmpty()) g.middle("Nothing found", left + listW / 2, top + 12, Theme.SUBTITLE)
		if (most > 0) {
			val x = left + listW - 4; val len = max(12, h * seen / rows.size); val y = top + (h - len) * scroll / most
			g.fill(x, top, x + 4, top + h, Theme.BG_DEEP); g.fill(x, y, x + 4, y + len, Theme.GOLD_LINE)
			touch.spot("scroll", x - 1, top, 5, h) { _, py, _ -> val to = { m: Double -> scroll = ((m - top - len / 2) / max(1, h - len) * most + 0.5).toInt().coerceIn(0, most) }; to(py); touch.drag = { _, m -> to(m) } }
		}
	}

	/** A setting in a small space: a bar to drag, or its answer to click. The right button puts back what is in force. */
	private fun control(g: GuiGraphics, s: Setting, x: Int, y: Int, w: Int, h: Int, light: Boolean = false) {
		val v = s.get(want); val new = changed(s)
		if (s.names == null) {
			fun part(n: Int) = ((n - s.first).toFloat() / (s.last - s.first)).coerceIn(0f, 1f)
			val hot = touch.over(x, y, w, h); val by = y + h - 4
			g.right(s.show(v), x + w, y, if (light) (if (new) Theme.INK_GOLD else Theme.INK) else if (new) Theme.ACCENT else Theme.LIGHT)
			g.fill(x, by, x + w, by + 3, if (light) Theme.SUBTITLE else Theme.BG_DEEP)
			g.fill(x, by, x + (w * part(v)).toInt(), by + 3, if (light) Theme.INK_GOLD else if (hot) Theme.FOCUS_LINE else Theme.GOLD_LINE)
			val d = x + ((w - 1) * part(s.get(live))).toInt(); g.fill(d, by - 1, d + 1, by + 4, Theme.MUTED_LINE)
			val k = x + ((w - 3) * part(v)).toInt(); g.fill(k, by - 2, k + 3, by + 5, if (light) Theme.INK else if (hot) Theme.ACCENT else Theme.LIGHT)
		} else {
			val on = s.toggle && v == s.last
			g.fill(x, y - 1, x + w, y + h, if (touch.over(x, y, w, h)) Theme.BTN_HOVER else Theme.BTN)
			g.outline(x, y - 1, w, h + 1, if (on) Theme.LEAF else Theme.MUTED_LINE)
			g.middle(fit(s.show(v), w - 4), x + w / 2, y + (h - 9) / 2 + 1, if (on) Theme.LEAF else if (new) Theme.ACCENT else Theme.LIGHT)
		}
		touch.spot((if (light) "bar:" else "control:") + s.id, x, y - 2, w, h + 3) { px, _, b ->
			rows.firstOrNull { it.id == s.id }?.let { if (selected !== it) { selected = it; textScroll = 0 } }
			when {
				b == 1 -> { Theme.click(); if (new) want = s.set(want, s.get(live)) }
				b != 0 -> {}
				s.names == null -> {
					val to = { m: Double -> val n = (s.first + ((m - x - 1.5) / (w - 3)).coerceIn(0.0, 1.0) * (s.last - s.first)).roundToInt(); if (n != s.get(want)) want = s.set(want, n) }
					to(px); touch.drag = { m, _ -> to(m) }
				}
				else -> { Theme.click(); want = s.after(want) }
			}
		}
	}

	// Parchment --------------------------------------------------------------------------------------------------------

	private fun heading(g: GuiGraphics, s: String, x: Int, y: Int, w: Int) { val t = "${Theme.ORNAMENT}  $s  ${Theme.ORNAMENT}"; g.middle(if (font.width(t) <= w) t else fit(s, w), x + w / 2, y, Theme.INK) }
	/** Wrapped text that scrolls when it does not fit. */
	private fun prose(g: GuiGraphics, s: String, x: Int, y: Int, w: Int, h: Int) {
		val lines = s.split('\n').flatMap { if (it.isEmpty()) listOf(null) else font.split(Component.literal(it), w - 5) }
		val fits = max(1, h / 10)
		textMax = max(0, lines.size - fits); textScroll = textScroll.coerceIn(0, textMax)
		lines.drop(textScroll).take(fits).forEachIndexed { i, l -> if (l != null) g.drawString(font, l, x, y + i * 10, Theme.INK, false) }
		if (textMax > 0) { val len = max(8, h * fits / lines.size); val ty = y + (h - len) * textScroll / textMax; g.fill(x + w - 2, y, x + w, y + h, 0x40000000); g.fill(x + w - 2, ty, x + w, ty + len, Theme.INK_MUTED) }
	}
	private fun note(g: GuiGraphics, s: String, x: Int, y: Int, w: Int, color: Int = Theme.INK_GOLD): Int {
		var at = y; for (l in font.split(Component.literal(s), w)) { g.drawString(font, l, x, at, color, false); at += 10 }
		return at + 4
	}

	private fun detail(g: GuiGraphics) {
		val r = selected ?: return
		val x = detailX + 8; val tw = detailW - 16; var y = top + 8
		val bottom = if (h >= 150) top + h - 50 else top + h - 8
		if (h >= 150) strip(g, x, top + h - 44, tw)
		heading(g, r.title, x, y, tw); y += 14
		when (r) {
			is Dial -> {
				val s = r.s
				if (s.names != null) {
					val n = s.names.size; val bw = (tw - 3 * (n - 1)) / n
					s.names.forEachIndexed { i, o -> val v = s.first + i; touch.button(g, x + i * (bw + 3), y, bw, 16, o, gold = s.get(want) == v, name = "${s.id}=$o") { want = s.set(want, v) } }
					y += 21
				} else {
					control(g, s, x, y, tw, 14, true); y += 17
					g.text(fit(s.low, tw / 2), x, y, Theme.INK_MUTED); g.right(s.high, x + tw, y, Theme.INK_MUTED); y += 11
					val bw = min(34, (tw - 6) / 3)
					touch.button(g, x, y, bw, 14, "-") { want = s.move(want, -1) }
					touch.button(g, x + bw + 3, y, bw, 14, "+") { want = s.move(want, 1) }
					y += 18
				}
				(trouble() ?: warning().takeIf { s.page == Page.CARDS || s.page == Page.FRAMES })?.let { y = note(g, it, x, y, tw, Theme.INK_ERROR) }
				s.note(want)?.let { y = note(g, it, x, y, tw) }
				prose(g, s.help + if (changed(s)) "\n\nNot applied yet. In force: ${s.show(s.get(live))}." else "", x, y, tw, bottom - y)
			}
			is Ready -> {
				val to = r.p.change(want)
				touch.button(g, x, y, min(100, tw * 3 / 5), 16, if (to == want) "Chosen" else "Choose", to != want, true, "choose") { want = to; say("${r.title} filled in") }
				y += 21
				(trouble() ?: warning().takeIf { to == want })?.let { y = note(g, it, x, y, tw, Theme.INK_ERROR) }
				// Tried on two opposite drafts, so that only what the preset itself decides is listed.
				val low = r.p.change(settings.fold(want) { c, s -> s.set(c, s.first) }); val high = r.p.change(settings.fold(want) { c, s -> s.set(c, s.last) })
				prose(g, r.p.about + "\n\n" + settings.filter { it.get(low) == it.get(high) }.joinToString("\n") { "${it.title}: ${it.show(it.get(low))}" }, x, y, tw, bottom - y)
			}
		}
	}

	/** Which card the coming frames would come from. */
	private fun strip(g: GuiGraphics, x: Int, y: Int, w: Int) {
		val caption = if (w > 330) "The next frames, as chosen" else "Next frames"; g.text(caption, x, y, Theme.INK_MUTED)
		var at = x + w
		for ((name, color) in listOf("extra" to 0, helper to Theme.LEAF, main to Theme.ACCENT)) {
			at -= font.width(name); if (at - 11 < x + font.width(caption) + 6) break
			g.text(name, at, y, Theme.INK_MUTED); at -= 11
			g.fill(at, y, at + 8, y + 8, Theme.BG_DARK)
			if (color == 0) hatch(g, at + 1, y + 1, 6, 6, Theme.GOLD_LINE) else g.fill(at + 1, y + 1, at + 7, y + 7, color)
			at -= 8
		}
		val sy = y + 12; val sh = 24
		g.fill(x, sy, x + w, sy + sh, Theme.BG_DEEP); g.outline(x, sy, w, sh, Theme.MUTED_LINE)
		val two = want.cards != 1
		val part = if (!two) 0 else if (want.manual && want.native) want.allocation else if (LevelFrame.sharing) (LevelFrame.share * 100).roundToInt() else if (want.cards == 2) 50 else 0
		val makers = listOfNotNull(Theme.ACCENT.takeIf { want.genA }, Theme.LEAF.takeIf { want.genB })
		var i = 0; var frame = 0
		fun cell(i: Int) = x + 3 + i * (w - 4) / 24
		while (i < 24) {
			g.fill(cell(i), sy + 3, cell(i + 1) - 2, sy + sh - 3, if ((frame + 1) * part / 100 > frame * part / 100) Theme.LEAF else Theme.ACCENT); i++
			if (makers.isNotEmpty() && i < 24) { hatch(g, cell(i), sy + 3, cell(i + 1) - 2 - cell(i), sh - 6, makers[frame % makers.size]); i++ }
			frame++
		}
	}
	/** Stripes, for pictures made rather than drawn. */
	private fun hatch(g: GuiGraphics, x: Int, y: Int, w: Int, h: Int, color: Int) {
		for (r in 0 until h) { var a = -(r % 4); while (a < w) { val from = max(0, a); val to = min(w, a + 2); if (to > from) g.fill(x + from, y + r, x + to, y + r + 1, color); a += 4 } }
	}

	// Overview ---------------------------------------------------------------------------------------------------------

	private class Card(val name: String, val color: Int, val history: FloatArray, val ms: String, val does: String, val part: Int, val under: String)
	private var cards: List<Card> = emptyList()
	private var state = ""; private var figures: List<Pair<String, String>> = emptyList()
	private var age = 0
	/** Read now and then, so that they can be read. */
	override fun tick() { if (++age % 10 == 0) look() }
	private fun look() {
		val both = LevelFrame.sharing; val alone = Config.remote && !both
		fun fsr(version: Int, scale: CardScale) = if (!Config.perCard) (if (Config.fsr > 0) "FSR 1" else "Off") else if (version == 0) "Off" else if (scale.works(version)) scale.status.removePrefix("FSR ") else "$version failed"
		val helped = if (both && Workload.ready) Workload.delivered else if (both) (LevelFrame.share * 100).roundToInt() else 0
		fun ms(v: Double) = if (v > 0) "%.1f ms".format(v) else "-"
		cards = listOf(
			Card(Helper.mainName, Theme.ACCENT, Meter.main, ms(LevelFrame.timer.lastMs), if (both) "Draws ${100 - helped}% of the frames" else "Draws every frame", 100 - helped, if (FrameGen.on && FrameGen.mainDelivering) "Extra frames in %.1f ms each".format(FrameGen.lastMs) else "Makes no extra frames"),
			Card(if (Helper.name == "?") "Second card" else Helper.name, Theme.LEAF, Meter.helper, if (both) ms(Helper.drawMs) else if (alone) ms(Remote.helperMs) else "-", if (both) "Draws $helped% of the frames" else "Draws no frames", helped,
				if (Config.remote) Remote.failure ?: if (Remote.ready) "Extra frames in %.1f ms each".format(Remote.helperMs) else "Extra frames are starting" else "Makes no extra frames"))
		state = when {
			Config.paused -> "The $helper is switched off with F8"
			both && Config.remote -> "Both cards draw, the $helper adds frames"
			both -> "Both cards draw"
			alone -> "The $main draws, the $helper adds frames"
			else -> "The $main draws alone"
		}
		fun n(v: Float) = v.roundToInt().toString()
		figures = listOfNotNull(
			"Frames on screen" to n(Rates.total) + " a second", "Real and extra" to "${n(Rates.real)} and ${n(Rates.generated)}",
			if (Workload.ready) "Without repeats" to "${Workload.fps} a second" else null,
			"Slowest 1% of frames" to if (Workload.ready) "%.1f ms".format(Workload.p99) else "Measuring",
			"Who draws" to arrayOf("Automatic", "Main only", "Both")[Config.cards] + if (TapBase.on && Config.cards == 0) ", " + Auto.reason.replaceFirstChar(Char::lowercase) else "",
			"$main FSR" to fsr(Config.primary, LevelFrame.primaryScale), "$helper FSR" to if (both) fsr(Config.secondary, LevelFrame.helperScale) else "Not drawing",
			"Frames held back" to if (both) "${Config.queue}" else "None",
			if (both) "Copy between cards" to "%.2f ms".format(Helper.downloadMs + Helper.uploadMs) else null,
			if (both && Workload.ready) "Waited for the $helper" to "%.2f ms a frame".format(Workload.waitMs) else null,
			if (both && Workload.ready) "Given and delivered" to "${Workload.assigned}% and ${Workload.delivered}%" else null,
			if (both && Workload.ready) "Late and deferred" to "${Workload.missed} and ${Pace.deferred}" else null,
			"Anti-lag" to if (!Config.antiLag) "Off" else if (AntiLag.age > 0 && AntiLag.holding) "Mouse to picture %.0f ms".format(AntiLag.age) else "On",
			"Ray Regeneration" to if (Config.rayRegen) "On" else "Off")
	}

	private fun overview(g: GuiGraphics) {
		val x = left + 8; val iw = listW - 16; var y = top + 8
		val each = (h - 8) / 2; val graph = (each - 48).coerceIn(12, 90)
		// The same height means the same time on both.
		// A single hitch may stick out of the top, so that it does not flatten the rest.
		val usual = (Meter.main + Meter.helper).filter { it > 0 }.sorted().let { if (it.isEmpty()) 0f else it[it.size * 9 / 10] }
		val most = max(4.0, usual * 1.6)
		for (c in cards) {
			g.text(fit(if (font.width(c.name) <= iw - 44) c.name else Setting.card(c.name), iw - 44), x, y, c.color); g.right(c.ms, x + iw, y, Theme.LIGHT)
			g.history(x, y + 12, iw, graph, most, c.history to c.color)
			val b = y + 16 + graph
			g.text(fit(c.does, iw), x, b, Theme.LIGHT)
			g.bar(x, b + 12, iw, 4, c.part / 100.0, c.color)
			g.text(fit(c.under, iw), x, b + 19, Theme.SUBTITLE)
			y += each
		}
		val dx = detailX + 8; val dw = detailW - 16; y = top + 8
		val trouble = trouble()
		heading(g, if (trouble != null) "Needs attention" else "Right now", dx, y, dw); y += 15
		if (trouble != null) y = note(g, trouble, dx, y, dw, Theme.INK_ERROR)
		else { g.middle(fit(state, dw), dx + dw / 2, y, if (Config.paused) Theme.INK_GOLD else Theme.INK_GOOD); y += 14 }
		for ((a, b) in figures) { if (y > top + h - 12) break; g.text(fit(a, dw / 2), dx, y, Theme.INK_MUTED); g.right(fit(b, dw / 2), dx + dw, y, Theme.INK); y += 11 }
		if (y + 38 < top + h) {
			val fast = max(60f, Meter.rate.max())
			g.text("Frames a second, last minute", dx, y + 5, Theme.INK_MUTED); g.right("${fast.roundToInt()} at most", dx + dw, y + 5, Theme.INK_MUTED)
			g.history(dx, y + 16, dw, min(60, top + h - 8 - y - 16), fast * 1.1, Meter.rate to Theme.LEAF_DARK, ground = 0x30000000)
		}
	}

	// Below ------------------------------------------------------------------------------------------------------------

	private fun buttons(g: GuiGraphics) {
		val y = top + h + 8; var x = left; val n = changes()
		fun b(label: String, enabled: Boolean = true, gold: Boolean = false, name: String = label, act: () -> Unit) { val bw = font.width(label) + 14; touch.button(g, x, y, bw, 20, label, enabled, gold, name, act); x += bw + 5 }
		b(if (n == 0) "Apply" else if (n == 1) "Apply 1 change" else "Apply $n changes", n > 0, n > 0, "Apply", ::apply)
		b("Undo changes", n > 0) { want = live; say("Back to what is in force") }
		b("Close") { onClose() }
		if (System.nanoTime() - statusAt < 6e9 && status.isNotEmpty()) g.text(fit(status, left + w - x - 4), x + 4, y + 6, Theme.LIGHT, true)
		else g.right(fit("DualRDNA", left + w - x), left + w, y + 6, Theme.LIGHT, true)
	}

	// Mouse and keys ---------------------------------------------------------------------------------------------------

	override fun mouseClicked(e: MouseButtonEvent, twice: Boolean): Boolean {
		if (search.isMouseOver(e.x(), e.y())) { focused = search; return super.mouseClicked(e, twice) }
		focused = null
		return touch.press(e.x(), e.y(), e.button()) || super.mouseClicked(e, twice)
	}
	override fun mouseDragged(e: MouseButtonEvent, dx: Double, dy: Double): Boolean { touch.drag?.let { it(e.x(), e.y()); return true }; return super.mouseDragged(e, dx, dy) }
	override fun mouseReleased(e: MouseButtonEvent): Boolean { touch.drag = null; return super.mouseReleased(e) }
	override fun mouseScrolled(mx: Double, my: Double, sx: Double, sy: Double): Boolean {
		val up = if (sy > 0) 1 else -1
		if (sy != 0.0 && my >= top && my < top + h) { if (mx < left + listW) scroll -= up else textScroll -= up; return true }
		return super.mouseScrolled(mx, my, sx, sy)
	}
	override fun keyPressed(e: KeyEvent): Boolean {
		if (DualRDNAClient.settingsKey.matches(e)) { onClose(); return true }
		if (search.isFocused) return super.keyPressed(e)
		val i = rows.indexOf(selected); val r = selected
		fun to(n: Int) { if (n in rows.indices) { selected = rows[n]; textScroll = 0; val seen = max(1, h / rowH); if (n < scroll) scroll = n else if (n >= scroll + seen) scroll = n - seen + 1 } }
		when (e.key()) {
			GLFW.GLFW_KEY_UP -> to(i - 1)
			GLFW.GLFW_KEY_DOWN -> to(i + 1)
			GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_RIGHT -> if (r is Dial) want = r.s.move(want, if (e.key() == GLFW.GLFW_KEY_LEFT) -1 else 1)
			GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> if (r is Ready && r.p.change(want) != want) want = r.p.change(want) else apply()
			GLFW.GLFW_KEY_TAB -> show(Page.entries[(page.ordinal + (if (e.modifiers() and GLFW.GLFW_MOD_SHIFT != 0) Page.entries.size - 1 else 1)) % Page.entries.size])
			else -> return super.keyPressed(e)
		}
		return true
	}

	/** For the unattended test: a real click on what was drawn there, [part] of the way across. */
	internal fun press(name: String, part: Double = 0.5, button: Int = 0) {
		val (x, y) = touch.find(name, part) ?: error("Nothing called $name on screen")
		val e = MouseButtonEvent(x, y, net.minecraft.client.input.MouseButtonInfo(button, 0))
		mouseClicked(e, false); mouseReleased(e)
	}
	internal fun type(text: String) { search.value = text }
	internal val draft: Choices get() = want

	private companion object {
		// Opens where it was left.
		var page = Page.OVERVIEW
		var section = "All"
	}
}
