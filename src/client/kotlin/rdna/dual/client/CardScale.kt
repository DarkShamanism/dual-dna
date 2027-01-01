package rdna.dual.client

import org.lwjgl.opengl.GL45C.*
import kotlin.math.abs
import kotlin.math.pow

/** A snapshot belongs to its ring slot until the helper publishes the corresponding image. */
class ScaleJob(val version: Int, val view: View, val epoch: Int)

/** All GL objects and history stay on the context that drew the frame. */
class CardScale(private val sharp: () -> Float) {
    private val fsr by lazy { Upscaler() }
    private val spatial by lazy { Spatial() }
    private val pack by lazy { Distances.Packer() }
    private val motion by lazy { Distances.Motion(true) }
    private var buffer = 0
    private var bytes = 0L
    private val previous = View()
    private var stamp = 0L
    private var epoch = -1
    @Volatile var status = "idle"
    private val failed = java.util.concurrent.atomic.AtomicIntegerArray(5)
    /** Whether this card can still use [version]. Without it frames are only stretched, and must not be drawn shifted. */
    fun works(version: Int) = failed.get(version) == 0

    fun draw(job: ScaleJob?, scene: Distances.Scene?, after: Int, texture: Int, w: Int, h: Int, output: Int, ow: Int, oh: Int): Boolean {
        if (job == null || !works(job.version)) return false
        val saved = glGetInteger(GL_CURRENT_PROGRAM)
        try {
            if (job.version == 1) {
                spatial.run(texture,w,h,output,ow,oh,sharp())
                status = "FSR 1"
                return true
            }
            if (scene == null || job.view.level == null) return false
            if (!fsr.prepare(w,h,ow,oh,job.version)) {
                status = fsr.problem ?: "unavailable"
                failed.set(job.version,1)
                return false
            }
            val v = job.view
            val ms = (System.nanoTime() - stamp) / 1e6f
            val need = Distances.bytes(w*2,h*2)
            val reset = epoch != job.epoch || ms > 500 || bytes != need || v.level !== previous.level ||
                abs(v.x-previous.x)+abs(v.y-previous.y)+abs(v.z-previous.z) > 32
            if (bytes != need) {
                if (buffer != 0) glDeleteBuffers(buffer)
                buffer = glCreateBuffers()
                glNamedBufferStorage(buffer,need,0)
                bytes = need
            }
            // Packer normally samples every second pixel. A doubled grid gives one distance per input pixel.
            pack.run(scene,after,w*2,h*2,buffer,0)
            motion.motion(buffer,0,w*2,h*2,v,scene.farthest,if (reset) v else previous,fsr.depth,fsr.motion)
            glCopyImageSubData(texture,GL_TEXTURE_2D,0,0,0,0,fsr.color,GL_TEXTURE_2D,0,0,0,0,w,h,1)
            if (!fsr.run(v.jx,v.jy,ms.coerceIn(0.1f,100f),reset,v.near,v.fov,sharp())) {
                status = fsr.problem ?: "dispatch failed"
                failed.set(job.version,1)
                return false
            }
            glBlitNamedFramebuffer(fsr.outFbo,output,0,0,ow,oh,0,0,ow,oh,GL_COLOR_BUFFER_BIT,GL_NEAREST)
            previous.set(v)
            stamp = System.nanoTime()
            epoch = job.epoch
            status = fsr.provider
            return true
        } catch (e: Throwable) {
            failed.set(job.version,1)
            status = "unavailable"
            org.slf4j.LoggerFactory.getLogger("dualrdna").error("Per-card upscale failed",e)
            return false
        } finally {
            glUseProgram(saved)
        }
    }

    /** Reuse the EASU and RCAS math without changing the game's raster state. */
    private class Spatial {
        private fun compute(fragment: String): Int {
            val body = fragment.substringAfter("out vec4 color;").substringBeforeLast("}")
                .replace("gl_FragCoord.xy","(vec2(pixel) + 0.5)")
                .replace("void main() {","void main() { ivec2 pixel = ivec2(gl_GlobalInvocationID.xy); if(any(greaterThanEqual(pixel,imageSize(dst)))) return; vec4 color;")
            return Depth.compile("""
                #version 450
                layout(local_size_x=8,local_size_y=8) in;
                layout(binding=21) uniform sampler2D src;
                layout(binding=6,rgba8) writeonly uniform image2D dst;
                uniform vec2 ratio;
                uniform float amount;
                $body
                imageStore(dst,pixel,color); }
            """.trimIndent())
        }
        private val easu = compute(Fsr1.EASU)
        private val rcas = compute(Fsr1.RCAS)
        private var mid = 0
        private var width = 0
        private var height = 0
        fun run(src: Int,w: Int,h: Int,fbo: Int,ow: Int,oh: Int,sharp: Float) {
            if (width != ow || height != oh) {
                if (mid != 0) glDeleteTextures(mid)
                mid = glCreateTextures(GL_TEXTURE_2D)
                glTextureStorage2D(mid,1,GL_RGBA8,ow,oh)
                width = ow
                height = oh
            }
            fun pass(program: Int,input: Int,output: Int) {
                glUseProgram(program)
                glBindSampler(21,0)
                glBindTextureUnit(21,input)
                glBindImageTexture(6,output,0,false,0,GL_WRITE_ONLY,GL_RGBA8)
                glDispatchCompute((ow+7)/8,(oh+7)/8,1)
                glMemoryBarrier(GL_ALL_BARRIER_BITS)
                glBindTextureUnit(21,0)
            }
            glProgramUniform2f(easu,glGetUniformLocation(easu,"ratio"),w.toFloat()/ow,h.toFloat()/oh)
            glProgramUniform1f(rcas,glGetUniformLocation(rcas,"amount"),2f.pow(sharp-1))
            if (w != ow || h != oh) pass(easu,src,mid)
            pass(rcas,if (w == ow && h == oh) src else mid,glGetNamedFramebufferAttachmentParameteri(fbo,GL_COLOR_ATTACHMENT0,GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME))
        }
    }
}
