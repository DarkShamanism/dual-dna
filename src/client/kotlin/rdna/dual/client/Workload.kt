package rdna.dual.client

import kotlin.math.roundToInt
import org.slf4j.LoggerFactory

/** Render thread only. Count fresh world pictures separately from repeats and interpolated frames. */
object Workload {
    private val log = LoggerFactory.getLogger("dualrdna")
    var assigned = 0; private set
    var delivered = 0; private set
    var missed = 0; private set
    var p99 = 0.0; private set
    var waitMs = 0.0; private set
    var fps = 0; private set
    var ready = false; private set
    var average = 0.0; private set
    var gpu = 0.0; private set
    var history = ""; private set
    private val recent = ArrayDeque<Int>()
    var sequence = 0; private set
    var epoch = 0; private set
    private var start = 0L
    private var prior = 0L
    var freshTotal = 0L; private set
    var helperTotal = 0L; private set
    private var requests = 0
    private var drawn = 0
    private var fresh = 0
    private var late = 0
    private var elapsed = 0L
    private var samples = 0
    private val gaps = LongArray(4096)
    private var two = false
    private var signature = -1L
    private var report = 0
    private fun clear(now: Long) {
        start = now; prior = now; requests = 0; drawn = 0; fresh = 0
        late = 0; elapsed = 0; samples = 0
    }
    fun reset() {
        recent.clear(); history = ""; epoch++; ready = false; average = 0.0; gpu = 0.0
        clear(0L)
    }
    fun changed() { reset(); report = 6 }
    fun begin(w: Int, h: Int) {
        val key = (((((((w * 65537L + h) * 10000 + Config.choices) * 10 + Config.delay) * 2 +
            Config.compact.compareTo(false)) * 4 + Config.cards) * 2 + Config.paused.compareTo(false)) * 100 + Config.allocation)
        if (signature != key) { signature = key; reset() }
    }
    fun waiting(ns: Long, ok: Boolean) { elapsed += ns; if (!ok) late++ }
    fun frame(dual: Boolean, sent: Boolean, unique: Boolean, helper: Boolean) {
        val now = System.nanoTime()
        if (two != dual || start == 0L || now - prior > 250_000_000L) {
            two = dual; recent.clear(); history = ""; clear(now); ready = false; average = 0.0; gpu = 0.0
            return
        }
        val ms = (now - prior) / 1e6
        val main = LevelFrame.timer.lastMs
        if (main > 0 && !sent) gpu += (main - gpu) * (if (gpu == 0.0) 1.0 else 0.04)
        average += (ms - average) * (if (average == 0.0) 1.0 else 0.025)
        gaps[samples++] = now - prior
        prior = now
        if (sent) requests++
        if (unique) { fresh++; freshTotal++; if (helper) { drawn++; helperTotal++ } }
        if (now - start < 1_000_000_000L && samples < gaps.size) return
        java.util.Arrays.sort(gaps, 0, samples)
        p99 = gaps[(samples - 1) * 99 / 100] / 1e6
        assigned = (100.0 * requests / samples).roundToInt()
        delivered = (100.0 * drawn / fresh.coerceAtLeast(1)).roundToInt()
        missed = late
        waitMs = elapsed / 1e6 / samples
        fps = (fresh * 1e9 / (now - start)).roundToInt()
        sequence++; ready = true
        if (recent.size >= 5) recent.removeFirst()
        recent.addLast(fps); history = recent.joinToString(" / ")
        if (report > 0 || Config.bench || Config.debug) {
            log.info("Distribution {} | {} fresh fps, assigned {}%, delivered {}%, {} late drops, wait {} ms/frame, p99 {} ms, delay {}",
                if (dual) "dual" else "main", fps, assigned, delivered, missed, "%.3f".format(waitMs), "%.2f".format(p99), if (dual) Config.queue else 0)
            if (report > 0) report--
        }
        clear(now)
    }
    fun summary() = if (!ready) "Measuring fresh frames..." else
        "%d fresh FPS, %.2f ms p99, %.2f ms wait, %d late drops".format(fps,p99,waitMs,missed)
}
