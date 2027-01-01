package rdna.dual.client

import org.lwjgl.glfw.GLFW
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL45C.*
import org.lwjgl.opengl.WGLAMDGPUAssociation.*
import org.lwjgl.system.MemoryUtil.*
import org.slf4j.LoggerFactory
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** One picture's journey to the helper card and back. The game's thread owns it, except between [Remote.submit] and [landed]. */
internal class Trip {
    val landed = Semaphore(0)
    /** The helper sent a generated picture back. */
    @Volatile var made = false
    var w = 0; var h = 0; var dw = 0; var dh = 0; var compact = true
    var wanted = false; var epoch = 0; var far = 0f
    val view = View()
    val pixels: Long get() = PixelCodec.bytes(w,h,compact,false)
    val bytes: Long get() = pixels + Distances.bytes(dw,dh)

    /** System RAM both cards can address, and its counterpart on each. */
    var up = 0L; var down = 0L
    var mainUp: CopyEngine.Region? = null; var mainDown: CopyEngine.Region? = null
    var helperUp: CopyEngine.Region? = null; var helperDown: CopyEngine.Region? = null
    var upSize = 0L; var downSize = 0L
    /** The main card has packed the picture, and has finished reading the one that came back. */
    var packed = 0L; var released = 0L
    var started = 0L
    /** Sent only to get its memory. */
    var empty = false
    /** The frame is on the helper already, under this number. */
    var own: Own? = null; var number = 0L
}

/**
 * The helper card's frame generator. The picture leaves and returns on the cards' copy engines and on threads of their own,
 * so the game goes on drawing meanwhile and the main card can generate, draw everything, or both, without it.
 */
internal object Remote {
    private val log = LoggerFactory.getLogger("dualrdna")
    private const val TRIPS = 4
    private val engine = Generator(true)
    private val all = Array(TRIPS) { Trip() }
    private val free = ArrayDeque<Trip>().apply { addAll(all) }
    /** Nobody waits for these any more. */
    private val abandoned = ArrayList<Trip>()
    private val outgoing = LinkedBlockingQueue<Trip>(); private val arrived = LinkedBlockingQueue<Trip>(); private val returning = LinkedBlockingQueue<Trip>()
    private val encoder by lazy { PixelCodec.Encoder(95,20) }
    private val decoder by lazy { PixelCodec.Decoder() }
    private var window = 0L
    private var started = false
    /** Changes when pictures do not follow each other, so that nothing is made between them. */
    var epoch = 0
    @Volatile var status = "starting"
    @Volatile var failure: String? = null
    /** The generator is running, so generated pictures can be expected. */
    @Volatile var ready = false; private set
    /** Milliseconds from the packed picture until its generated one is back, and the part of it spent on the helper card. */
    @Volatile var tripMs = 0.0; private set
    @Volatile var helperMs = 0.0; private set
    /** That part again: a picture coming in, the generator with its waiting, and a picture going out. */
    @Volatile var inMs = 0.0; private set
    @Volatile var madeMs = 0.0; private set
    @Volatile var outMs = 0.0; private set
    private var busy = 0
    private var tooSlow = false

    /** Makes the hidden window whose context reaches the main card's memory. On the game's thread, with its context current. */
    fun open() {
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE)
        window = GLFW.glfwCreateWindow(16,16,"DualRDNA frames",0L,GLFW.glfwGetCurrentContext())
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_TRUE)
    }
    /** Helper generation was switched off: being too slow before does not count any more. */
    fun forgive() {
        busy = 0
        if (tooSlow) { tooSlow = false; failure = null }
    }

    private fun thread(name: String, body: () -> Unit) = Thread({
        try { body() } catch (_: InterruptedException) {} catch (e: Throwable) { fail(e) }
    },name).apply { isDaemon = true; start() }
    private fun fail(e: Throwable) {
        ready = false
        if (failure == null) { failure = e.message ?: "Helper FG failed"; log.error("Helper FG stopped",e) }
    }
    /** Runs one leg of a trip. Whatever happens, the trip goes on, so nobody waits for it in vain. */
    private inline fun leg(from: LinkedBlockingQueue<Trip>, next: (Trip) -> Unit, work: (Trip) -> Unit) {
        while (true) {
            val t = from.take()
            if (failure == null || tooSlow) try { work(t) } catch (e: Throwable) { t.made = false; fail(e) } else t.made = false
            next(t)
        }
    }

    private fun start() {
        started = true
        check(window != 0L) { "no context for helper frame generation" }
        val main by lazy { CopyEngine(Helper.mainName) }
        thread("DualRDNA FG out") {
            GLFW.glfwMakeContextCurrent(window); GL.createCapabilities()
            leg(outgoing,arrived::put) { t ->
                if (t.released != 0L) { glClientWaitSync(t.released,0,1_000_000_000L); glDeleteSync(t.released); t.released = 0L }
                if (t.empty) {
                    t.mainUp?.let(main::free); t.mainDown?.let(main::free); t.mainUp = null; t.mainDown = null
                    t.upSize = (t.bytes + 0xFFFF) and 0xFFFFL.inv(); t.downSize = (t.pixels + 0xFFFF) and 0xFFFFL.inv()
                    // The old RAM stays allocated: the helper's copy engine still knows it. Only a larger window gets here.
                    t.up = nmemAlignedAllocChecked(0x10000,t.upSize); t.down = nmemAlignedAllocChecked(0x10000,t.downSize)
                    t.mainUp = main.region(t.up,t.upSize); t.mainDown = main.region(t.down,t.downSize)
                    glFinish()
                } else if (t.own == null) {
                    val r = glClientWaitSync(t.packed,0,1_000_000_000L)
                    glDeleteSync(t.packed); t.packed = 0L
                    check(r != GL_WAIT_FAILED && r != GL_TIMEOUT_EXPIRED) { "the main card did not finish a picture" }
                    main.copy(t.mainUp!!,t.bytes,true)
                }
            }
        }
        thread("DualRDNA helper FG") { generate() }
        thread("DualRDNA FG back") {
            leg(returning,{ it.landed.release() }) { t -> if (t.made) main.copy(t.mainDown!!,t.pixels,false) }
        }
    }

    private fun generate() {
        val context = if (Helper.frames != 0L) Helper.frames else wglCreateAssociatedContextAttribsAMD(Helper.gpuId,0L,intArrayOf(0x2091,4,0x2092,6,0x9126,1,0))
        check(context != 0L && wglMakeAssociatedContextCurrentAMD(context)) { "No helper frame generation context" }
        GL.createCapabilities()
        check(glGetString(GL_RENDERER) == Helper.name)
        val copier = CopyEngine(Helper.name)
        val pack = PixelCodec.Encoder(95,20); val unpack = PixelCodec.Decoder(true)
        val known = HashMap<Trip,Long>()
        var texture = 0; var fbo = 0; var w = 0; var h = 0; var previous = -1
        leg(arrived,returning::put) { t ->
            t.made = false
            if (known[t] != t.up) {
                t.helperUp?.let(copier::free); t.helperDown?.let(copier::free); t.helperUp = null; t.helperDown = null
                t.helperUp = copier.region(t.up,t.upSize); t.helperDown = copier.region(t.down,t.downSize)
                known[t] = t.up
                return@leg
            }
            if (!engine.prepare(true,true,t.w,t.h,t.dw,t.dh)) {
                ready = false
                engine.problem?.let { error(it) }
                return@leg
            }
            val start = System.nanoTime()
            if (w != t.w || h != t.h) {
                glDeleteTextures(texture); if (fbo == 0) fbo = glCreateFramebuffers()
                w = t.w; h = t.h
                texture = glCreateTextures(GL_TEXTURE_2D); glTextureStorage2D(texture,1,GL_RGBA8,w,h)
                glNamedFramebufferTexture(fbo,GL_COLOR_ATTACHMENT0,texture,0)
            }
            if (previous != t.epoch) engine.invalidate()
            previous = t.epoch
            status = engine.provider; ready = true
            val own = t.own
            var image = texture
            if (own != null) {
                if (own.number != t.number) { engine.invalidate(); return@leg }
                glWaitSync(own.fence,0,GL_TIMEOUT_IGNORED)
                image = own.tex
            } else {
                copier.copy(t.helperUp!!,t.bytes,false)
                inMs += ((System.nanoTime()-start)/1e6-inMs)*0.1
                unpack.run(t.helperUp!!.glBuffer,w,h,t.compact,false,fbo)
            }
            val begun = System.nanoTime()
            if (own != null) engine.world(image,w,h,t.dw,t.dh,own.distances,0,t.view,t.far)
            else engine.world(image,w,h,t.dw,t.dh,t.helperUp!!.glBuffer,t.pixels,t.view,t.far)
            check(engine.finished(image,w,h)) { engine.problem ?: "Helper failed" }
            var made = false
            engine.consume { tex,_,generated -> if (t.wanted && generated) { pack.run(tex,w,h,t.compact,false,t.helperDown!!.glBuffer); made = true } }
            // The buffer the distances were read from is used again as soon as this trip ends.
            glFinish()
            // Drawn over in the meantime: only after falling a whole round of frames behind.
            if (own != null && own.number != t.number) { engine.invalidate(); return@leg }
            val done = System.nanoTime()
            madeMs += ((done-begun)/1e6-madeMs)*0.1
            if (made) { copier.copy(t.helperDown!!,t.pixels,true); outMs += ((System.nanoTime()-done)/1e6-outMs)*0.1 }
            t.made = made
            helperMs += ((System.nanoTime()-start)/1e6-helperMs)*0.1
        }
    }

    /** Sends a world picture on its way. Null if it cannot go now. */
    fun submit(src:Int,w:Int,h:Int,dw:Int,dh:Int,buffer:Int,offset:Long,v:View,far:Float,wanted:Boolean,own:Own?):Trip? {
        if (failure != null) return null
        if (!started) start()
        abandoned.removeAll { t -> t.landed.tryAcquire().also { if (it) free.addLast(t) } }
        val t = free.removeFirstOrNull()
        if (t == null) {
            // The helper is behind. The next picture that does go does not follow the last one.
            epoch++
            if (++busy == 120) {
                tooSlow = true; ready = false
                failure = "${Helper.name} is too busy. Turn it off and on to try again."
                log.warn("Helper FG stopped: it could not keep up")
            }
            return null
        }
        t.w = w; t.h = h; t.dw = dw; t.dh = dh; t.compact = Config.compact; t.view.set(v); t.far = far
        t.made = false
        if (t.bytes > t.upSize || t.pixels > t.downSize) {
            abandoned.add(t); epoch++; t.empty = true
            outgoing.put(t)
            return null
        }
        busy = 0; t.empty = false
        t.own = own; t.number = own?.number ?: 0
        t.wanted = wanted; t.epoch = epoch
        if (own == null) {
            encoder.run(src,w,h,t.compact,false,t.mainUp!!.glBuffer)
            glBindTextureUnit(95,0)
            glMemoryBarrier(GL_ALL_BARRIER_BITS)
            glCopyNamedBufferSubData(buffer,t.mainUp!!.glBuffer,offset,t.pixels,Distances.bytes(dw,dh))
            t.packed = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0)
            glFlush()
        }
        t.started = System.nanoTime()
        outgoing.put(t)
        return t
    }
    /** Whether [t] is back, waiting for it up to [patience] nanoseconds. */
    fun back(t: Trip, patience: Long) = t.landed.tryAcquire(patience,TimeUnit.NANOSECONDS).also { if (it) t.landed.release() }
    /** Ends a trip that is back, putting its generated picture into [fbo]. False if there is none. */
    fun receive(t: Trip, fbo: Int): Boolean {
        t.landed.acquire()
        val made = t.made
        if (made) {
            tripMs += (((System.nanoTime()-t.started)/1e6)-tripMs)*0.1
            decoder.run(t.mainDown!!.glBuffer,t.w,t.h,t.compact,false,fbo)
            if (t.released != 0L) glDeleteSync(t.released)
            t.released = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0)
            glFlush()
        }
        free.addLast(t)
        return made
    }
    fun abandon(t: Trip) { abandoned.add(t) }
}
