package rdna.dual.client

import com.mojang.blaze3d.opengl.GlCommandEncoder
import com.mojang.blaze3d.opengl.GlConst
import com.mojang.blaze3d.opengl.GlDevice
import com.mojang.blaze3d.opengl.GlStateManager
import com.mojang.blaze3d.opengl.GlTexture
import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.GpuTexture
import net.minecraft.client.Minecraft
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.lwjgl.opengl.GL45C.*
import org.slf4j.LoggerFactory
import rdna.dual.client.tap.TapBase
import rdna.dual.client.tap.Turn
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/** Brackets the world part of a frame: scales it, shares it between the cards, and assembles the result. */
object LevelFrame {
	private val log = LoggerFactory.getLogger("dualrdna")
	var activeTarget: RenderTarget? = null
		private set
	private var scaled: TextureTarget? = null
	val timer by lazy { GpuTimer() }
	private var cpuStart = 0L
	/** When the game began the world picture that is on the main target now. */
	var content = 0L; private set
	private var cpuSum = 0L
	private var cpuCount = 0
	private var waitSum = 0L
	private var waitTotal = 0L
	private var waitSeen = 0L

	/** The main card's finished columns, kept until the helper's columns for the same frame arrive. */
	private class Half(val index: Int) { var tex = 0; var fbo = 0; var w = 0; var h = 0; var split = 0; var arrived = false; var fence = 0L; var depth = 0; var fsr = false; var simple = false; var number = 0; val view = View()
		/** For frame generation: how far the farthest thing was, 0 without distances, and our card's own distances. */
		var job: ScaleJob? = null
		var inputW = 0; var inputH = 0
		var farthest = 0f; var far = 0; var farSize = 0L
		/** Drawn straight into this one, so nothing had to be copied. */
		var target: TextureTarget? = null
		var began = 0L
	}
	private val halves = Array(Helper.RING) { Half(it) }
	private val decoder by lazy { PixelCodec.Decoder() }
	private val pending = ArrayDeque<Half>()
	private var frame = 0
	private var current: Half? = null
	private val keep = Depth.Keep()
	private var kept = false
	private var jitter = 0
	private val shown = View()
	private var shownAt = 0L
	@Volatile private var fsr = false
	/** FSR 1 instead, for the finished pictures of shaders and Distant Horizons. */
	private var simple = false
	val primaryScale = CardScale { Config.mainSharp }
	val helperScale = CardScale { Config.helperSharp }
	private var epoch = 0
	private var settings = -1
	private val phases = IntArray(2)
	val upscaling get() = current?.let { it.fsr || (it.job?.version ?: 0) >= 2 } == true
	@Volatile var sharing = false; private set
	/** Part of the picture the helper draws. */
	@Volatile var share = 0.25f; private set

	fun begin() {
		cpuStart = System.nanoTime()
		AntiLag.begin()
		Mirror.profile.frame()
		val main = Minecraft.getInstance().mainRenderTarget
		val tap = TapBase.on
		var pc = Config.perCard && main.height >= 64
		var useScale = pc && (Config.primary > 0 || Config.secondary > 0 && Config.helperDraws)
		val mode = if (pc) Config.primary * 100 + Config.secondary * 10 + Config.quality + (if (useScale) 1000 else 0) else -1
		if (mode != settings) {
			Between.flushHeld()
			drain()
			together = 2
			settings = mode
			epoch++
			phases.fill(0)
		}
		if (tap) {
            Workload.begin(main.width,main.height)
            stock(main)
            takeTurn(main.height >= 64)
        }
		// Giving up on the second card just now ends per-card mode too.
		if (pc && !Config.perCard) { pc = false; useScale = false }
		simple = !pc && Fsr1.instead && Config.fsr > 0 && Config.clash.isEmpty() && main.height >= 64
		fsr = !pc && !simple && Config.fsr > 0 && main.height >= 64 && Fsr.prepare(low(main.width), low(main.height), main.width, main.height)
		Sharpen.set(if (fsr) -(ln(Fsr.ratio) / ln(2f)) - 1f else 0f)
		val smaller = fsr || simple || useScale
		val scale = if (smaller) 1 / Fsr.ratio else Config.scale
		var t: RenderTarget = main
		if (scale != 1f) {
			val w = if (smaller) low(main.width) else max(1, (main.width * scale).roundToInt())
			val h = if (smaller) low(main.height) else max(1, (main.height * scale).roundToInt())
			t = scaled ?: TextureTarget("DualRDNA world", w, h, true).also { scaled = it }
			if (t.width != w || t.height != h) t.resize(w, h)
		}
		val own = if (tap && taking && TapBase.main && t === main && targets && !smaller) pool.removeLastOrNull() else null
		if (own != null) t = own
		if (TapBase.main) timer.begin()
		val dual = if (tap) taking else Mirror.live && main.height >= 64 && Auto.useTwo()
		sharing = dual
		// FSR takes the picture before it is resized to the window.
		val outW = if (fsr || simple) t.width else main.width
		val outH = if (fsr || simple) t.height else main.height
		if (!dual || pending.any { it.w != outW || it.h != outH || it.fsr != fsr || it.simple != simple }) drain()
		generating = FrameGen.prepare(tap && main.height >= 64, main.width, main.height, outW, outH)
		if (generating || useScale) Horizon.begin()
		if (dual || smaller || generating) {
			if (dual && !tap) balance()
			val half = halves[frame % halves.size]
			half.number = frame++; half.began = cpuStart
			recycle(half); half.target = own
			half.split = if (tap) { if (TapBase.main) 0 else outW } else if (dual) (outW * share / 4).roundToInt() * 4 else 0
			prepare(half, outW, outH)
			current = half
			half.farthest = 0f; kept = false
			val card = if (half.split > 0) 1 else 0
			val version = (if (!useScale) 0 else if (card == 0) Config.primary else Config.secondary).let { if ((if (card == 0) primaryScale else helperScale).works(it)) it else 0 }
			half.inputW = t.width; half.inputH = t.height
			half.job = if (version > 0) ScaleJob(version,half.view,epoch) else null
			if (pc) half.view.level = null
			if (version >= 2) {
				val phase = ++phases[card]
				half.view.jx = Fsr.jitterX(phase); half.view.jy = Fsr.jitterY(phase)
			} else if (fsr) { jitter++; half.view.jx = Fsr.jitterX(jitter); half.view.jy = Fsr.jitterY(jitter) } else { half.view.jx = 0f; half.view.jy = 0f }
			if (tap) { if (!TapBase.main) { TapBase.frame(); Pace.sent(half.index); Trace.mark(half.index, Trace.BEGIN) } } else if (dual) Mirror.beginFrame(t.colorTexture as GlTexture, t.width, t.height, outW, outH, half.split, half.index)
		}
		if (t !== main) {
			RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(t.colorTexture!!, 0, t.depthTexture!!, 1.0)
			activeTarget = t
		}
	}

	fun end() {
		// getMainRenderTarget() answers with activeTarget while that is set, so clear it before asking.
		val world = activeTarget
		activeTarget = null
		val main = Minecraft.getInstance().mainRenderTarget
		val t = world ?: main
		val half = current
        var unique = true
        var fromHelper = false
        current = null
		if (TapBase.on) endTurn(half, t, main)
		if (Mirror.splitting) Mirror.endFrame()
		Mirror.profile.mark("resolve")
		GlStateManager._disableScissorTest()
		GlStateManager._colorMask(true, true, true, true)
		content = cpuStart
		if (half == null) {
			if (t !== main) Resolve.blit(fbo(t), 0, t.width, t.height, fbo(main), 0, main.width, main.height)
			timer.end(); Mirror.profile.end()
		} else {
			val column = (half.split.toLong() * t.width / half.w).toInt()
			if (half.target == null && column < t.width && !(half.job != null && primaryScale.draw(half.job,scene,(t.depthTexture as GlTexture).glId(),
				(t.colorTexture as GlTexture).glId(),t.width,t.height,half.fbo,half.w,half.h))) Resolve.blit(fbo(t), column, t.width, t.height, half.fbo, half.split, half.w, half.h)
			if (half.fsr) {
				val depth = (t.depthTexture as GlTexture).glId()
				Depth.keep(if (kept) keep.tex else depth, depth, half.split, half.w, half.h, half.view, half.depth)
				forgetState()
			}
			val light = Config.fast && Config.nativeTurns
			if (TapBase.on && half.split == 0 && !light) half.fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
			pending.addLast(half)
			// Start our own card before waiting on the other one.
			timer.end(); Mirror.profile.end()
			// Handing over the last picture did that already.
			if (!light || !sharing) glFlush()
			// Just switched on: nothing older to show yet, so wait for this one and show it again next frame.
			val lag = if (sharing) Config.queue else 0
			if (TapBase.on) {
				while (pending.size > lag + 1) discard(pending.removeFirst())
				val old = last?.takeIf { frame - it.number < halves.size - 1 && it.w == half.w && it.h == half.h && it.simple == half.simple }
				// Building up the delay: show each picture twice until enough are waiting.
				filling = pending.size <= lag && !filling
				val show = if (filling && old != null) null else pending.removeFirst()
				unique = show != null && take(show)
                if (unique && show != null) { fromHelper = show.split > 0; assemble(show, main); last?.let(::recycle); last = show; generateFrom(show, main) }
				else if (old != null) assemble(old, main)
			} else {
				val show = if (pending.size > lag) pending.removeFirst() else half
				while (pending.size > lag) take(pending.removeFirst())
				if (take(show)) assemble(show, main)
			}
		}
		if (TapBase.on) Workload.frame(sharing, helperDrew, unique, fromHelper)
        cpuSum += System.nanoTime() - cpuStart
		cpuCount++
		Recorder.frame(sharing, helperDrew, unique)
		if (Config.bench) Bench.frame()
	}

	// With Iris the cards take turns drawing whole frames: shader effects look across the entire picture.

	/** World pictures of the main card wait where they were drawn. */
	private val pool = ArrayList<TextureTarget>()
	private var made = 0
	private var targets = false
	private val iris = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("iris")
	/** Shader packs tie their own buffers to one world picture, so those keep copying. */
	private fun shaders() = iris && Packs.inUse()
	private object Packs { fun inUse() = net.irisshaders.iris.api.v0.IrisApi.getInstance().isShaderPackInUse }
	private fun recycle(h: Half) { h.target?.let { pool.add(it) }; h.target = null }
	/** Makes everything needed at once and on both cards, before the frame, so no frame is disturbed by it. */
	private fun stock(main: RenderTarget) {
		targets = Config.fast && Config.nativeTurns && Config.scale == 1f && main.height >= 64 && Config.helperDraws && !shaders()
		if (!targets) return
		everything()
		fun ready(t: TextureTarget) { val d = (RenderSystem.getDevice() as GlDevice).directStateAccess(); (t.colorTexture as GlTexture).let { it.getFbo(d, t.depthTexture); it.getFbo(d, null) } }
		while (made < Pace.MOST_WAITING + 3) { made++; pool.add(TextureTarget("DualRDNA turn $made", main.width, main.height, true).also(::ready)) }
		for (t in pool) if (t.width != main.width || t.height != main.height) { t.resize(main.width, main.height); ready(t) }
	}
	private var taking = false
	/** Frames both cards still have to draw before they can take turns, because something new needs setting up on each. */
	private var together = 2
	private var mark = 0

	private fun takeTurn(big: Boolean) {
		TapBase.world = true; TapBase.created = false
		val ready = together == 0 && Helper.marked == mark
		val two = big && Auto.useTwo()
		if (two && ready && !taking) Pace.reset()
		taking = two && ready
		val helper = taking && Pace.helperNext(behind() || pending.size < Config.queue)
		share = Pace.share
		helperDrew = helper
		val both = together > 0
		TapBase.main = !helper; TapBase.helper = helper || both
		Turn.begin(if (helper) 1 else 0, both)
		if (!helper) Between.showOwn()
		if ((taking || FrameGen.waiting > 0) && !helper) Between.begin()
	}
	private fun endTurn(half: Half?, t: RenderTarget, main: RenderTarget) {
		Between.end()
		if (TapBase.created) {
			together = 2
			// The helper has to catch up first, so show what our own card has.
			half?.job = null; half?.split = 0; half?.arrived = true
		} else if (together > 0 && --together == 0) TapBase.mark(++mark)
		// With something new set up halfway, neither card has the whole story.
		if (half != null && (generating || (half.job?.version ?: 0) >= 2) && !TapBase.created && half.view.level != null) distances(half, t)
		if (half != null && half.split > 0) {
			val slot = Helper.slots[half.index]
			slot.keepHere = generating && Config.keepHere && Config.remote && Helper.frames != 0L
			slot.sendDistances = generating && (!slot.keepHere || FrameGen.mainDelivering)
			slot.scaleJob = half.job?.let { ScaleJob(it.version,View().apply { set(it.view) },it.epoch) }
		}
		if (half != null && half.split > 0) TapBase.finish((t.colorTexture as GlTexture).glId(), t.width, t.height, half.w, half.h, half.index, Config.compact).also { Helper.sent(); Trace.mark(half.index, Trace.SENT) }
		TapBase.world = false; drewWorld = true
		Between.showOwn()
		menus()
	}
	/** From here on only the main card draws: menus, and putting the picture on screen. */
	@JvmStatic fun menus() { TapBase.main = true; TapBase.helper = false }
	/** Between frames both cards draw, to keep textures made by drawing up to date. */
	@JvmStatic fun everything() { TapBase.main = true; TapBase.helper = TapBase.on }
	/** Keeps the helper's picture back until the middle of the main card's next frame. False leaves showing it to the game. */
	@JvmStatic fun showLater(): Boolean {
		val main = Minecraft.getInstance().mainRenderTarget
		// Without a world in it, a menu for example, nothing would come along to show a picture kept back.
		if (!drewWorld) taking = false
		later = TapBase.on && taking && Config.even
		if (drewWorld && FrameGen.finished((main.colorTexture as GlTexture).glId(), main.width, main.height)) { drewWorld = false; later = true; return true }
		drewWorld = false
		if (!later) Between.flushHeld()
		else if (Config.fast && Config.nativeTurns) { if (helperDrew) Between.placeHelpers(fbo(main), main.width, main.height) else Between.placeOwn(fbo(main), main.width, main.height) }
		else if (helperDrew) Between.hold((main.colorTexture as GlTexture).glId(), main.width, main.height)
		// Showing it now could block until our card is done, while the helper waits for its next frame.
		else Between.holdOwn((main.colorTexture as GlTexture).glId(), main.width, main.height)
		return later
	}
	private var later = false
	private var drewWorld = false
	private var helperDrew = false
	@JvmStatic val shownLater get() = later
	@JvmStatic fun tick() { later = false; if (taking && TapBase.on) Pace.hold(); AntiLag.next(); everything(); RayRegen.tick() }

	private fun prepare(h: Half, w: Int, height: Int) {
		h.arrived = h.split == 0
		h.fsr = fsr; h.simple = simple
		if (h.w == w && h.h == height && (!fsr || h.depth != 0)) return
		if (h.tex != 0) { glDeleteFramebuffers(h.fbo); glDeleteTextures(h.tex) }
		if (h.depth != 0) { glDeleteTextures(h.depth); h.depth = 0 }
		if (fsr) h.depth = glCreateTextures(GL_TEXTURE_2D).also { glTextureStorage2D(it, 1, GL_R16UI, w, height) }
		h.tex = glCreateTextures(GL_TEXTURE_2D); h.fbo = glCreateFramebuffers()
		glTextureStorage2D(h.tex, 1, GL_RGBA8, w, height)
		glNamedFramebufferTexture(h.fbo, GL_COLOR_ATTACHMENT0, h.tex, 0)
		h.w = w; h.h = height
	}

	private var last: Half? = null
	private var filling = false
	/** Frames given up on that the helper will still deliver, and since when. */
	private val owed = LongArray(Helper.RING)
	/** Frames left out because the helper was late, since the last call to [drainSkipped]. */
	private var skipped = 0
	private var alone = 0
	fun drainSkipped(): String = "$skipped left out, $alone drawn alone".also { skipped = 0; alone = 0 }

	/** Whether the helper has fallen behind, for example while new terrain is on its way to it. Our card then carries on alone. */
	private fun behind(): Boolean {
		var any = Helper.backlog > 48_000_000
		val now = System.nanoTime()
		for (i in owed.indices) if (owed[i] != 0L) {
			if (Helper.slots[i].ready.tryAcquire()) owed[i] = 0
			else {
				any = true
				if (now - owed[i] > 60_000_000_000L) { log.error("The helper card stopped answering, continuing on one card"); Mirror.live = false; TapBase.stop(); return true }
			}
		}
		if (any) alone++
		return any
	}
	/** Lets go of a frame that will not be shown, without waiting for it. */
	private fun discard(h: Half) {
		if (h.fence != 0L) { glDeleteSync(h.fence); h.fence = 0 }
		recycle(h)
		if (h.arrived) return
		h.arrived = true
		if (!Helper.slots[h.index].ready.tryAcquire()) owed[h.index] = System.nanoTime()
	}
	/** Waits for the helper's columns. */
	private fun take(h: Half): Boolean {
		if (h.fence != 0L) {
			Pace.shown(false, glClientWaitSync(h.fence, 0, 0) == GL_TIMEOUT_EXPIRED)
			glDeleteSync(h.fence); h.fence = 0
		} else if (TapBase.on && !h.arrived) { Trace.mark(h.index, Trace.WANTED); Pace.shown(true, Helper.slots[h.index].ready.availablePermits() == 0) }
		if (h.arrived) return true
		val start = System.nanoTime()
		if (TapBase.on && !Helper.failed) {
			val there = Helper.slots[h.index].ready.tryAcquire((Pace.patience * 1e6).toLong(), TimeUnit.NANOSECONDS)
			val waited = System.nanoTime() - start
			Trace.mark(h.index, Trace.SHOWN)
			waitSum += waited; waitTotal += waited
			Workload.waiting(waited, there)
            Pace.missed(!there); Pace.needed(h.index, start, there)
			if (there) h.arrived = true else { skipped++; Trace.lost(h.index); discard(h); return false }
			if (!Helper.failed) return true
		}
		h.arrived = Helper.slots[h.index].ready.tryAcquire(3, TimeUnit.SECONDS) && !Helper.failed
		val waited = System.nanoTime() - start
		if (TapBase.on) Trace.mark(h.index, Trace.SHOWN)
		waitSum += waited; waitTotal += waited
		if (!h.arrived) { log.error("The helper card stopped answering, continuing on one card"); Mirror.live = false; TapBase.stop() }
		return h.arrived
	}

	private fun assemble(h: Half, main: RenderTarget) {
		content = h.began
		if (h.fsr) {
			if (upscale(h, main)) {
				glBlitNamedFramebuffer(Fsr.outFbo, fbo(main), 0, 0, main.width, main.height, 0, 0, main.width, main.height, GL_COLOR_BUFFER_BIT, GL_NEAREST)
			} else if (Fsr.ready) Resolve.blit(Fsr.colorFbo, 0, h.w, h.h, fbo(main), 0, main.width, main.height)
			return
		}
		if (h.simple) {
			// Turns are whole frames, so one card's picture fills it.
			var from = h.tex
			if (h.split > 0) {
				val s = Helper.slots[h.index]
				decoder.run(s.local, s.w, s.rows, s.compact, s.tight, Fsr1.input(h.w, h.h)); release(s)
				from = Fsr1.inputTexture
			}
			Fsr1.run(from, h.w, h.h, fbo(main), main.width, main.height)
			forgetState()
			return
		}
		val out = (main.colorTexture as GlTexture).glId()
		val s = Helper.slots[h.index]
		if (h.split < h.w) glCopyImageSubData(h.target?.let { (it.colorTexture as GlTexture).glId() } ?: h.tex, GL_TEXTURE_2D, 0, h.split, 0, 0, out, GL_TEXTURE_2D, 0, h.split, 0, 0, h.w - h.split, h.h, 1)
		if (h.split > 0) { decoder.run(s.local, s.w, s.rows, s.compact, s.tight, fbo(main)); release(s) }
		forgetState()
	}
	private var generating = false
	private val packer by lazy { Distances.Packer() }
	private val scene = Distances.Scene()
	/** Has the card that drew this frame pack how far away everything is. */
	private fun distances(h: Half, t: RenderTarget) {
		val depth = (t.depthTexture as GlTexture).glId(); val v = h.view; val s = scene
		s.kept = kept; s.near = v.near; s.far = v.far
		s.horizon = Horizon.texture; s.horizonNear = Horizon.near; s.horizonFar = Horizon.far
		h.farthest = if (generating) s.farthest else 0f
		if (h.split > 0) { TapBase.distances(depth, kept, s.horizon, v.near, v.far, s.horizonNear, s.horizonFar); return }
		s.world = if (kept) keep.tex else depth
		if (!generating) return
		val need = Distances.bytes(h.w, h.h)
		if (h.farSize != need) { if (h.far != 0) glDeleteBuffers(h.far); h.far = glCreateBuffers(); glNamedBufferStorage(h.far, need, 0); h.farSize = need }
		packer.run(s, depth, h.w, h.h, h.far, 0)
		forgetState()
	}
	/** Hands a finished world picture to the frame generator, before menus are drawn over it. */
	private fun generateFrom(h: Half, main: RenderTarget) {
		if (!FrameGen.on || h.farthest == 0f) return
		val s = Helper.slots[h.index]
		FrameGen.world((main.colorTexture as GlTexture).glId(), main.width, main.height, h.w, h.h, if (h.split > 0) s.local else h.far, if (h.split > 0) s.pixelBytes else 0L, h.view, h.farthest, if (h.split > 0) s else null)
		if (h.split > 0) release(s)
		forgetState()
	}
	private fun release(s: Slot) {
		if (s.released != 0L) glDeleteSync(s.released)
		s.released = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
	}

	/** Tells Minecraft its cached drawing state no longer holds. */
	fun forgetState() = (RenderSystem.getDevice().createCommandEncoder() as GlCommandEncoder).let { it.lastProgram = null; it.lastPipeline = null }

	private fun low(v: Int) = max(1, (v / Fsr.ratio).roundToInt())

	/** Joins both cards' columns at render size and lets FSR make the full picture. */
	private fun upscale(h: Half, main: RenderTarget): Boolean {
		if (!Fsr.prepare(h.w, h.h, main.width, main.height)) return false
		glCopyImageSubData(h.tex, GL_TEXTURE_2D, 0, h.split, 0, 0, Fsr.color, GL_TEXTURE_2D, 0, h.split, 0, 0, h.w - h.split, h.h, 1)
		val s = if (h.split > 0) Helper.slots[h.index] else null
		if (s != null) decoder.run(s.local, s.w, s.rows, s.compact, s.tight, Fsr.colorFbo)
		val v = h.view
		val now = System.nanoTime()
		val ms = ((now - shownAt) / 1e6).toFloat()
		// Old frames say nothing about a new place.
		val reset = ms > 500 || v.level !== shown.level || abs(v.x - shown.x) + abs(v.y - shown.y) + abs(v.z - shown.z) > 32
		Depth.motion(h.split, s?.local ?: 0, s?.pixelBytes ?: 0L, h.depth, h.w, h.h, v, if (reset) v else shown, Fsr.depth, Fsr.motion)
		if (s != null) release(s)
		val ok = Fsr.run(v.jx, v.jy, ms.coerceIn(0.1f, 100f), reset, v.near, v.fov)
		shown.set(v); shownAt = now
		forgetState()
		return ok
	}

	/** Shifts the view by a fraction of a pixel, different every frame, so FSR sees detail between pixels. */
	@JvmStatic fun jitter(projection: Matrix4f, world: Boolean) {
		val h = current ?: return
		if (world) unjittered.set(projection)
		if (!upscaling) return
		projection.set(Matrix4f().translation(2 * h.view.jx / h.inputW, 2 * h.view.jy / h.inputH, 0f).mul(projection))
	}
	/** Takes that shift out again. */
	fun unshift(projection: Matrix4f): Matrix4f {
		val h = current ?: return projection
		return if (!upscaling) projection else projection.set(Matrix4f().translation(-2 * h.view.jx / h.inputW, -2 * h.view.jy / h.inputH, 0f).mul(projection))
	}
	private val unjittered = Matrix4f(); private val row = org.joml.Vector4f()
	@JvmStatic fun view(modelView: Matrix4fc, x: Double, y: Double, z: Double) {
		RayRegen.camera(x, y, z)
		val h = current ?: return
		if (!upscaling && !generating) return
		val v = h.view
		modelView.getRow(0, row); v.right.set(row.x, row.y, row.z)
		modelView.getRow(1, row); v.up.set(row.x, row.y, row.z)
		modelView.getRow(2, row); v.forward.set(-row.x, -row.y, -row.z)
		Depth.clip(unjittered, modelView, v.clip)
		v.x = x; v.y = y; v.z = z
		v.far = Minecraft.getInstance().gameRenderer.depthFar
		v.fov = 2 * atan(1 / unjittered.m11())
		v.level = Minecraft.getInstance().level
	}
	@JvmStatic fun worldDrawn(depth: GpuTexture) {
		val h = current ?: return
		if (!upscaling && !generating) return
		val format = GlConst.toGlInternalId(depth.format)
		val w = depth.getWidth(0); val height = depth.getHeight(0)
		if (TapBase.on) {
			kept = true
			if (h.split > 0) TapBase.keep((depth as GlTexture).glId(), w, height, format) else keep.copy((depth as GlTexture).glId(), w, height, format)
			return
		}
		keep.copy((depth as GlTexture).glId(), w, height, format)
		kept = true
		Mirror.keepDepth(depth.glId(), w, height, format, h.view.near, h.view.far)
	}

	private fun drain() {
		last?.let(::recycle); last = null
		while (pending.isNotEmpty()) pending.removeFirst().let { if (TapBase.on) discard(it) else take(it) }
	}

	/** Gives the helper as many columns as it can deliver without the main card having to wait for them. */
	private fun balance() {
		if (Config.share > 0) { share = Config.share; return }
		if (frame % 8 != 0) return
		val waited = (waitTotal - waitSeen) / 8e6
		waitSeen = waitTotal
		val step = if (Config.lag > 0) { if (waited > 0.4) -0.01 else 0.005 } else {
			// Without delay there is always a wait, so aim for both cards finishing together.
			val a = timer.lastMs; val b = Helper.drawMs + Helper.downloadMs + Helper.uploadMs
			if (a <= 0 || b <= 0) return
			0.08 * (a - b) / (a + b)
		}
		share = (share + step).toFloat().coerceIn(0.05f, 0.9f)
	}

	/** Mean milliseconds per frame spent issuing the world, and waiting for the helper, since the last call. */
	fun drainCpuMs(): Pair<Double, Double> {
		val n = max(1, cpuCount) * 1e6
		val m = Pair((cpuSum - waitSum) / n, waitSum / n)
		cpuSum = 0; cpuCount = 0; waitSum = 0
		return m
	}

	fun fbo(t: RenderTarget): Int =
		(t.colorTexture as GlTexture).getFbo((RenderSystem.getDevice() as GlDevice).directStateAccess(), t.depthTexture)
}

/** Averages a band of columns down to output resolution, halving first when one bilinear step would skip pixels. */
object Resolve {
	private class Step(val w: Int, val h: Int) {
		val tex = glCreateTextures(GL_TEXTURE_2D)
		val fbo = glCreateFramebuffers()
		init {
			glTextureStorage2D(tex, 1, GL_RGBA8, w, h)
			glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, tex, 0)
		}
		fun free() { glDeleteFramebuffers(fbo); glDeleteTextures(tex) }
	}
	private val steps = ThreadLocal.withInitial { ArrayList<Step>() }

	fun blit(src: Int, sx0: Int, sx1: Int, sh: Int, dst: Int, dx0: Int, dx1: Int, dh: Int) {
		var from = src; var a = sx0; var b = sx1; var h = sh; var level = 0
		val chain = steps.get()
		while (h > dh * 2) {
			val nw = (b - a) / 2; val nh = h / 2
			// Bands change width as the split moves, so keep textures that are wide enough.
			if (level < chain.size && (chain[level].h != nh || chain[level].w < nw)) { chain[level].free(); chain[level] = Step(nw + nw / 8 + 64, nh) }
			if (level == chain.size) chain.add(Step(nw + nw / 8 + 64, nh))
			glBlitNamedFramebuffer(from, chain[level].fbo, a, 0, b, h, 0, 0, nw, nh, GL_COLOR_BUFFER_BIT, GL_LINEAR)
			from = chain[level].fbo; a = 0; b = nw; h = nh; level++
		}
		glBlitNamedFramebuffer(from, dst, a, 0, b, h, dx0, 0, dx1, dh, GL_COLOR_BUFFER_BIT, if (h == dh) GL_NEAREST else GL_LINEAR)
	}
}
