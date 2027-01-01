package rdna.dual.client

import com.mojang.blaze3d.buffers.GpuBuffer
import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.opengl.GlBuffer
import com.mojang.blaze3d.opengl.GlConst
import com.mojang.blaze3d.opengl.GlRenderPass
import com.mojang.blaze3d.opengl.GlTexture
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.platform.DepthTestFunction
import com.mojang.blaze3d.platform.LogicOp
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.preprocessor.GlslPreprocessor
import com.mojang.blaze3d.shaders.ShaderSource
import com.mojang.blaze3d.shaders.ShaderType
import com.mojang.blaze3d.shaders.UniformType
import com.mojang.blaze3d.textures.GpuTexture
import com.mojang.blaze3d.textures.GpuTextureView
import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.blaze3d.vertex.VertexFormatElement
import net.minecraft.client.Minecraft
import org.lwjgl.system.MemoryUtil
import org.slf4j.LoggerFactory
import rdna.dual.client.tap.TapBase
import java.nio.ByteBuffer
import java.util.IdentityHashMap

/** Records what Minecraft asks of its own card so the helper card can repeat it. Render thread only. */
object Mirror {
	private val log = LoggerFactory.getLogger("dualrdna")
	/** The helper exists and is healthy; resources are being copied to it. */
	@JvmField var live = false
	/** The current world frame is shared between the cards. */
	@JvmField var splitting = false
	private var levelColor = 0
	private var skipPass = true
	/** The current pass draws into the shared world target, so the main card keeps to its own columns. */
	@JvmField var clipPass = false
	@JvmField var clipX = 0
	/** Leftmost position the main card draws and rightmost the helper draws, in clip space. */
	@JvmField var clipNdc = -1f
	@JvmField var helperNdc = 1f

	internal var b = Batch()
	internal var openViews = 0
	private val names = HashMap<String, Int>()
	private val pipelines = IdentityHashMap<RenderPipeline, Int>()
	private var pipelineCount = 0
	private var lastPipeline = -1

	fun start() {
		// With Iris every OpenGL call is recorded instead.
		if (TapBase.on) TapBase.start() else live = Helper.start()
	}

	internal fun fail(e: Throwable) {
		log.error("Mirroring failed, continuing on one card", e)
		live = false; splitting = false; clipPass = false
	}
	internal inline fun rec(block: Batch.() -> Unit) {
		if (!live) return
		if (Helper.failed) { live = false; clipPass = false; return }
		try { b.block() } catch (e: Throwable) { fail(e) }
		if (openViews == 0 && (b.n > 30_000 || b.bytes > 2_000_000)) flush()
	}

	/** Benchmark count of buffer and texture bytes sent to the helper. */
	var sent = 0L
	fun flush() {
		sent += b.bytes
		if (!live || b.n == 0 || openViews > 0) return
		Helper.submit(b)
		b = Helper.freeBatch()
	}

	private fun copyIn(b: Batch, src: Long, len: Long): Long {
		val p = b.alloc(len); MemoryUtil.memCopy(src, p, len); return p
	}

	// Resources

	@JvmStatic fun texNew(id: Int, usage: Int, format: Int, w: Int, h: Int, levels: Int) = rec {
		put(Op.TEX_NEW); put(id); put(if (usage and 16 != 0) 1 else 0); put(format); put(w); put(h); put(levels)
	}
	@JvmStatic fun texDel(id: Int) = rec { put(Op.TEX_DEL); put(id) }
	@JvmStatic fun bufNew(id: Int, size: Long, data: ByteBuffer?) = rec {
		val p = if (data == null) 0L else copyIn(this, MemoryUtil.memAddress(data), size)
		put(Op.BUF_NEW); put(id); putLong(size); putLong(p)
	}
	@JvmStatic fun bufDel(id: Int) = rec { put(Op.BUF_DEL); put(id) }
	@JvmStatic fun bufWrite(id: Int, offset: Long, data: ByteBuffer) = rec {
		val len = data.remaining().toLong()
		if (len > 0) { val p = copyIn(this, MemoryUtil.memAddress(data), len); put(Op.BUF_WRITE); put(id); putLong(offset); putLong(len); putLong(p) }
	}
	@JvmStatic fun bufWrite(id: Int, offset: Long, data: Long, len: Long) = rec {
		val p = copyIn(this, data, len); put(Op.BUF_WRITE); put(id); putLong(offset); putLong(len); putLong(p)
	}
	@JvmStatic fun bufCopy(a: Int, b: Int, ao: Long, bo: Long, len: Long) = rec {
		put(Op.BUF_COPY); put(a); put(b); putLong(ao); putLong(bo); putLong(len)
	}
	@JvmStatic fun texWrite(id: Int, face: Int, level: Int, x: Int, y: Int, w: Int, h: Int, format: NativeImage.Format, src: Long, stride: Int) = rec {
		if (w <= 0 || h <= 0) return@rec
		val row = w.toLong() * format.components()
		val p = alloc(row * h)
		if (row == stride.toLong()) MemoryUtil.memCopy(src, p, row * h)
		else for (r in 0 until h) MemoryUtil.memCopy(src + r.toLong() * stride, p + r * row, row)
		put(Op.TEX_WRITE); put(id); put(face); put(level); put(x); put(y); put(w); put(h); put(GlConst.toGl(format)); putLong(p)
	}
	@JvmStatic fun texCopy(a: Int, b: Int, depth: Boolean, dx: Int, dy: Int, sx: Int, sy: Int, w: Int, h: Int) = rec {
		put(Op.TEX_COPY); put(a); put(b); put(if (depth) 1 else 0); put(dx); put(dy); put(sx); put(sy); put(w); put(h)
	}
	@JvmStatic fun samplerNew(id: Int, u: Int, v: Int, minLinear: Boolean, magLinear: Boolean, aniso: Int, maxLod: Float) = rec {
		put(Op.SAMPLER_NEW); put(id); put(u); put(v); put(if (minLinear) 9987 else 9986); put(if (magLinear) 9729 else 9728); put(aniso); put(maxLod.toRawBits())
	}
	fun samplerBias(id: Int, bias: Float) = rec { put(Op.SAMPLER_BIAS); put(id); put(bias.toRawBits()) }
	/** The world is drawn; the hand comes next. */
	fun keepDepth(id: Int, w: Int, h: Int, format: Int, near: Float, far: Float) { if (splitting) rec { put(Op.KEEP_DEPTH); put(id); put(w); put(h); put(format); put(near.toRawBits()); put(far.toRawBits()) } }
	@JvmStatic fun samplerDel(id: Int) = rec { put(Op.SAMPLER_DEL); put(id) }

	/** Hands the game ordinary memory to fill, then copies it to both cards. Reading back mapped video memory would crawl. */
	@JvmStatic fun wrapView(view: GpuBuffer.MappedView, slice: GpuBufferSlice): GpuBuffer.MappedView {
		if (TapBase.on) return tapView(view, slice)
		if (!live) return view
		val real = view.data()
		val len = real.remaining().toLong()
		val shadow = b.alloc(len)
		openViews++
		return object : GpuBuffer.MappedView {
			private val data = MemoryUtil.memByteBuffer(shadow, len.toInt())
			private var closed = false
			override fun data(): ByteBuffer = data
			override fun close() {
				if (closed) return
				closed = true
				MemoryUtil.memCopy(shadow, MemoryUtil.memAddress(real), len)
				view.close()
				openViews--
				rec { put(Op.BUF_WRITE); put((slice.buffer() as GlBuffer).handle); putLong(slice.offset()); putLong(len); putLong(shadow) }
			}
		}
	}

	private fun tapView(view: GpuBuffer.MappedView, slice: GpuBufferSlice): GpuBuffer.MappedView {
		val real = view.data()
		val len = real.remaining().toLong()
		val shadow = TapBase.openShadow(len)
		return object : GpuBuffer.MappedView {
			private val data = MemoryUtil.memByteBuffer(shadow, len.toInt())
			private var closed = false
			override fun data(): ByteBuffer = data
			override fun close() {
				if (closed) return
				closed = true
				MemoryUtil.memCopy(shadow, MemoryUtil.memAddress(real), len)
				view.close()
				TapBase.closeShadow((slice.buffer() as GlBuffer).handle, slice.offset(), len, shadow)
			}
		}
	}

	// Pipelines

	@JvmStatic fun pipeline(p: RenderPipeline, source: ShaderSource) {
		if (!live) return
		val v = source.get(p.vertexShader, ShaderType.VERTEX) ?: return
		val f = source.get(p.fragmentShader, ShaderType.FRAGMENT) ?: return
		val format = p.vertexFormat
		val attributes = format.elements.mapIndexed { i, e ->
			val kind = when (e.usage()) {
				VertexFormatElement.Usage.NORMAL, VertexFormatElement.Usage.COLOR -> 1
				else -> if (e.type() == VertexFormatElement.Type.FLOAT) 0 else 2
			}
			Attribute(format.elementAttributeNames[i], e.count(), GlConst.toGl(e.type()), kind, format.getOffset(e))
		}
		val spec = ProgramSpec(
			p.location.toString(), GlslPreprocessor.injectDefines(v, p.shaderDefines), GlslPreprocessor.injectDefines(f, p.shaderDefines),
			attributes, format.vertexSize, format,
			p.uniforms.map { UniformSpec(it.name(), if (it.type() == UniformType.UNIFORM_BUFFER) 0 else GlConst.toGlInternalId(it.textureFormat()!!)) },
			p.samplers.toList(), GlConst.toGl(p.vertexFormatMode),
			if (p.depthTestFunction == DepthTestFunction.NO_DEPTH_TEST) 0 else GlConst.toGl(p.depthTestFunction), p.isCull,
			p.blendFunction.map { intArrayOf(GlConst.toGl(it.sourceColor()), GlConst.toGl(it.destColor()), GlConst.toGl(it.sourceAlpha()), GlConst.toGl(it.destAlpha())) }.orElse(null),
			GlConst.toGl(p.polygonMode), p.isWriteDepth, p.isWriteColor, p.isWriteAlpha,
			p.depthBiasScaleFactor, p.depthBiasConstant, p.colorLogic == LogicOp.OR_REVERSE,
			(p.uniforms.map { it.name() } + p.samplers + BUILT_IN).associateWith(::nameId),
		)
		val id = pipelineCount++
		pipelines[p] = id
		rec { objects.add(spec); put(Op.PROGRAM); put(id); put(objects.size - 1) }
	}
	private val BUILT_IN = listOf("Projection", "Lighting", "Fog", "Globals")
	private fun nameId(s: String): Int = names.getOrPut(s) { names.size }

	@JvmStatic fun pipelinesCleared() { pipelines.clear(); rec { put(Op.PROGRAMS_CLEAR) } }

	fun pipelineId(p: RenderPipeline): Int = pipelines[p] ?: -1
	fun isLevel(texture: Int) = texture == levelColor

	// Drawing

	private fun wanted(color: GpuTexture): Boolean {
		val id = (color as GlTexture).glId()
		if (splitting) return true
		// Outside the shared part of a frame only offscreen work matters: atlases, light map.
		val main = (Minecraft.getInstance() as Minecraft?)?.mainRenderTarget ?: return true
		return id != levelColor && id != (main.colorTexture as GlTexture?)?.glId()
	}

	val profile by lazy { Profile("main") }
	@JvmStatic fun pass(color: GpuTextureView, clear: Int?, depth: GpuTextureView?, clearDepth: Double?) {
		if (!live) return
		val tex = color.texture() as GlTexture
		skipPass = !wanted(tex)
		clipPass = splitting && tex.glId() == levelColor
		lastPipeline = -1
		if (skipPass) return
		rec {
			put(Op.PASS); put(tex.glId()); put(color.baseMipLevel()); put((depth?.texture() as GlTexture?)?.glId() ?: 0)
			put(color.getWidth(0)); put(color.getHeight(0))
			put((if (clear != null) 1 else 0) or (if (clearDepth != null && depth != null) 2 else 0) or (if (clipPass) 4 else 0))
			put(clear ?: 0); put((clearDepth ?: 1.0).toFloat().toRawBits())
		}
	}
	@JvmStatic fun passEnd() { clipPass = false; skipPass = true }

	/** color or depth may be null; w = 0 clears everything. */
	@JvmStatic fun clear(color: GpuTexture?, argb: Int, depth: GpuTexture?, d: Double, x: Int, y: Int, w: Int, h: Int) {
		if (!live || !wanted(color ?: depth!!)) return
		if (color == null && !splitting) return
		rec {
			put(Op.CLEAR); put((color as GlTexture?)?.glId() ?: 0); put(argb); put((depth as GlTexture?)?.glId() ?: 0); put(d.toFloat().toRawBits())
			put(x); put(y); put(w); put(h)
		}
	}

	@JvmStatic fun setup(pass: GlRenderPass) {
		if (Config.profile) pass.pipeline?.let { profile.mark(it.info().location.path.substringAfterLast('/')) }
		if (!live || skipPass) return
		val pipe = pass.pipeline ?: return
		val id = pipelines[pipe.info()] ?: return
		rec {
			if (id != lastPipeline) { put(Op.PIPE); put(id); lastPipeline = id }
			for (name in pass.dirtyUniforms) {
				val u = pass.uniforms[name]
				if (u != null) { uniform(this, name, u); continue }
				val s = pass.samplers[name] ?: continue
				val view = s.view()
				put(Op.TEXTURE); put(nameId(name)); put(view.texture().glId()); put(view.baseMipLevel()); put(view.mipLevels()); put(s.sampler().id)
			}
			put(Op.SCISSOR)
			if (pass.isScissorEnabled) { put(1); put(pass.scissorX); put(pass.scissorY); put(pass.scissorWidth); put(pass.scissorHeight) }
			else { put(0); put(0); put(0); put(0); put(0) }
		}
	}
	private fun uniform(b: Batch, name: String, s: GpuBufferSlice) {
		b.put(Op.UNIFORM); b.put(nameId(name)); b.put((s.buffer() as GlBuffer).handle); b.putLong(s.offset()); b.putLong(s.length())
	}
	@JvmStatic fun uniform(name: String, s: GpuBufferSlice) { if (live && !skipPass) rec { uniform(this, name, s) } }

	@JvmStatic fun draw(pass: GlRenderPass, base: Int, first: Int, count: Int, type: VertexFormat.IndexType?, instances: Int) {
		if (!live || skipPass || lastPipeline < 0) return
		rec {
			put(Op.DRAW); put((pass.vertexBuffers[0] as GlBuffer?)?.handle ?: 0)
			put(if (type == null) 0 else (pass.indexBuffer as GlBuffer).handle)
			put(if (type == null) 0 else GlConst.toGl(type)); put(base); put(first); put(count); put(instances)
		}
	}

	// Frames

	/** Shares the coming world frame: the helper draws the left [split] output columns, the main card the rest.
	 * Side by side, both get their part of the horizon, where most chunks are. */
	fun beginFrame(color: GlTexture, w: Int, h: Int, outW: Int, outH: Int, split: Int, slot: Int) {
		levelColor = color.glId()
		if (!live) return
		val guard = if (w == outW) 0 else 2 * ((w + outW - 1) / outW)
		val column = (split.toLong() * w / outW).toInt()
		splitting = true
		clipX = maxOf(0, column - guard)
		clipNdc = 2f * (clipX - 1) / w - 1; helperNdc = 2f * (minOf(w, column + guard) + 1) / w - 1
		rec {
			put(Op.FRAME); put(levelColor); put(w); put(h); put(outW); put(outH); put(split); put(column); put(minOf(w, column + guard)); put(slot); put(if (Config.compact) 1 else 0)
		}
		flush()
	}
	fun endFrame() {
		splitting = false; clipPass = false
		rec { put(Op.FRAME_END) }
		flush()
	}
	fun levelTarget(id: Int) { levelColor = id }
}
