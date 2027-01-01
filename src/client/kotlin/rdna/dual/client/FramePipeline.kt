package rdna.dual.client

import org.lwjgl.opengl.GL45C.*

/** In dual mode both contexts see the same real frames. Only the selected gap reaches the display. */
object FrameGen {
    private val local = Generator()
    private var remote = false
    private var useMain = false
    private var alternate = false
    private var capture: Picture? = null
    /** Finished pictures whose generated one is still on its way from the helper, oldest first. */
    private val held = ArrayDeque<Picture>()
    private val ring = Array(8) { Picture() }
    private val queue = ArrayDeque<Pair<Picture,Boolean>>()
    private var index = 0
    private var shown = 0
    private var missed = 0
    private var localShown = 0
    private var real = 0
    private var lastMode = -1
    @JvmStatic var on = false; private set
    /** Generated pictures really come, not just wanted while the generator starts. */
    val delivering get() = useMain || remote && Remote.ready
    val mainDelivering get() = useMain
    val mainProvider get() = local.provider
    val waiting get() = queue.size + local.waiting
    val problem get() = if (remote) Remote.failure else local.problem
    val provider get() = if (remote) (if (useMain) local.provider + " + " else "") + Remote.status else local.provider
    val lastMs get() = if (useMain) local.lastMs else Remote.helperMs

    fun prepare(wanted: Boolean,w: Int,h: Int,dw: Int,dh: Int): Boolean {
        if (!Config.remote) Remote.forgive()
        val helper = wanted && Config.remote && Remote.failure == null
        val main = if (Config.perCard) Config.mainGen else Config.framegen
        val mode = (if (helper) 2 else 0) + (if (main) 1 else 0)
        if (lastMode != mode) {
            if (waiting > 0) Between.flushHeld()
            local.invalidate()
            Remote.epoch++
            alternate = false
            dropHeld()
            lastMode = mode
        }
        capture?.trip?.let(Remote::abandon); capture?.trip = null
        capture = null
        remote = helper
        useMain = local.prepare(main,wanted,w,h,dw,dh,if (Config.perCard) Config.genVersion else 4)
        on = remote || useMain
        return on
    }

    fun world(texture: Int,w: Int,h: Int,dw: Int,dh: Int,buffer: Int,offset: Long,v: View,far: Float,slot: Slot?) {
        // Frames from before the main card started generating came without distances.
        val here = slot == null || slot.far
        if (useMain) { if (here) local.world(texture,w,h,dw,dh,buffer,offset,v,far) else local.invalidate() }
        if (!remote) return
        val p = ring[index]
        if (p in held || queue.any { it.first === p }) Between.flushHeld()
        p.fit(w,h)
        p.copy(texture,p.world)
        capture = p
        p.chosen = !useMain || alternate
        alternate = !alternate
        p.made = false
        val own = slot?.own?.takeIf { slot.keepHere && it.number != 0L }
        p.trip = if (own != null || here) Remote.submit(texture,w,h,dw,dh,buffer,offset,v,far,p.chosen,own) else { Remote.epoch++; null }
    }
    fun finished(texture: Int,w: Int,h: Int): Boolean {
        if (!remote) return useMain && local.finished(texture,w,h)
        val p = capture ?: return false
        capture = null
        if (p.w != w || p.h != h) { p.trip?.let(Remote::abandon); p.trip = null; return false }
        p.copy(texture,p.color)
        if (useMain && local.finished(texture,w,h)) {
            local.consume { image,_,made ->
                if (made && !p.chosen) {
                    p.copy(image,p.output)
                    p.made = true
                    localShown++
                }
            }
        }
        held.addLast(p)
        // One picture comes in and one goes out, so the delay stays the same: a picture or two while the helper works.
        if (settle(if (held.size > MOST_HELD) PATIENCE else 0L)) while (held.size > MOST_HELD && settle(PATIENCE)) {}
        real++
        index = (index+1)%ring.size
        return true
    }
    /** Moves the oldest finished picture on, with the generated one that goes before it. False if that is not back yet. */
    private fun settle(patience: Long): Boolean {
        val p = held.firstOrNull() ?: return false
        val t = p.trip
        if (t != null && !Remote.back(t,patience)) {
            if (patience == 0L) return false
            Remote.abandon(t); p.trip = null
            if (p.chosen) missed++
        } else if (t != null) {
            val made = Remote.receive(t,p.generatedFbo)
            LevelFrame.forgetState()
            p.trip = null
            if (p.chosen) { p.made = made; if (made) { p.overlay(); shown++ } else missed++ }
        } else if (p.chosen) missed++
        held.removeFirst()
        if (p.made) queue.addLast(p to true)
        queue.addLast(p to false)
        return true
    }
    /** Stops waiting for the helper: the pictures themselves still have to be shown. */
    private fun dropHeld() {
        while (held.isNotEmpty()) {
            val p = held.removeFirst()
            p.trip?.let(Remote::abandon); p.trip = null
            if (p.made) queue.addLast(p to true)
            queue.addLast(p to false)
        }
    }
    private const val MOST_HELD = 2
    private const val PATIENCE = 12_000_000L

    fun show() {
        val next = queue.removeFirstOrNull() ?: return local.show()
        val p = next.first
        if (next.second) Rates.generated()
        Between.toScreen(if (next.second) p.generatedFbo else p.realFbo,p.w,p.h)
    }
    fun flush() { dropHeld(); while (queue.isNotEmpty()) show(); local.flush() }
    fun drain(): String {
        val stats = local.drain()
        val result = if (!remote) stats else "$shown helper, $localShown main, $real real, $missed helper gaps skipped, ${Remote.status}, %.1f ms there and back, %.1f on the helper: in %.1f, generating %.1f, out %.1f".format(Remote.tripMs,Remote.helperMs,Remote.inMs,Remote.madeMs,Remote.outMs)
        shown = 0; missed = 0; localShown = 0; real = 0
        return result
    }

    private val composite by lazy { Depth.compile("""
        #version 450
        layout(local_size_x=8,local_size_y=8) in;
        layout(binding=21) uniform sampler2D world;
        layout(binding=22) uniform sampler2D color;
        layout(binding=6,rgba8) uniform image2D dst;
        void main() {
            ivec2 p=ivec2(gl_GlobalInvocationID.xy);
            if(any(greaterThanEqual(p,imageSize(dst)))) return;
            vec3 hud=texelFetch(color,p,0).rgb, change=hud-texelFetch(world,p,0).rgb;
            if(change==vec3(0.0)) return;
            // Slight changes are see-through effects such as the vignette: lay them over the generated picture. Strong ones are menus and bars.
            float most=max(abs(change.r),max(abs(change.g),abs(change.b)));
            vec3 laid=clamp(imageLoad(dst,p).rgb+change,0.0,1.0);
            imageStore(dst,p,vec4(mix(laid,hud,smoothstep(0.15,0.35,most)),1.0));
        }
    """.trimIndent()) }
    private class Picture {
        var w=0; var h=0
        var world=0; var color=0; var output=0
        var realFbo=0; var generatedFbo=0
        /** The generated picture before this one is the helper's to make, and this one's journey there. */
        var chosen=false; var made=false; var trip: Trip? = null
        fun fit(width:Int,height:Int) {
            if (width==w && height==h) return
            w=width; h=height
            fun replace(old:Int):Int {
                glDeleteTextures(old)
                return glCreateTextures(GL_TEXTURE_2D).also { glTextureStorage2D(it,1,GL_RGBA8,w,h) }
            }
            world=replace(world); color=replace(color); output=replace(output)
            if (realFbo==0) { realFbo=glCreateFramebuffers(); generatedFbo=glCreateFramebuffers() }
            glNamedFramebufferTexture(realFbo,GL_COLOR_ATTACHMENT0,color,0)
            glNamedFramebufferTexture(generatedFbo,GL_COLOR_ATTACHMENT0,output,0)
        }
        fun copy(texture:Int,to:Int) = glCopyImageSubData(texture,GL_TEXTURE_2D,0,0,0,0,to,GL_TEXTURE_2D,0,0,0,0,w,h,1)
        fun overlay() {
            val saved=glGetInteger(GL_CURRENT_PROGRAM)
            glUseProgram(composite)
            glBindSampler(21,0); glBindSampler(22,0)
            glBindTextureUnit(21,world); glBindTextureUnit(22,color)
            glBindImageTexture(6,output,0,false,0,GL_READ_WRITE,GL_RGBA8)
            glDispatchCompute((w+7)/8,(h+7)/8,1)
            glMemoryBarrier(GL_ALL_BARRIER_BITS)
            glBindTextureUnit(21,0); glBindTextureUnit(22,0)
            glUseProgram(saved)
        }
    }
}
