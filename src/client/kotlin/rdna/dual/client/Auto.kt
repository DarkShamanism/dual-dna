package rdna.dual.client

import org.slf4j.LoggerFactory
import rdna.dual.client.tap.TapBase

/** Decides between one card and two by trying both and keeping the faster. */
object Auto {
	private val log = LoggerFactory.getLogger("dualrdna")
	private enum class State { ONE, TRY_TWO, TWO, CHECK_ONE }
	private var state = State.ONE
	private var since = System.nanoTime()
	private var retryAfter = 2.0
	private var reference = 0.0
	private var sum = 0L
	private var frames = 0
	private var last = 0L
	private var warm = false
	private var scale = 0f
	private var fsr = 0
	private var choices = 0
    private var epoch = -1
    private var lastCheck = 0
    private var marginal = 0
    private var baselineGpu = 0.0
    private var baselineTail = 0.0
    private var busySince = 0L
    var reason = "Measuring"; private set
    private fun light() = Config.nativeTurns && Workload.average > 0 &&
        Workload.gpu > 0 && (Workload.gpu < 1.6 && Workload.gpu < Workload.average * 0.72 ||
            Config.policy != 1 && Workload.gpu < 2.4 && Workload.average < 3.2)
    private fun stepBack(now: Long, why: String): Boolean {
        reason = why; retryAfter = 6.0; go(State.ONE, now)
        log.info("Adaptive main only: {}",why)
        return false
    }

	/** Whether the coming frame should use both cards. */
	fun useTwo(): Boolean {
		if (epoch != Workload.epoch) {
            epoch = Workload.epoch; busySince = 0; last = 0; retryAfter = 1.0; marginal = 0
            go(State.ONE,System.nanoTime())
        }
        if (Config.paused || Config.nativeTurns && Config.manual && Config.allocation == 0) { reason = "Helper paused"; return false }
        if (RayRegen.alone) { reason = "Ray Regeneration needs main"; return false }
		when (Config.cards) {
            1 -> { reason = "Main only"; return false }
            2 -> { reason = "Forced dual"; return true }
        }
		val now = System.nanoTime()
		val dt = now - last
        if (last != 0L && dt > 250_000_000L) go(State.ONE, now)
        if (Config.nativeTurns && Workload.ready && Workload.sequence != lastCheck) {
            lastCheck = Workload.sequence
            if (state == State.TWO || state == State.TRY_TWO) {
                val comparable = baselineGpu > 0 && Workload.gpu in baselineGpu*0.75..baselineGpu*1.25
                val worse = comparable && (Workload.fps * reference < 985 ||
                    (baselineTail > 0 && Workload.p99 > baselineTail*1.4 && Workload.waitMs > 0.2))
                marginal = if (worse || light() || Workload.missed > 15 || (Workload.fps > 320 && Workload.waitMs > 0.12)) marginal+1 else 0
                if (marginal >= 2) { marginal = 0; return stepBack(now,"Frame cost or late transfers") }
            } else marginal = 0
        }
		last = now
		if (scale != Config.scale || fsr != Config.fsr || choices != Config.choices) { choices = Config.choices; scale = Config.scale; fsr = Config.fsr; retryAfter = 1.0; go(State.ONE, now) }
		// Trying two starts counting once the cards really take turns: before that the helper is still setting up.
		if (state == State.TRY_TWO && TapBase.on && !LevelFrame.sharing && !warm && now - asked < 20_000_000_000L) since = now
		val t = (now - since) / 1e9
		// The first moments after a change include clocks and the split settling.
		if (!warm) { if (t > 0.7) { warm = true; sum = 0; frames = 0 } }
		else if (dt < 250_000_000L) { sum += dt; frames++ }
		if (frames == 0) return state == State.TRY_TWO || state == State.TWO
		val mean = sum / 1e6 / frames
		when (state) {
			// Worth trying only while the card, not the processor or a frame limit, sets the pace.
			State.ONE -> {
                val gpu = if (Config.nativeTurns) Workload.gpu else LevelFrame.timer.lastMs + (if (Fsr.on) Fsr.lastMs else 0.0)
                // One clock spike must not start a two-second probe in an otherwise light scene.
                val shortBudget = Config.nativeTurns && Config.policy != 1 && Workload.ready &&
                    (Workload.fps >= 320 || mean < 3.0)
                val busy = !shortBudget && gpu > 0.65 * mean && mean > 1.5
                if (Config.nativeTurns && (light() || !busy)) busySince = now
                reason = if (light() || !busy) "Main has headroom" else "Measuring main"
                // Drop the stale mean quickly after moving from sky to terrain.
                if (Config.nativeTurns && t > 2 && Workload.average > mean * 1.45 && gpu > 0.65 * Workload.average) {
                    retryAfter = 0.5; go(State.ONE, now)
                } else if (t > retryAfter+1 && busy && !light() && (!Config.nativeTurns || now-busySince > 550_000_000L)) {
                    baselineGpu = gpu; baselineTail = if (Workload.ready) Workload.p99 else 0.0
                    reference = mean; reason = "Testing both"; go(State.TRY_TWO, now)
                }
            }
			State.TRY_TWO -> if (t > 2) {
				val gain = if (!Config.nativeTurns) 0.93 else when(Config.policy) { 1 -> 0.97; 2 -> 0.88; else -> 0.93 }
                if (mean < reference * gain && (!Config.nativeTurns || !light() && Workload.ready && Workload.fps * reference >= 1000)) { log.info("Two cards: %.2f ms per frame instead of %.2f".format(mean, reference)); go(State.TWO, now) }
				else { log.info("One card: %.2f ms per frame, two took %.2f".format(reference, mean)); retryAfter = if (Config.nativeTurns) 6.0 else 30.0; reason = "No sustained gain"; go(State.ONE, now) }
			}
			// Checking means two slow seconds, so skip it while our card's own frame time already shows it would lose.
			State.TWO -> if (t > (if (Config.nativeTurns) 10 else 60)) { if (TapBase.on && LevelFrame.timer.lastMs > mean * 1.1) go(State.TWO, now) else { reference = mean; go(State.CHECK_ONE, now) } }
			State.CHECK_ONE -> if (t > 1.5) {
                val dualMean = reference
                reference = mean; baselineGpu = Workload.gpu; baselineTail = Workload.p99
				if (mean < dualMean * 1.05) { retryAfter = if (Config.nativeTurns) 6.0 else 30.0; reason = "No sustained gain"; go(State.ONE, now) } else go(State.TWO, now)
			}
		}
		if (state == State.TWO) reason = "Both faster"
        if (state == State.CHECK_ONE) reason = "Checking main"
        return state == State.TRY_TWO || state == State.TWO
    }
	private var asked = 0L
	private fun go(s: State, now: Long) { state = s; asked = now; since = now; warm = false; sum = 0; frames = 0 }
}
