package rdna.dual.client.menu

import rdna.dual.client.AntiLag
import rdna.dual.client.Config
import rdna.dual.client.Helper
import rdna.dual.client.LevelFrame
import rdna.dual.client.RayRegen
import rdna.dual.client.Workload
import kotlin.math.roundToInt

/** Everything the menu can change. A draft of it is edited, and nothing happens before Apply. */
data class Choices(val cards: Int, val a: Int, val b: Int, val match: Boolean, val quality: Int, val sharpA: Int, val sharpB: Int,
	val genA: Boolean, val version: Int, val genB: Boolean, val delay: Int, val compact: Boolean,
	val manual: Boolean = Config.manual, val allocation: Int = Config.allocation,
	val policy: Int = Config.policy, val tune: Boolean = Config.tuneDelay, val tight: Boolean = Config.tightFrames,
	val lag: Boolean = Config.antiLag, val rays: Boolean = Config.rayRegen) {
	/** The cards only hand each other finished frames of the game's own size. Manual shares work only then. */
	val native get() = a == 0 && b == 0 && !genA && !genB

	fun apply() {
		Config.cards = cards; Config.primary = a; Config.secondary = b; Config.match = match; Config.quality = quality
		Config.mainSharp = sharpA / 4f; Config.helperSharp = sharpB / 4f
		Config.mainGen = genA; Config.genVersion = version; Config.helperGen = genB
		Config.delay = delay; Config.compact = compact
		Config.manual = manual; Config.allocation = allocation; Config.policy = policy
		Config.tuneDelay = tune; Config.tightFrames = tight
		Config.antiLag = lag
		if (Config.rayRegen != rays) { Config.rayRegen = rays; RayRegen.changed() }
		Workload.changed()
		Config.experimental = true; Config.paused = false
		Config.save()
	}

	companion object {
		/** What is in force, however it was set. */
		fun current() = if (Config.experimental) saved() else {
			val v = if (Config.fsr > 0) 1 else 0
			val s = (Config.sharpness * 4).roundToInt()
			Choices(Config.cards, v, v, Config.match, if (Config.fsr > 0) Config.fsr else 2, s, s, Config.framegen, 4, false, Config.delay, Config.compact)
		}
		private fun saved() = Choices(Config.cards, Config.primary, Config.secondary, Config.match && Config.primary == Config.secondary, Config.quality,
			(Config.mainSharp * 4).roundToInt(), (Config.helperSharp * 4).roundToInt(), Config.mainGen, Config.genVersion, Config.helperGen, Config.delay, Config.compact)
		/** Choices saved while they were not in force yet show up as changes to apply. */
		fun draft() = if (!Config.experimental && (Config.primary > 0 || Config.secondary > 0 || Config.mainGen || Config.helperGen)) saved() else current()
	}
}

enum class Page(val title: String, vararg val shorter: String) {
	OVERVIEW("Overview"), CARDS("Cards"), FRAMES("Frame generation", "Frame gen", "Frames"), WORKLOAD("Workload"), PACING("Pacing"), RAYS("Ray Regeneration", "Ray Regen", "Rays"), PRESETS("Presets")
}

/** One thing to choose. [names] are the answers, counted from [first]; without them it is a number from [first] to [last]. */
class Setting(val id: String, val title: String, val page: Page, val section: String, val help: String, val names: List<String>? = null,
	val first: Int = 0, val last: Int = first + (names?.size ?: 1) - 1, val unit: String = "", val low: String = "", val high: String = "", val color: Int = 0,
	/** What to know about it right now, if anything. */
	val note: (Choices) -> String? = { null },
	val get: (Choices) -> Int, val set: (Choices, Int) -> Choices) {
	val toggle = names === ONOFF
	fun show(v: Int) = names?.getOrNull(v - first) ?: "$v$unit"
	/** The next answer, starting over after the last. */
	fun after(c: Choices) = set(c, if (get(c) >= last) first else get(c) + 1)
	fun move(c: Choices, by: Int) = (get(c) + by).coerceIn(first, last).let { if (it == get(c)) c else set(c, it) }

	companion object {
		val ONOFF = listOf("Off", "On")
		private val VERSIONS = listOf("Off", "1", "2.3.4", "3.1.6", "4.1.2")
		private val SHARP = listOf("None", "25%", "50%", "75%")
		private fun Boolean.n() = if (this) 1 else 0
		fun card(name: String) = name.removePrefix("AMD Radeon ").let { if (it.isBlank() || it == "?") "second card" else it }

		fun all(): List<Setting> {
			val main = card(Helper.mainName); val helper = card(Helper.name)
			val gold = Theme.ACCENT; val leaf = Theme.LEAF
			val rests = { c: Choices -> if (c.native) null else "Rests while FSR or frame generation is on." }
			return listOf(
				Setting("cards", "Who draws", Page.CARDS, "Both cards", "Automatic tries both cards now and then and keeps whichever way is faster.\n\nMain only leaves all drawing to the $main. The $helper can still make extra frames.\n\nBoth always shares the frames.",
					listOf("Automatic", "Main only", "Both"), get = { it.cards }, set = { c, v -> c.copy(cards = v) }),
				Setting("quality", "Drawn at", Page.CARDS, "Both cards", "The size at which the world is drawn before FSR enlarges it. Native keeps the full size and only smooths edges. Performance draws the least and gives the most frames.",
					listOf("Native", "Quality", "Balanced", "Performance"), 1, note = { if (it.a == 0 && it.b == 0) "Only matters with FSR on." else null }, get = { it.quality }, set = { c, v -> c.copy(quality = v) }),
				Setting("match", "Same FSR on both", Page.CARDS, "Both cards", "Off lets each card have its own version. On keeps them equal: choosing one also sets the other.",
					ONOFF, get = { it.match.n() }, set = { c, v -> c.copy(match = v == 1, b = if (v == 1) c.a else c.b) }),
				Setting("a", "$main FSR", Page.CARDS, main, "The version of AMD FSR that enlarges the frames the $main draws.\n\n4.1.2 looks best and takes the most time. 1 is the quickest and simplest.",
					VERSIONS, color = gold, get = { it.a }, set = { c, v -> c.copy(a = v, b = if (c.match) v else c.b) }),
				Setting("sharpA", "$main sharpening", Page.CARDS, main, "Extra crispness after FSR, for the frames of the $main.",
					SHARP, color = gold, note = { if (it.a == 0) "Only matters with FSR on." else null }, get = { it.sharpA }, set = { c, v -> c.copy(sharpA = v) }),
				Setting("b", "$helper FSR", Page.CARDS, helper, "The version of AMD FSR that enlarges the frames the $helper draws.\n\n4.1.2 takes about three times as long here as on the $main.",
					VERSIONS, color = leaf, get = { it.b }, set = { c, v -> c.copy(b = v, a = if (c.match) v else c.a) }),
				Setting("sharpB", "$helper sharpening", Page.CARDS, helper, "Extra crispness after FSR, for the frames of the $helper.",
					SHARP, color = leaf, note = { if (it.b == 0) "Only matters with FSR on." else null }, get = { it.sharpB }, set = { c, v -> c.copy(sharpB = v) }),

				Setting("genA", "$main extra frames", Page.FRAMES, main, "The $main makes a frame between every two real ones. Does not need FSR.",
					ONOFF, color = gold, get = { it.genA.n() }, set = { c, v -> c.copy(genA = v == 1) }),
				Setting("version", "Generator", Page.FRAMES, main, "Which of AMD's generators the $main uses. 4.0.2 is the newer one, built on a trained network.",
					listOf("3.1.6", "4.0.2"), 3, color = gold, note = { if (!it.genA) "Only matters while the $main makes extra frames." else null }, get = { it.version }, set = { c, v -> c.copy(version = v) }),
				Setting("genB", "$helper extra frames", Page.FRAMES, helper, "The $helper makes a frame between every two real ones, with version 3.1.6, the only one it has. Does not need FSR.\n\nIt can do this while the $main draws every real frame: set Who draws to Main only.",
					ONOFF, color = leaf, get = { it.genB.n() }, set = { c, v -> c.copy(genB = v == 1) }),

				Setting("manual", "Frame share", Page.WORKLOAD, "Sharing", "Adaptive gives each card as much as it can finish in time. Manual follows the two shares below.",
					listOf("Adaptive", "Manual"), note = rests, get = { it.manual.n() }, set = { c, v -> c.copy(manual = v == 1) }),
				Setting("shareA", "$main share", Page.WORKLOAD, "Sharing", "How many of the real frames the $main draws. Moving it also moves the share of the $helper and switches to Manual.",
					null, 40, 100, "%", "Least", "All", gold, { rests(it) ?: if (!it.manual) "Adaptive ignores this target." else null }, { 100 - it.allocation }, { c, v -> c.share(100 - v) }),
				Setting("shareB", "$helper share", Page.WORKLOAD, "Sharing", "How many of the real frames the $helper draws. Moving it also moves the share of the $main and switches to Manual.\n\nAt 0% only the $main draws.",
					null, 0, 60, "%", "None", "Most", leaf, { rests(it) ?: if (!it.manual) "Adaptive ignores this target." else null }, { it.allocation }, { c, v -> c.share(v) }),
				Setting("policy", "Automatic prefers", Page.WORKLOAD, "Sharing", "What Automatic aims for when it chooses between one card and two.\n\nMax FPS takes any gain. Latency wants a clear gain before it adds the second card.",
					listOf("Balanced", "Max FPS", "Latency"), note = { rests(it) ?: if (it.cards != 0) "Only matters while Who draws is Automatic." else null }, get = { it.policy }, set = { c, v -> c.copy(policy = v) }),
				Setting("compact", "Picture data", Page.WORKLOAD, "Between the cards", "How finished pictures travel from one card to the other. Exact is slower and hard to tell apart.",
					listOf("Exact", "Compact"), get = { it.compact.n() }, set = { c, v -> c.copy(compact = v == 1) }),
				Setting("tight", "Tighter compact pixels", Page.WORKLOAD, "Between the cards", "Makes the pictures smaller still, with less colour detail. Experimental.",
					ONOFF, note = { rests(it) ?: if (!it.compact) "Needs Picture data on Compact." else null }, get = { it.tight.n() }, set = { c, v -> c.copy(tight = v == 1) }),

				Setting("delay", "Frames held back", Page.PACING, "Smoothness", "More keeps both cards busy. Fewer feels quicker. Moving it switches Automatic delay off.",
					null, 1, 6, "", "Quicker", "Fuller", note = { if (it.tune && it.native) "Automatic delay chooses this now." else null }, get = { it.delay }, set = { c, v -> c.copy(delay = v, tune = false) }),
				Setting("tune", "Automatic delay", Page.PACING, "Smoothness", "Lets the number of frames held back follow the game, between 2 and 6. With Latency preferred it stops at 3.",
					ONOFF, note = rests, get = { it.tune.n() }, set = { c, v -> c.copy(tune = v == 1) }),
				Setting("lag", "Anti-lag", Page.PACING, "Response", "Starts each frame just in time and reads the mouse as late as it can.\n\nThis is our own version. AMD offers Anti-Lag 2 only to DirectX and Vulkan games, and Minecraft uses OpenGL.",
					ONOFF, note = { if (Config.antiLag) AntiLag.status else null }, get = { it.lag.n() }, set = { c, v -> c.copy(lag = v == 1) }),

				Setting("rays", "AMD Ray Regeneration", Page.RAYS, "Reflections", "AMD's network replaces the shader pack's own smoothing of rough reflections. The shaders reload when you apply this.\n\nIt needs all of these:\n- An RX 9000 card as the main card\n- Complementary shaders\n- Block reflections on in the shader options\n\nThe $helper cannot run it, so while it is on the $main draws every frame. If both cards were drawing, expect far fewer frames.",
					ONOFF, color = gold, note = { if (Config.rayRegen) RayRegen.status else null }, get = { it.rays.n() }, set = { c, v -> c.copy(rays = v == 1) }))
		}
		private fun Choices.share(v: Int) = copy(allocation = v, manual = true, cards = if (cards == 1) 0 else cards)
	}
}

/** Fills in several choices at once. */
class Preset(val name: String, val about: String, val change: (Choices) -> Choices) {
	companion object {
		fun all(): List<Preset> {
			val main = Setting.card(Helper.mainName); val helper = Setting.card(Helper.name)
			return listOf(
				Preset("Best quality", "Both cards at full size with FSR 4.1.2 and exact pictures.") { it.copy(cards = 2, a = 4, b = 4, quality = 1, sharpA = 0, sharpB = 0, genA = false, genB = false, delay = 4, compact = false) },
				Preset("Sharp", "FSR 4.1.2 from a slightly smaller picture, with light sharpening.") { it.copy(cards = 2, a = 4, b = 4, quality = 2, sharpA = 1, sharpB = 1, genA = false, genB = false, delay = 4, compact = true) },
				// Measured, see docs/BENCHMARKS.md: one card spaces its pictures most evenly and never repeats one. The rest is what works best if F8 brings the second card back.
				Preset("Smooth", "One card and nothing added. The steadiest of all that were measured.") { it.copy(cards = 1, a = 0, b = 0, sharpA = 0, sharpB = 0, genA = false, genB = false, delay = 3, compact = true, manual = false, tune = false) },
				Preset("Most frames", "Both cards draw a small picture, and the $main adds a frame between every two.") { it.copy(cards = 2, a = 3, b = 3, quality = 4, sharpA = 1, sharpB = 1, genA = true, version = 4, genB = false, delay = 4, compact = true) },
				Preset("Quick response", "Few frames held back, a quick FSR and anti-lag.") { it.copy(cards = 2, a = 3, b = 3, quality = 3, sharpA = 0, sharpB = 0, genA = false, genB = false, delay = 2, compact = true, lag = true) },
				Preset("$main generates", "Both cards draw, and the $main adds extra frames. No FSR.") { it.copy(cards = 2, a = 0, b = 0, genA = true, version = 4, genB = false, delay = 4, compact = true) },
				Preset("$helper generates", "The $main draws every real frame, and the $helper adds extra ones. No FSR.") { it.copy(cards = 1, a = 0, b = 0, genA = false, genB = true, compact = true) },
				Preset("One card", "Leaves the $helper out. Everything else stays as it is.") { it.copy(cards = 1, genA = false, genB = false) })
		}
	}
}
