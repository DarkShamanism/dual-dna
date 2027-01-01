package rdna.dual.client

import net.minecraft.client.Minecraft
import java.util.concurrent.locks.LockSupport
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * When the cards take turns, decides who draws next and spaces the frames evenly. Starting frames in bursts would leave
 * the cards idle in between and make motion uneven.
 */
object Pace {
	/** Part of the frames the helper draws. */
	var share = 0.4f; private set
	/** Milliseconds between frames. */
	var interval = 0.0; private set
	private var mainMs = 0.0; private var helperMs = 0.0
	/** How often each card's frames were not ready in time lately, 0 to 1. */
	private var mainLate = 0.0; private var helperLate = 0.0
	private var trim = 1.0; private var lean = 0.0
	private var due = 0f
	/** The way up to 1.3.1, for comparing. */
	@JvmField var cautious = System.getProperty("dualrdna.cautious") == "1"
	/** Part of the helper's frames that had to be left out lately. */
	private var missed = 0.0
	fun missed(it: Boolean) { missed += ((if (it) 1.0 else 0.0) - missed) * 0.05 }
	/** How many milliseconds before they were needed the helper's later pictures arrived lately. Below 0: too late. */
	private var early = ROOM
	private const val ROOM = 0.5
	/** Whether pictures take long enough for a little room to be worth it. */
	private val roomy get() = Config.ahead > 0 && !quick && !fixed && !cautious && interval > 4
	private val arrived = LongArray(Helper.RING)
	/** Picture [i] was needed at [wanted], and was [there] in the end. */
	fun needed(i: Int, wanted: Long, there: Boolean) {
		val now = if (there) ((wanted - arrived[i]) / 1e6).coerceIn(-20.0, 40.0) else -patience
		// Leans towards the late ones.
		early += (now - early) * if (now < early) 0.08 else 0.03
		if (roomy) trim = (trim + (ROOM - early).coerceIn(-4.0, 8.0) * 0.0004).coerceIn(1.0, 1 + Config.ahead / 100.0)
	}
	@JvmField var fixed = System.getProperty("dualrdna.trim")?.toDoubleOrNull()?.also { trim = it } != null
	/** For the benchmark: "old", "new" or "none". */
	fun rule(name: String) { cautious = name == "old"; fixed = name == "none"; trim = 1.0; reset() }
	private var next = 0L
    var queue = 5; private set
    val deferred get() = refused
	/** With short frames: how many pictures wait, enough for the helper's to arrive. 0 leaves it to the settings. */
	var deep = 0; private set
	private var deepSample = -1; private var shallower = 0
	val trip get() = travel
	/** Frames so short that showing them, not only drawing them, takes a good part of the time. */
	private var quick = false
	private fun deepen() {
		if (!Workload.ready || deepSample == Workload.sequence) return
		deepSample = Workload.sequence
		quick = Config.fast && Config.nativeTurns && Config.policy != 2 && Workload.average < (if (quick) 3.6 else 3.0)
		if (!quick && Config.steady && Config.nativeTurns && travel > 0) { deep = (travel / Workload.average + 0.35).roundToInt().coerceIn(2, max(2, Config.delay)); return }
		if (!quick || travel <= 0) { deep = 0; return }
		val want = kotlin.math.ceil(travel * 1.3 / Workload.average).toInt().coerceIn(Config.delay, MOST_WAITING)
		if (want >= deep) { deep = want; shallower = 0 } else if (++shallower >= 3) { deep--; shallower = 0 }
	}
	const val MOST_WAITING = 9
    private var lastDispatch = 0L
    private var refused = 0
    private var slack = 0
    private var sample = -1
    private var travel = 0.0
    private var previous = 0.0
    private val started = LongArray(Helper.RING)
    @Volatile private var duration = 0.0
    fun sent(i: Int) { started[i] = System.nanoTime() }
    fun landed(i: Int) {
        arrived[i] = System.nanoTime()
        val t = started[i]
        if (t != 0L) duration = (System.nanoTime() - t) / 1e6
    }
    private fun adjust() {
        if (!Workload.ready || sample == Workload.sequence) return
        sample = Workload.sequence
        if (Config.tuneDelay && Config.nativeTurns) {
            val limit = if (Config.policy == 2) 3 else 6
            if (Workload.missed > 0 || Workload.waitMs > 0.22) {
                queue = min(limit, queue+1); slack = 0
            } else if (Workload.delivered > 0 && travel > 0 && travel < (queue-1)*Workload.average*0.78 && ++slack >= 3) {
                queue = max(2,queue-1); slack = 0
            } else if (travel >= (queue-1)*Workload.average*0.78) slack = 0
        }
    }
    private fun canFinish(): Boolean {
        val frame = Workload.average
        if (frame <= 0.0 || travel <= 0 || frame >= 3.0) return true
        val now = System.nanoTime()
        val backlog = max(0.0, helperMs - (now-lastDispatch)/1e6)
        // A probe recovers when another program stops using the helper.
        if (now-lastDispatch < 150_000_000L && backlog + travel > frame * Config.queue + patience * 0.65) {
            refused++
            return false
        }
        return true
    }

	fun reset() {
        queue = if (Config.policy == 2) 3 else 5
        deep = 0; deepSample = -1; shallower = 0; quick = false
        lastDispatch = 0; travel = 0.0; duration = 0.0; previous = 0.0; slack = 0
        refused = 0; sample = Workload.sequence
        mains.clear(); helpers.clear(); mainMs = 0.0; helperMs = 0.0
        if (!fixed) trim = 1.0; early = ROOM; lean = 0.0; mainLate = 0.0; helperLate = 0.0; missed = 0.0; next = 0; due = 0f }

	/** How long to wait for a helper frame that is not there when it should be shown, before leaving it out. */
	val patience get() = if (Config.nativeTurns && Workload.average in 0.01..3.0)
        (Workload.average * (if (Config.policy == 2) 0.35 else 0.75)).coerceIn(0.25,2.25)
        else if (Config.patient) (interval * 2.5).coerceIn(4.0, 26.0) else (interval * 1.5).coerceIn(4.0, 12.0)

	/** Whether the helper draws the coming frame. [alone] while it is behind. */
	fun helperNext(alone: Boolean): Boolean {
		mainMs = mix(mainMs, mains.middle(LevelFrame.timer.lastMs + 0.35))
		if (alone) { due = 0f; interval = max(mainMs, floor()); return false }
		// Drawing and sending overlap, so the slower of the two counts.
		helperMs = mix(helperMs, helpers.middle(max(Helper.drawMs + 0.6, Helper.downloadMs + 0.3)))
		if (mainMs <= 0 || helperMs <= 0) { interval = 0.0; share = 0.4f }
		else {
			// A frame that is a little late costs a moment, one left out costs a picture, so only those make room, and little:
			// when the helper is slow because something else uses it, more room only costs speed.
			if (!fixed && !roomy) trim = if (cautious) (trim * (1 + 0.004 * minOf(1.0, mainLate + helperLate) - 0.0008)).coerceIn(0.8, 1.6)
				else (trim * (1 + 0.02 * missed - 0.0006)).coerceIn(1.0, 1.1)
			share = (mainMs / (mainMs + helperMs) + lean).toFloat().coerceIn(0.05f, 0.6f)
			// Strict alternation is smoothest, so prefer it when the cards are close.
			if (share in 0.38f..0.56f) share = 0.5f
		}
		if (Config.nativeTurns) {
            adjust()
            val observed = duration
            if (observed > 0 && observed != previous) {
                previous = observed; travel = mix(travel, observed.coerceAtMost(100.0))
            }
			deepen()
            // Estimate sustained throughput independently from end-to-end latency.
            if (Config.manual) share = Config.allocation / 100f
			else if (quick && helperMs > 0.0) {
				// Every picture costs the main card something, whoever drew it, so the helper keeps up with one picture in this many.
				val service = max(helperMs, Helper.uploadMs + 0.15)
				share = (Workload.average / service * 0.9 * (1.0 - min(0.5, missed * 2))).toFloat().coerceIn(0.01f, 0.5f)
			}
            else if (mainMs < 2.3 && helperMs > 0.0) {
                val service = max(helperMs, Helper.uploadMs + 0.15)
                val budget = mainMs / (mainMs + service)
                share = (budget * (1.0 - min(0.65, missed*3 + helperLate*0.18))).toFloat().coerceIn(0.01f,0.6f)
            }
        }
        if (Config.share > 0) share = Config.share
		interval = max(mainMs * (1 - share), helperMs * share) * trim
		// Taking turns is never worth being slower than our card alone, whatever the helper seems to need.
		if (Config.share <= 0) interval = min(interval, mainMs * 1.1)
		if (interval > 0) interval = max(interval, floor())
		due += share
		if (due < 1) return false
		// The frame takes a moment to reach the helper, so it may still have a little to do.
		if (Config.steady && Config.nativeTurns && !quick && Helper.busyFor() > 2 + Helper.drawMs * 0.1) { due = min(due, 1.2f); return false }
		due -= 1
        if (Config.nativeTurns && Config.cards == 0 && !canFinish()) return false
        lastDispatch = System.nanoTime()
        return true
	}
	/** For the benchmark: ignores the screen. */
	private val freely = System.getProperty("dualrdna.freely") == "1"
	private var floorMs = 0.0
	private var floorAt = 0L
	/** Milliseconds per frame the screen or the frame limit allows. Handing over frames faster would only queue them up and show them in bursts. */
	private fun floor(): Double {
		val now = System.nanoTime()
		if (now - floorAt > 500_000_000) {
			floorAt = now
			val mc = Minecraft.getInstance()
			val limit = mc.options.framerateLimit().get()
			// With frame generation every real picture brings another, and more than the screen can show would only tear.
			val screen = if (mc.options.enableVsync().get() || FrameGen.delivering && !freely) mc.window.refreshRate else 0
			floorMs = max(if (limit < 260) 1000.0 / limit else 0.0, if (screen > 0) 1004.0 / screen * (if (FrameGen.delivering) 2 else 1) else 0.0)
		}
		return floorMs
	}
	// Far off means the scene or settings changed, so catch up quickly.
	private fun mix(old: Double, now: Double) = if (old == 0.0) now else old + (now - old) * if (now > old * 1.5 || now < old / 1.5) 0.25 else 0.03
	/** The middle of the latest frame times, so that a rare slow frame, such as one that compiles shaders, does not count. */
	private class Recent {
		private val last = DoubleArray(15); private var n = 0
        fun clear() { n = 0 }
		fun middle(v: Double): Double {
			last[n++ % last.size] = v
			return last.copyOf(minOf(n, last.size)).also { it.sort() }.let { it[it.size / 2] }
		}
	}
	private val mains = Recent(); private val helpers = Recent()

	/** Tells whether a frame was finished by the time it had to be shown. */
	fun shown(helper: Boolean, late: Boolean) {
		val x = if (late) 1.0 else 0.0
		if (helper) helperLate += (x - helperLate) * 0.05 else mainLate += (x - mainLate) * 0.05
	}

	private fun until(t: Long) {
		val now = System.nanoTime()
		if (t - now > 2_500_000) LockSupport.parkNanos(t - now - 2_000_000)
		while (System.nanoTime() < t) Thread.onSpinWait()
	}
	/** Waits for the next frame's moment, before the game reads the mouse for it. */
	fun hold() {
		val now = System.nanoTime()
		if (next == 0L || now - next > 50_000_000 || interval <= 0) { next = now + (interval * 1e6).toLong(); return }
		// The game needs a few milliseconds before it draws again, too late for a picture due by then.
		while (Between.due in 1 until next + 4_000_000) { until(min(Between.due, next)); Between.showDue() }
		until(next)
		next = max(next + (interval * 1e6).toLong(), now)
	}
	override fun toString() = "pace %.2f ms, main %.2f helper %.2f, late %.2f %.2f, trim %.2f early %.1f".format(interval, mainMs, helperMs, mainLate, helperLate, trim, early)
}
