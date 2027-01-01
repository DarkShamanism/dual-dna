package rdna.dual.client

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import org.lwjgl.opengl.GL33C.*
import java.io.File

/**
 * Writes down every frame for a while: how long it took, whether a game tick ran in it and who drew it, and for every
 * picture when it was finished for the screen and when the game had begun drawing it. Render thread only.
 */
object Recorder {
	var on = false; private set
	private var until = 0L
	private var name = ""
	private val frames = LongList(); private val pictures = LongList()
	private var last = 0L; private var ticks = 0; private var tickNs = 0L; private var tickStart = 0L
	private var gpuOffset = 0L
	private class LongList { var a = LongArray(1 shl 16); var n = 0
		fun add(v: Long) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v } }
	private val queries by lazy { IntArray(512).also { glGenQueries(it) } }
	private val waiting = LongArray(512); private var put = 0L; private var got = 0L

	fun install() {
		ClientTickEvents.START_CLIENT_TICK.register { tickStart = System.nanoTime() }
		ClientTickEvents.END_CLIENT_TICK.register { ticks++; tickNs += System.nanoTime() - tickStart }
	}
	fun start(name: String, seconds: Double) {
		this.name = name; frames.n = 0; pictures.n = 0; last = 0; put = 0; got = 0
		val a = System.nanoTime(); val g = glGetInteger64(GL_TIMESTAMP); val b = System.nanoTime()
		gpuOffset = (a + b) / 2 - g
		until = b + (seconds * 1e9).toLong(); on = true
	}
	/** A world frame has been handed out. */
	fun frame(sharing: Boolean, helper: Boolean, unique: Boolean) {
		if (!on) return
		val now = System.nanoTime()
		if (last != 0L) { frames.add(now); frames.add(now - last); frames.add(ticks.toLong()); frames.add(tickNs); frames.add((if (sharing) 1L else 0L) or (if (helper) 2L else 0L) or (if (unique) 4L else 0L)) }
		last = now; ticks = 0; tickNs = 0
		if (now > until) stop()
	}
	/** A picture begun at [began] is about to be handed to the screen. */
	fun picture(began: Long) {
		if (!on) return
		while (got < put) {
			val q = queries[(got % 512).toInt()]
			if (put - got < 512 && glGetQueryObjecti(q, GL_QUERY_RESULT_AVAILABLE) == 0) break
			pictures.add(glGetQueryObjecti64(q, GL_QUERY_RESULT) + gpuOffset); pictures.add(waiting[(got % 512).toInt()]); got++
		}
		glQueryCounter(queries[(put % 512).toInt()], GL_TIMESTAMP); waiting[(put % 512).toInt()] = began; put++
	}
	/** Returns the file, or nothing if none was being made. */
	fun stop(): File? {
		if (!on) return null
		on = false
		val f = File("dualrdna").apply { mkdirs() }.resolve("frames-$name.csv")
		f.bufferedWriter().use { w ->
			for (i in 0 until frames.n step 5) w.write("F,${frames.a[i]},${frames.a[i + 1]},${frames.a[i + 2]},${frames.a[i + 3]},${frames.a[i + 4]}\n")
			for (i in 0 until pictures.n step 2) w.write("P,${pictures.a[i]},${pictures.a[i + 1]}\n")
		}
		done?.invoke(f); return f
	}
	var done: ((File) -> Unit)? = null
}
