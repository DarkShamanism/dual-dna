package rdna.dual.client

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.InactivityFpsLimit
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.world.Difficulty
import net.minecraft.world.level.GameType
import net.minecraft.world.level.LevelSettings
import net.minecraft.world.level.WorldDataConfiguration
import net.minecraft.world.level.gamerules.GameRules
import net.minecraft.world.level.levelgen.WorldOptions
import net.minecraft.world.level.levelgen.presets.WorldPresets
import net.minecraft.world.flag.FeatureFlags
import org.slf4j.LoggerFactory
import rdna.dual.client.menu.Meter
import rdna.dual.client.tap.TapBase

/** Unattended benchmark in a fixed world and view: steps through modes, logs BENCH lines, then quits. */
object Bench {
	private val log = LoggerFactory.getLogger("dualrdna-bench")
	private const val WORLD = "dualrdna-bench"
	private class Mode(val scale: Float, val cards: Int, val share: Float, val lag: Int, val copy: Boolean, val compact: Boolean, val cull: Boolean, val fsr: Int, val tight: Boolean, val framegen: Boolean)
	/** Optional pacing rule per mode, from -Ddualrdna.rules. */
	private val names = System.getProperty("dualrdna.rules")?.split(",") ?: emptyList()
	private val modes = Config.benchModes.split(",").map { val f = it.split(":"); Mode(f[0].toFloat(), f[1].toInt(), f.getOrNull(2)?.toFloatOrNull() ?: 0f, f.getOrNull(3)?.toIntOrNull() ?: 2, f.getOrNull(4) != "0", f.getOrNull(5) != "0", f.getOrNull(6) != "0", f.getOrNull(7)?.toIntOrNull() ?: 0, f.getOrNull(5) != "2", f.getOrNull(8) == "1") }
	private val frames = ArrayList<Long>(1 shl 16)
	private var last = 0L
	private var opened = false
	private var ticks = 0
	private var drawn = 0
	private var settled = 0
	private var chunks = 0
	private var index = -1
	private var phaseStart = 0L
	private var measuring = false
	private var leaving = false; private var left = 0

	fun install() {
		if (Config.shots) java.io.File("dualrdna").listFiles { f -> f.name.startsWith("mode-") }?.forEach { it.delete() }
		ClientTickEvents.END_CLIENT_TICK.register { tick(it) }
	}

	/** Called once per rendered world frame. */
	fun frame() {
		drawn++
		val now = System.nanoTime()
		if (measuring) frames.add(now - last)
		last = now
		if (Config.pan) swing(Minecraft.getInstance())
		if (Config.fly != 0) fly(Minecraft.getInstance())
	}

	private const val SWING = 300
	private val pitch = System.getProperty("dualrdna.pitch")?.toFloatOrNull() ?: 22f
    private const val SHOT_AT = 900
	internal var step = 0; private set
	/** Swings the camera sideways and around, passing the usual view at full speed every [SWING] frames. */
	private fun swing(mc: Minecraft) {
		val p = mc.player ?: return
		if (index < 0 || index >= modes.size) return
		// The picture on screen is some frames behind the camera.
		// At its fastest it stops dead, for comparing the moving picture with the average of still ones.
		if (RayRegenTest.on && step >= RayRegenTest.STOP) step--
		if (++step == SHOT_AT + 1 + (if (LevelFrame.sharing) Config.queue else 0) && Config.shots && !Config.watch) shoot()
		val s = kotlin.math.sin(step * 2 * Math.PI / SWING)
		p.yRot = (-45 + 12 * s).toFloat(); p.yRotO = p.yRot; p.yHeadRot = p.yRot; p.xRot = pitch; p.xRotO = pitch
		p.setPos(3 * s, 150.0, -3 * s); p.xo = p.x; p.yo = p.y; p.zo = p.z; p.xOld = p.x; p.yOld = p.y; p.zOld = p.z
	}
	private var flown = 0.0
	private var flyAt = 0L
	private fun fly(mc: Minecraft) {
		val p = mc.player ?: return
		val now = System.nanoTime()
		if (index in 0..modes.size - 3 && flyAt != 0L) flown += (now - flyAt) / 1e9 * 40 * Config.fly
		flyAt = now
		if (index < 0) return
		p.setPos(0.5 + flown, 150.0, 0.5 + flown); p.xo = p.x; p.yo = p.y; p.zo = p.z; p.xOld = p.x; p.yOld = p.y; p.zOld = p.z
	}
	private val menuTest = System.getProperty("dualrdna.testSettings") == "1"
	private var at = 0
	/** Goes through the menu with real clicks and keys. */
	private val script: List<(Minecraft) -> Unit> by lazy {
		val s = ArrayList<(Minecraft) -> Unit>()
		fun Minecraft.menu() = screen as CardScreen
		fun click(name: String, part: Double = 0.5, button: Int = 0) { s += { it.menu().press(name, part, button) } }
		/** Opens a tab, picks a line and an answer. */
		fun pick(tab: String, id: String, answer: String) { click("tab:$tab"); click("row:$id"); click("$id=$answer") }
		fun check(what: String, ok: (Minecraft) -> Boolean) { s += { log.info("BENCH {} {}", what, if (ok(it)) "works" else "FAILED") } }
		fun picture(name: String) { s += { mc -> net.minecraft.client.Screenshot.takeScreenshot(mc.mainRenderTarget) { img -> val f = java.io.File("dualrdna").apply { mkdirs() }.resolve("menu-$name.png"); img.use { it.writeToFile(f) } } } }
		fun key(k: Int) { s += { it.screen!!.keyPressed(net.minecraft.client.input.KeyEvent(k, 0, 0)) } }
		fun press(k: Int) { s += { net.minecraft.client.KeyMapping.click(com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM.getOrCreate(k)) } }
		fun reopen(set: () -> Unit) { s += { it.setScreen(null); set(); it.setScreen(CardScreen()) } }
		fun wait(steps: Int) = repeat(steps) { s += {} }
		val plain = { Config.match = false; Config.experimental = false; Config.fsr = 0; Config.framegen = false; Config.primary = 0; Config.secondary = 0; Config.mainSharp = 0f; Config.helperSharp = 0f; Config.mainGen = false; Config.helperGen = false; Config.cards = 1; Config.manual = false; Config.allocation = 20; Config.antiLag = false; Config.rayRegen = false }

		s += { mc -> Integer.getInteger("dualrdna.menuWidth")?.let { mc.window.setWindowed(it, it * 9 / 16) }; Integer.getInteger("dualrdna.menuScale")?.let { mc.options.guiScale().set(it); mc.resizeDisplay() } }
		// From nearly the opposite, so that every setting the preset should change does.
		reopen { Config.experimental = true; Config.cards = 2; Config.primary = 3; Config.secondary = 3; Config.mainSharp = 0.5f; Config.helperSharp = 0.5f
			Config.mainGen = true; Config.helperGen = true; Config.delay = 5; Config.compact = false; Config.manual = true; Config.tuneDelay = true }
		click("tab:PRESETS"); click("row:preset:Smooth"); click("choose"); picture("presets"); click("Apply")
		check("smooth preset") { Config.cards == 1 && Config.primary == 0 && Config.secondary == 0 && Config.mainSharp == 0f && Config.helperSharp == 0f && !Config.mainGen && !Config.helperGen && Config.delay == 3 && Config.compact && !Config.manual && !Config.tuneDelay }

		reopen(plain)
		click("tab:PRESETS"); click("row:preset:Most frames"); click("choose"); click("tab:CARDS"); wait(20); picture("cards")
		check("nothing changes before Apply") { !Config.experimental && Config.primary == 0 && !Config.mainGen }
		click("tab:FRAMES"); click("row:version"); picture("frames"); click("Undo changes"); check("undo") { it.menu().draft.let { d -> d.a == 0 && !d.genA } }
		click("tab:OVERVIEW"); wait(20); picture("overview")

		pick("PACING", "lag", "On"); picture("pacing"); pick("RAYS", "rays", "On"); picture("rays")
		check("both wait") { !Config.antiLag && !Config.rayRegen }; click("Apply"); check("anti-lag and Ray Regeneration apply") { Config.antiLag && Config.rayRegen }
		pick("RAYS", "rays", "Off"); pick("PACING", "lag", "Off"); click("Apply"); check("switching both off") { !Config.antiLag && !Config.rayRegen }

		reopen(plain)
		click("tab:WORKLOAD"); click("control:shareB", 0.5); check("helper share, and it frees the second card") { it.menu().draft.let { d -> d.manual && d.allocation == 30 && d.cards == 0 } }
		click("row:shareA"); click("bar:shareA", 0.75); check("linked main share") { it.menu().draft.allocation == 15 }; picture("workload")
		click("control:shareB", 0.0); check("no share") { it.menu().draft.allocation == 0 }; click("control:shareB", 0.999); check("most share") { it.menu().draft.allocation == 60 }
		click("-"); check("minus button") { it.menu().draft.allocation == 59 }
		click("control:shareB", 0.5, 1); check("right click puts back") { it.menu().draft.allocation == Config.allocation }

		reopen(plain)
		pick("CARDS", "a", "3.1.6"); pick("CARDS", "sharpA", "50%"); check("the other card is left alone") { it.menu().draft.let { d -> d.a == 3 && d.b == 0 && d.sharpB == 0 } }
		click("Apply"); check("menu apply") { Config.experimental && Config.primary == 3 && Config.secondary == 0 && Config.mainSharp == 0.5f && Config.helperSharp == 0f && !Config.mainGen }
		click("section:Both cards"); click("control:cards"); click("section:All"); pick("CARDS", "b", "4.1.2"); picture("warning")
		s += { it.menu().type("mouse") }; wait(1); picture("search"); check("search") { it.menu().press("row:lag"); true }; s += { it.menu().type("") }
		click("Close"); check("close") { it.screen == null }

		press(org.lwjgl.glfw.GLFW.GLFW_KEY_F7); wait(1); check("F7 opens") { it.screen is CardScreen }
		pick("FRAMES", "genB", "On"); pick("CARDS", "cards", "Main only"); pick("CARDS", "a", "Off"); pick("CARDS", "b", "Off")
		// With the keyboard: the line below, its next answer, and back.
		click("row:a"); key(org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN); key(org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT); check("arrow keys") { it.menu().draft.sharpA == 3 }; key(org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT)
		key(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER)
		check("helper alone") { Config.primary == 0 && Config.secondary == 0 && Config.helperGen && !Config.mainGen && Config.remote && Config.cards == 1 && Config.mainSharp == 0.5f }
		click("tab:OVERVIEW"); wait(30); picture("alone")
		key(org.lwjgl.glfw.GLFW.GLFW_KEY_F7); check("F7 closes") { it.screen == null }
		press(org.lwjgl.glfw.GLFW.GLFW_KEY_F8); wait(1); check("F8 off") { Config.paused && !Config.remote && Config.helperGen }
		press(org.lwjgl.glfw.GLFW.GLFW_KEY_F8); wait(1); check("F8 on") { !Config.paused && Config.remote }

		// Both cards at work, for the graphs.
		reopen { plain(); Config.cards = 2; Meter.clear() }
		click("tab:OVERVIEW"); wait(200); picture("both")
		for (n in listOf(2, 4, 5)) { s += { it.options.guiScale().set(n); it.resizeDisplay() }; wait(2); picture("both-scale$n"); click("tab:CARDS"); click("row:b"); picture("cards-scale$n"); click("tab:OVERVIEW") }
		s += { it.setScreen(null); it.options.guiScale().set(3); it.resizeDisplay(); plain()
			for (c in listOf("main fsr 3", "helper fsr 2", "quality quality", "main framegen on", "helper framegen off")) it.connection!!.sendCommand("dualrdna percard $c")
			log.info("BENCH commands {}", if (Config.experimental && Config.primary == 3 && Config.secondary == 2 && Config.quality == 2 && Config.mainGen && !Config.helperGen) "work" else "FAILED")
			it.connection!!.sendCommand("dualrdna percard off") }
		s
	}

	private fun shoot() {
		val shot = "mode-$index-s${modes[index].scale}-c${modes[index].cards}-f${modes[index].fsr}.png"
		net.minecraft.client.Screenshot.takeScreenshot(Minecraft.getInstance().mainRenderTarget) { img ->
			val f = java.io.File("dualrdna").apply { mkdirs() }.resolve(shot)
			img.use { it.writeToFile(f) }
		}
	}

	private fun tick(mc: Minecraft) {
		if (mc.level == null) {
			// Back in the menu at the end: it must keep moving there too.
			if (leaving) { if (++left == 20) Watch.reset() else if (left == 60) { log.info("BENCH menu: {}", Watch.drain()); log.info("BENCH done"); mc.stop() }; return }
			if (!opened && mc.overlay == null && mc.screen != null && ++ticks > 20) { opened = true; ticks = 0; open(mc, mc.screen!!) }
			return
		}
		if (mc.player == null) return
		ticks++
		if (ticks == 1) {
			mc.options.pauseOnLostFocus = false
			mc.options.enableVsync().set(Config.vsync)
			mc.options.framerateLimit().set(260)
			mc.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED)
			mc.options.renderDistance().set(Config.benchDistance)
			mc.options.hideGui = !Config.hand
			mc.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN)
			mc.options.broadcastOptions()
		}
		if (menuTest && at < script.size) {
			// One step for every three pictures the game has drawn, so that what a step changed is on screen before the next one.
			if (ticks >= 12 && drawn >= 3) { drawn = 0; try { script[at](mc) } catch (e: Throwable) { log.error("BENCH menu step {} FAILED", at, e) }; at++ }
			if (at == script.size) ticks = 12
			return
		}
		if (ticks == 20) for (c in listOf("time set noon", "gamerule advance_time false", "gamerule advance_weather false", "weather clear", "tick unfreeze", "kill @e[type=cow]", "tp @a 0 150 0 -45 22") + if (Config.hand) listOf("gamemode creative @a", "item replace entity @a weapon.mainhand with diamond_sword") else listOf("gamemode spectator @a")) {
			val s = mc.singleplayerServer!!
			s.execute { s.commands.performPrefixedCommand(s.createCommandSourceStack(), c) }
		}
		// Shiny floors with things to mirror, for judging reflections.
		if (ticks == 24 && System.getProperty("dualrdna.mirrors") == "1") for (c in listOf("fill -4 140 -4 44 140 44 iron_block", "fill 6 140 6 14 140 40 gold_block", "fill 18 140 6 26 140 40 polished_andesite", "fill 30 140 6 38 140 40 smooth_quartz",
			"fill 10 141 20 11 149 21 red_concrete", "fill 22 141 20 23 149 21 sea_lantern", "fill 34 141 20 35 149 21 blue_concrete", "fill 2 141 42 44 150 42 oak_planks", "fill 42 141 2 42 150 42 lime_concrete")) command(mc, c)
		if (Config.hand) mc.player!!.abilities.flying = true
		// Leave the mouse to whoever is using the computer, and keep the view fixed.
		mc.mouseHandler.releaseMouse()
		if (ticks > 20 && !(Config.pan && index >= 0)) mc.player!!.let { it.yRot = -45f; it.xRot = pitch; it.yRotO = -45f; it.xRotO = pitch }
		if (index < 0) {
			val loaded = mc.level!!.chunkSource.loadedChunksCount
			settled = if (ticks > 60 && loaded == chunks && mc.levelRenderer.hasRenderedAllSections()) settled + 1 else 0
			chunks = loaded
			if (ticks % 200 == 0) log.info("loading, {} chunks, {} sections visible", chunks, mc.levelRenderer.countRenderedSections())
			if (settled > 80 + Config.settle * 20 || ticks > 20 * 240) {
				if (settled <= 80) log.warn("BENCH world never settled, numbers include loading")
				log.info("BENCH start {}x{} distance {} chunks {} sections {}", mc.window.width, mc.window.height, Config.benchDistance, chunks, mc.levelRenderer.countRenderedSections())
				next(mc)
			}
			return
		}
		mc.screen?.let { log.warn("BENCH closing {} that opened during the run", it.javaClass.simpleName); mc.setScreen(null) }
		if (mc.debugEntries.isOverlayVisible) { log.warn("BENCH hiding the F3 overlay that opened during the run"); mc.debugEntries.setOverlayVisible(false) }
		val t = (System.nanoTime() - phaseStart) / 1e9
		if (!measuring && t > 1.5) { LevelFrame.timer.drainMean(); Helper.timer?.drainMean(); Trace.drain(); Trace.forgetScreen(); Watch.reset(); AntiLag.drain(); LevelFrame.drainCpuMs(); LevelFrame.drainSkipped(); FrameGen.drain(); for (i in 0..3) Helper.stages.set(i, 0); Mirror.sent = 0; TapBase.sent = 0; Cull.mainOnly = 0; Cull.helperOnly = 0; Cull.both = 0; frames.clear(); freshStart = Workload.freshTotal; helperStart = Workload.helperTotal; phaseStart = System.nanoTime(); measuring = true; if (System.getProperty("dualrdna.record") == "1") Recorder.start("$index", 1e4) }
		else if (measuring && t > Config.benchSeconds && (!Config.pan || RayRegenTest.on || step > SHOT_AT + 5)) { report(); next(mc) }
	}

	private var freshStart = 0L
    private var helperStart = 0L
    private fun report() {
		measuring = false; Recorder.stop()
		if (Config.shots && !Config.pan && !Config.watch) shoot()
		val m = modes[index]
		val s = frames.sorted()
		val cpu = LevelFrame.drainCpuMs()
		val mean = s.average() / 1e6
        if (TapBase.on) {
            val count = Workload.freshTotal-freshStart
            log.info("BENCH fresh %.1f fps, helper %.1f%% of fresh frames, %d repeats".format(
                count * 1e9 / (System.nanoTime()-phaseStart),
                (Workload.helperTotal-helperStart)*100.0/count.coerceAtLeast(1L), s.size-count))
        }
		log.info("BENCH sections per frame: main only %.0f, helper only %.0f, both %.0f, sent to helper %.0f KB".format(Cull.mainOnly.toDouble() / s.size, Cull.helperOnly.toDouble() / s.size, Cull.both.toDouble() / s.size, (Mirror.sent + TapBase.sent) / 1024.0 / s.size))
		if (TapBase.on && LevelFrame.sharing) { log.info("BENCH {}", Pace); log.info("BENCH light {}", "fast %b tight %b share %.2f queue %d travel %.1f toRAM %.1f".format(Config.fast, Config.tightFrames, Pace.share, Config.queue, Pace.trip, Helper.downloadMs)) }
		log.info("BENCH between pictures finished for the screen: {}", Trace.screenTimes())
		log.info("BENCH running {}", DualRDNAClient.running())
		log.info("BENCH antilag {}", AntiLag.drain())
		if (Config.rayRegen) log.info("BENCH ray regeneration: {}", RayRegen.status)
		log.info("BENCH rates {} total, {} real, {} generated", Rates.total, Rates.real, Rates.generated)
		if (Config.perCard) log.info("BENCH providers {} / {}", LevelFrame.primaryScale.status, LevelFrame.helperScale.status)
		if (m.framegen || Config.perCard && (Config.mainGen || Config.helperGen)) { log.info("BENCH frame generation {}: {}", FrameGen.problem ?: FrameGen.provider, FrameGen.drain()); log.info("BENCH frame generation chances to show, % of a frame: {}", Between.chances()); FrameGenTest.drain() }
		if (Config.watch) log.info("BENCH shown: {}", Watch.drain())
		if (TapBase.on) log.info("BENCH helper frame, ms after it began, 10/50/90th: {}", Trace.drain())
		val st = Helper.stages; val hn = maxOf(1, st.get(3)) * 1e6
		log.info("BENCH helper per frame: issue %.2f, issued to drawn %.2f, idle %.2f, to RAM %.2f ms, GPU mean %.2f".format(st.get(0) / hn, st.get(1) / hn, st.get(2) / hn, Helper.downloadMs, Helper.timer?.drainMean() ?: 0.0))
		log.info("BENCH worst frames: %s ms, %d over 30 ms; helper frames %s".format(s.takeLast(5).joinToString { "%.0f".format(it / 1e6) }, s.count { it > 30_000_000 }, LevelFrame.drainSkipped()) + "; helper behind by up to %d MB, held up %d ms, slowest frame at %.1f s".format(Helper.peak shr 20, Helper.heldUp / 1_000_000, frames.subList(0, frames.indexOf(s.last())).sum() / 1e9)); Helper.peak = 0; Helper.heldUp = 0
		log.info("BENCH scale %.2f fsr %d (%.2f ms) cards %d lag %d copy %b compact %b tight %b | %.1f fps | frame %.2f ms, 50/90/99th %.2f %.2f %.2f | main GPU %.2f ms | world CPU %.2f wait %.2f ms | helper GPU %.2f upload %.2f ms, share %.2f | n %d".format(
			m.scale, m.fsr, if (Fsr1.instead && m.fsr > 0) Fsr1.lastMs else if (Fsr.on) Fsr.lastMs else 0.0, m.cards, m.lag, m.copy, m.compact, m.tight, 1000 / mean, mean, s[s.size / 2] / 1e6, s[(s.size * 0.9).toInt()] / 1e6, s[(s.size * 0.99).toInt()] / 1e6, LevelFrame.timer.drainMean(), cpu.first, cpu.second,
			Helper.drawMs, Helper.uploadMs, if (LevelFrame.sharing) LevelFrame.share else 0f, s.size))
	}

	private fun next(mc: Minecraft) {
		if (index == modes.size - 1 && Config.watch && !leaving) { leaving = true; mc.execute { mc.disconnectFromWorld(net.minecraft.network.chat.Component.literal("done")) }; return }
		if (leaving) return
		if (++index >= modes.size) { log.info("BENCH done"); mc.stop(); return }
		System.getProperty("dualrdna.lags")?.split(",")?.getOrNull(index)?.let { Config.antiLag = it == "1" }
		System.getProperty("dualrdna.rays")?.split(",")?.getOrNull(index)?.let { Config.rayRegen = it == "1"; RayRegen.changed(); log.info("BENCH ray regeneration {}", it) }
		System.getProperty("dualrdna.roughs")?.split(",")?.getOrNull(index)?.let { RayRegen.rough = it.toFloat() }
		System.getProperty("dualrdna.raykeys")?.split(",")?.getOrNull(index)?.let { RayRegen.settings(it); log.info("BENCH ray keys {}", it) }
		RayRegenTest.step(index)
		names.getOrNull(index)?.let { log.info("BENCH pace rule {}", it); Pace.rule(it) }
		modes[index].let { Config.scale = it.scale; Config.cards = it.cards; Config.share = it.share; Config.lag = it.lag; Config.shaderLag = it.lag; Config.copy = it.copy; Config.compact = it.compact; PixelCodec.tight = it.tight; Config.cull = it.cull; Config.fsr = it.fsr; Config.framegen = it.framegen }
		System.getProperty("dualrdna.codecs")?.split(",")?.getOrNull(index)?.let { Config.tightFrames = it=="1" }
        System.getProperty("dualrdna.aheads")?.split(",")?.getOrNull(index)?.let { Config.ahead = it.toInt() }
        System.getProperty("dualrdna.patients")?.split(",")?.getOrNull(index)?.let { Config.patient = it=="1" }
        System.getProperty("dualrdna.steadies")?.split(",")?.getOrNull(index)?.let { Config.steady = it=="1" }
        System.getProperty("dualrdna.fasts")?.split(",")?.getOrNull(index)?.let { Config.fast = it=="1"; Workload.reset() }
        System.getProperty("dualrdna.targets")?.split(",")?.getOrNull(index)?.let {
            Config.manual = it.toInt() >= 0
            Config.allocation = it.toInt().coerceIn(0,60)
            Workload.reset()
        }
        System.getProperty("dualrdna.combos")?.split(",")?.getOrNull(index)?.let { mode ->
			Config.experimental = mode != "base"
			if (Config.experimental) {
				Config.primary = mode[0].digitToInt()
				Config.secondary = mode[1].digitToInt()
				Config.mainGen = mode[2] == '1'
				Config.helperGen = mode[3] == '1'
				Config.genVersion = mode.getOrNull(4)?.digitToInt() ?: 4
				mode.getOrNull(5)?.let { Config.mainSharp = it.digitToInt() / 4f; Config.helperSharp = Config.mainSharp }
				Config.quality = mode.getOrNull(6)?.digitToInt() ?: 2
				Config.keepHere = mode.getOrNull(7) != '0'
			}
			log.info("BENCH combo {}", mode)
		}
		phaseStart = System.nanoTime(); step = 0
		// Still clouds and water make the pictures comparable.
		if (index == 0 && Config.shots) command(mc, "tick freeze")
		if (Config.stress) stress(mc)
	}

	private fun command(mc: Minecraft, c: String) {
		val s = mc.singleplayerServer!!
		s.execute { s.commands.performPrefixedCommand(s.createCommandSourceStack(), c) }
	}

	private fun stress(mc: Minecraft) {
		val what = when (index) {
			2 -> { mc.options.improvedTransparency().set(true); mc.levelRenderer.allChanged(); command(mc, "summon cow 6 150 6 {NoAI:1b,NoGravity:1b,Glowing:1b}"); "fancy transparency and a glowing cow" }
			3 -> { mc.window.setWindowed(1600, 900); "window 1600x900" }
			4 -> { mc.connection!!.sendCommand("dualrdna scale 3"); mc.connection!!.sendCommand("dualrdna"); "commands" }
			5 -> { mc.window.setWindowed(2300, 1300); mc.reloadResourcePacks(); "window 2300x1300 and resource reload" }
			6 -> { if (!iris("reload")) return; "shader reload" }
			7, 8 -> { if (!iris("toggleShaders", mc, index == 8)) return; "shaders " + if (index == 8) "on" else "off" }
			else -> return
		}
		log.info("STRESS {}", what)
	}

	private fun iris(name: String, vararg args: Any): Boolean {
		if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("iris")) return false
		Class.forName("net.irisshaders.iris.Iris").methods.first { it.name == name }.invoke(null, *args)
		return true
	}

	private fun open(mc: Minecraft, screen: Screen) {
		val flows = mc.createWorldOpenFlows()
		if (mc.levelSource.levelExists(WORLD)) flows.openWorld(WORLD) { log.error("BENCH could not open world"); mc.stop() }
		else flows.createFreshLevel(WORLD,
			LevelSettings(WORLD, GameType.SPECTATOR, false, Difficulty.PEACEFUL, true, GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT),
			WorldOptions(20261225L, true, false), WorldPresets::createNormalWorldDimensions, screen)
	}
}
