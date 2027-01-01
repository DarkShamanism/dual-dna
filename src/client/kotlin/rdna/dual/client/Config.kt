package rdna.dual.client

import net.fabricmc.loader.api.FabricLoader
import rdna.dual.client.tap.TapBase
import java.util.Properties

/** Settings, stored in config/dualrdna.properties. A -Ddualrdna.<name> system property overrides the file for one run. */
object Config {
	private val file = FabricLoader.getInstance().configDir.resolve("dualrdna.properties").toFile()
	private val saved = Properties().apply { if (file.exists()) file.reader().use(::load) }
	private fun prop(name: String, default: String): String = System.getProperty("dualrdna.$name") ?: saved.getProperty(name) ?: default

	/** Off means the second card is never touched; needs a restart. */
	@JvmField val enabled: Boolean = prop("enabled", "1") == "1"
	/** World resolution relative to the window, per axis. 2.0 renders four pixels for every one shown. */
	@JvmField @Volatile var scale: Float = (prop("scale", "1").toFloatOrNull() ?: 1f).coerceIn(0.5f, 4f)
	/** 2 always shares the world between both cards, 1 never does, 0 does when it measures faster. */
	@JvmField @Volatile var cards: Int = (prop("cards", "0").toIntOrNull() ?: 0).coerceIn(0, 2)
	/** Frames of delay used to overlap the slow card-to-card copy with drawing. 0 waits for it instead. */
	@JvmField @Volatile var lag: Int = (prop("lag", "2").toIntOrNull() ?: 2).coerceIn(0, 6)
	/** The same while shaders run and the cards take turns, where a helper frame needs longer from start to screen. */
	@JvmField @Volatile var shaderLag: Int = (prop("shaderlag", "4").toIntOrNull() ?: 4).coerceIn(1, 6)
	/** The delay that applies right now. */
	var delay: Int
		get() = if (TapBase.on) shaderLag else lag
		set(v) { if (TapBase.on) shaderLag = v.coerceIn(1, 6) else lag = v }
	/** Shrinks the data sent between cards by sharing colour between neighbouring pixels, see [PixelCodec]. Off sends exact pixels. */
	@JvmField @Volatile var compact: Boolean = prop("compact", "1") == "1"

	/** AMD FSR 4.1: 0 off, 1 native resolution, 2 quality, 3 balanced, 4 performance. While on it replaces [scale]. */
	@JvmField @Volatile var fsr: Int = (prop("fsr", "0").toIntOrNull() ?: 0).coerceIn(0, 4)
	/** Extra sharpening after FSR, 0 to 1. */
	@JvmField @Volatile var sharpness: Float = (prop("sharpness", "0").toFloatOrNull() ?: 0f).coerceIn(0f, 1f)

	/** AMD frame generation on the main card, with Iris or Distant Horizons. */
	@JvmField @Volatile var framegen: Boolean = prop("framegen", "0") == "1"

	@Volatile var experimental = prop("experimental", "0") == "1"
	@Volatile var primary = prop("primary", "0").toIntOrNull()?.coerceIn(0,4) ?: 0
	@Volatile var secondary = prop("secondary", "0").toIntOrNull()?.coerceIn(0,4) ?: 0
	@Volatile var quality = prop("quality", "2").toIntOrNull()?.coerceIn(1,4) ?: 2
	@Volatile var mainGen = prop("maingen", "0") == "1"
	@Volatile var helperGen = prop("helpergen", "0") == "1"
	/** FSR sharpening on each card, 0 to 1. */
	@Volatile var mainSharp = prop("mainsharp", sharpness.toString()).toFloatOrNull()?.coerceIn(0f,1f) ?: 0f
	@Volatile var helperSharp = prop("helpersharp", sharpness.toString()).toFloatOrNull()?.coerceIn(0f,1f) ?: 0f
	/** Which of AMD's generators the main card uses: 4 for 4.0.2, 3 for 3.1.6. The RX 7700 only has the latter. */
	@Volatile var genVersion = prop("genversion", "4").toIntOrNull()?.coerceIn(3,4) ?: 4
	/** The menu then gives both cards the same FSR version. Off, each has its own. */
	@Volatile var match = prop("match", "0") == "1"
	val perCard get() = experimental && TapBase.on
	/** The hotkey's way back to one card: the helper neither draws nor generates, and every choice stays as it was. */
	@Volatile var paused = prop("paused", "0") == "1"
	/** The helper may draw frames. Generating them is a separate matter: it can do that while the main card draws everything. */
	val helperDraws get() = cards != 1 && !paused && !RayRegen.alone
	/** Starts frames just in time, see [AntiLag]. */
	@Volatile var antiLag = prop("antilag", "0") == "1"
	/** AMD Ray Regeneration for the reflections of Complementary shaders, see [RayRegen]. */
	@Volatile var rayRegen = prop("rayregen", "0") == "1"
	val remote get() = perCard && helperGen && !paused && !Helper.failed
	/** Changes whenever these settings do, for judging speed anew. */
	val choices get() = if (perCard) 1 + 2 * (primary + 5 * (secondary + 5 * (quality + 5 * ((if (mainGen) genVersion - 2 else 0) * 2 + (if (helperGen) 1 else 0))))) else if (framegen) 2 else 0
	// Frame distribution is independent of the split-screen benchmark override.
    @Volatile var manual = prop("manual", "0") == "1"
    @Volatile var allocation = prop("allocation", "20").toIntOrNull()?.coerceIn(0,60) ?: 20
    @Volatile var policy = prop("policy", "0").toIntOrNull()?.coerceIn(0,2) ?: 0
    @Volatile var tuneDelay = prop("tunedelay","0") == "1"
    @Volatile var tightFrames = prop("tightframes","0") == "1"
    val nativeTurns get() = TapBase.on && (if (perCard) primary == 0 && secondary == 0 && !mainGen && !helperGen else fsr == 0 && !framegen)
	/** Takes turns with fewer copies, and lets pictures wait by time instead of a fixed count when frames are short. */
	@JvmField @Volatile var fast: Boolean = prop("fast", "1") == "1"
	/** Keeps just enough room for the helper's pictures to arrive before they are needed, instead of waiting until some are lost: at most this many percent more time per picture. */
	@JvmField @Volatile var ahead: Int = prop("ahead", "4").toIntOrNull() ?: 4
	/** Waits longer for a late helper picture. Leaving it out costs a whole picture, and it is usually nearly there. */
	@JvmField @Volatile var patient: Boolean = prop("patient", "0") == "1"
	/** Gives the helper a frame only when it is nearly done with the last, so pictures do not grow old waiting for it. */
	@JvmField @Volatile var steady: Boolean = prop("steady", "0") == "1"
    val queue get() = if (Pace.deep > 0) Pace.deep else if (nativeTurns && tuneDelay) Pace.queue else delay
    fun save() {
        saved.setProperty("manual", if (manual) "1" else "0")
        saved.setProperty("allocation", allocation.toString())
        saved.setProperty("antilag", if (antiLag) "1" else "0")
        saved.setProperty("rayregen", if (rayRegen) "1" else "0")
        saved.setProperty("policy", policy.toString())
        saved.setProperty("tightframes", if (tightFrames) "1" else "0")
        saved.setProperty("tunedelay", if (tuneDelay) "1" else "0")
		mapOf("experimental" to if (experimental) 1 else 0, "primary" to primary, "secondary" to secondary,
			"quality" to quality, "maingen" to if (mainGen) 1 else 0, "helpergen" to if (helperGen) 1 else 0,
			"mainsharp" to mainSharp, "helpersharp" to helperSharp, "genversion" to genVersion, "match" to if (match) 1 else 0, "paused" to if (paused) 1 else 0)
			.forEach { (k,v) -> saved.setProperty(k,v.toString()) }
		mapOf("enabled" to if (enabled) 1 else 0, "scale" to scale, "cards" to cards, "lag" to lag, "shaderlag" to shaderLag, "compact" to if (compact) 1 else 0, "fsr" to fsr, "sharpness" to sharpness, "framegen" to if (framegen) 1 else 0)
			.forEach { (k, v) -> saved.setProperty(k, v.toString()) }
		file.writer().use { saved.store(it, "DualRDNA") }
	}

	/** These draw with raw OpenGL the mirror does not see, so the helper's rows would be missing things. */
	val unsupported: List<String> = prop("unsupported", "vulkanmod,nvidium").split(",").filter { it.isNotBlank() }
	/** Those of them that are installed. */
	val clash: List<String> by lazy { unsupported.filter(FabricLoader.getInstance()::isModLoaded) }

	/** Each card skips chunk sections outside its own rows. */
	@JvmField @Volatile var cull: Boolean = prop("cull", "1") == "1"

	// Development only, never saved

	/** Part of the picture drawn by the helper, 0 to balance automatically. */
	@JvmField @Volatile var share: Float = prop("share", "0").toFloat()
	/** Checks for OpenGL errors after every helper command. Slow. */
	@JvmField val debug: Boolean = prop("debug", "0") == "1"
	/** Logs GPU time per pass on both cards now and then. */
	@JvmField val profile: Boolean = prop("profile", "0") == "1"
	/** 0 skips the copy to the main card, leaving stale rows on screen. */
	@JvmField @Volatile var copy: Boolean = true
	/** 0 sends the helper's own frames back to it for generating, as before they were kept there. For comparing. */
	@JvmField @Volatile var keepHere: Boolean = prop("keephere", "1") == "1"
	@JvmField val bench: Boolean = prop("bench", "0") == "1"
	/** Benchmark steps as scale:cards[:share[:lag[:copy[:compact[:cull[:fsr[:framegen]]]]]]], comma separated; empty parts keep their default. */
	val benchModes: String = prop("modes", "1:1,2:1,4:1")
	val benchDistance: Int = prop("distance", "32").toInt()
	val benchSeconds: Double = prop("seconds", "5").toDouble()
	/** Seconds to wait before the first step, for distant terrain to load. */
	val settle: Double = prop("settle", "0").toDouble()
	/** Saves a picture per benchmark step to run/dualrdna. */
	val shots: Boolean = prop("shots", "0") == "1"
	/** Turns and moves the camera steadily, by frame count so runs compare. */
	val pan: Boolean = prop("pan", "0") == "1"
	/** Flies over new land, then stands still for the last two steps so their pictures compare. -1 flies the other way. */
	val fly: Int = prop("fly", "0").toInt()
	/** Benchmarks with a sword in hand. */
	val hand: Boolean = prop("hand", "0") == "1"
	/** Checks every picture shown for flicker during a benchmark. Slows it down. */
	@JvmField val watch: Boolean = bench && prop("watch", "0") == "1"
	/** Benchmarks with VSync on. */
	val vsync: Boolean = prop("vsync", "0") == "1"
	/** Shows the helper's pictures halfway through the main card's frames while the cards take turns. */
	@JvmField val even: Boolean = prop("even", "1") == "1"
	/** Resizes, reloads and changes graphics settings between benchmark steps. */
	val stress: Boolean = prop("stress", "0") == "1"
}
