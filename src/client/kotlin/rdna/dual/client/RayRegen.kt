package rdna.dual.client

import net.minecraft.client.Minecraft
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.lwjgl.opengl.EXTMemoryObject.*
import org.lwjgl.opengl.EXTMemoryObjectWin32.*
import org.lwjgl.opengl.EXTSemaphore.*
import org.lwjgl.opengl.EXTSemaphoreWin32.*
import org.lwjgl.opengl.GL45C.*
import org.lwjgl.system.JNI
import org.lwjgl.system.MemoryStack.stackPush
import org.lwjgl.system.MemoryUtil.*
import org.lwjgl.system.SharedLibrary
import org.lwjgl.system.windows.WindowsLibrary
import org.slf4j.LoggerFactory
import java.nio.file.Files
import kotlin.math.abs

/**
 * AMD Ray Regeneration on the rough reflections of Complementary's shaders. The pack scatters those rays at random and
 * smooths them over time by itself; here AMD's network gets the unsmoothed rays and does it instead. AMD only has it for
 * DirectX 12 and RX 9000 cards, so our small library (native/raygen.cpp) runs it there on pictures both sides share.
 * The pack is changed in memory while it loads, never on disk.
 */
object RayRegen {
	private val log = LoggerFactory.getLogger("dualrdna")
	const val PASS = "composite"
	/** Why it cannot run, until something changes. */
	var problem: String? = null; private set
	/** Whether the shaders in use now were loaded with our change. */
	private var patched = false
	private var ranAt = 0L
	var lastMs = 0.0; private set
	val iris = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("iris")
	/** Wanted, and nothing known that stops it. */
	private val wanted get() = Config.rayRegen && problem == null && iris
	/** Only our card has it, so it then draws every frame. */
	@JvmStatic val alone get() = wanted && patched && System.nanoTime() - ranAt < 2_000_000_000L
	val status: String get() = when {
		!Config.rayRegen -> "Off"
		!iris -> "Needs Iris"
		problem != null -> problem!!
		System.nanoTime() - ranAt < 2_000_000_000L -> "Running, %.1f ms a frame".format(lastMs)
		!patched -> "Needs Complementary shaders with block reflections"
		else -> "Waiting for the world"
	}

	// Changing the pack

	private val SPOT = Regex("""if\s*\(\s*opaqueSurface\s*\)\s*\{""")
	/** Marks raw reflections by a negative alpha that holds how far the ray went. The hand keeps the pack's own smoothing. */
	@JvmStatic fun patch(name: String, source: String): String {
		if (name != PASS || !wanted) return source
		if (SPOT.findAll(source).count() != 1 || !source.contains("refDist") || !source.contains("reflectOutput") || !source.contains("entityOrParticle")) return source
		patched = true
		log.info("Ray Regeneration: taking over this pack's reflections")
		return SPOT.replace(source) { "if (opaqueSurface && !entityOrParticle) { reflectOutput.a = -1.0 - clamp(refDist, 0.0, 30000.0); }\nif (opaqueSurface && entityOrParticle) {" }
	}
	private var loaded = false
	/** After the choice changed: the shaders have to load anew, with or without our change. */
	fun changed() {
		if (!iris) return
		problem = null
		if (Config.rayRegen != loaded) reload()
	}
	private fun reload() {
		loaded = wanted; patched = false; ranAt = 0
		if (Packs.inUse()) Packs.reload()
		if (!loaded) close()
	}
	private object Packs {
		fun inUse() = net.irisshaders.iris.api.v0.IrisApi.getInstance().isShaderPackInUse
		fun reload() = net.irisshaders.iris.Iris.reload()
	}
	@JvmStatic fun loading() { patched = false; loaded = wanted }
	private var again = false
	/** Between frames. */
	fun tick() { if (again) { again = false; reload() } }
	private fun fail(e: Throwable) {
		problem = e.message ?: e.javaClass.simpleName
		log.error("Ray Regeneration stopped", e)
		// Without us the marked reflections would stay noisy.
		again = true
	}

	// The library

	private var library: SharedLibrary? = null
	private fun entry(name: String) = library!!.getFunctionAddress(name).also { check(it != 0L) { "$name missing" } }
	private fun folder() = Minecraft.getInstance().gameDirectory.toPath().resolve("dualrdna").resolve("raygen").also(Files::createDirectories).toAbsolutePath()
	private fun load() {
		if (library != null) return
		val dir = folder()
		for (name in listOf("amd_fidelityfx_denoiser_dx12.dll", "amd_fidelityfx_loader_dx12.dll", "dualrdna_raygen.dll", "LICENSE-AMD-FidelityFX.md")) {
			val to = dir.resolve(name)
			val bytes = RayRegen::class.java.getResourceAsStream("/fsr/$name")!!.use { it.readBytes() }
			if (!Files.exists(to) || !Files.readAllBytes(to).contentEquals(bytes)) Files.write(to, bytes)
		}
		library = WindowsLibrary(dir.resolve("dualrdna_raygen.dll").toString())
	}

	private const val COUNT = 6
	/** Less of it than usual came closer to the true reflections, moving and still, see docs/BENCHMARKS.md. */
	private const val STABILITY = 2
	private val FORMATS = intArrayOf(GL_R32F, GL_RGBA16F, GL_RGBA16F, GL_RGBA8, GL_RGBA16F, GL_RGBA16F)
	private var self = 0L
	private var w = 0; private var h = 0
	private val memory = IntArray(COUNT); private val textures = IntArray(COUNT)
	private var semaphore = 0
	private var value = 0L
	private var index = 0
	private var prepare = 0; private var finish = 0
	private val timer by lazy { GpuTimer() }

	private fun open(width: Int, height: Int) {
		close(); load()
		w = width; h = height
		stackPush().use { st ->
			val shared = st.ncalloc(8, 1, 104); val o = st.ncalloc(8, 1, 48); val error = st.ncalloc(1, 1, 400)
			memPutAddress(o, memAddress(st.UTF8(glGetString(GL_RENDERER)!!))); memPutAddress(o + 8, memAddress(st.UTF16(folder().toString())))
			memPutInt(o + 16, w); memPutInt(o + 20, h); memPutAddress(o + 24, shared); memPutAddress(o + 32, error); memPutInt(o + 40, 400)
			self = JNI.callPP(o, entry("rrOpen"))
			check(self != 0L) { memUTF8(error) }
			while (glGetError() != 0) { }
			for (i in 0 until COUNT) {
				memory[i] = glCreateMemoryObjectsEXT()
				glMemoryObjectParameteriEXT(memory[i], GL_DEDICATED_MEMORY_OBJECT_EXT, GL_TRUE)
				glImportMemoryWin32HandleEXT(memory[i], memGetLong(shared + 48 + i * 8), GL_HANDLE_TYPE_D3D12_RESOURCE_EXT, memGetAddress(shared + i * 8))
				textures[i] = glCreateTextures(GL_TEXTURE_2D)
				glTextureStorageMem2DEXT(textures[i], 1, FORMATS[i], w, h, memory[i], 0)
			}
			semaphore = glGenSemaphoresEXT()
			glImportSemaphoreWin32HandleEXT(semaphore, GL_HANDLE_TYPE_D3D12_FENCE_EXT, memGetAddress(shared + 96))
			val e = glGetError()
			check(e == 0) { "OpenGL could not use DirectX 12's pictures ($e)" }
		}
		if (prepare == 0) { prepare = Depth.compile(PREPARE); finish = Depth.compile(FINISH) }
		val white = floatArrayOf(1f, 1f, 1f, 1f)
		glClearTexImage(textures[3], 0, GL_RGBA, GL_FLOAT, white)
		value = 0; index = 0; previous = null
		tune()
		log.info("Ray Regeneration ready at {}x{}", w, h)
	}
	/** AMD's own settings by number, as factors of their usual values. */
	@JvmField var keys: Map<Int, Float> = emptyMap()
	@JvmField var kinds = true
	private fun tune() = stackPush().use { st ->
		val k = st.ncalloc(8, 1, 16)
		for (i in 1..6) {
			memPutInt(k, i); memPutInt(k + 12, 0)
			val a = JNI.callPPI(self, k, entry("rrKey")); val usual = memGetFloat(k + 8)
			val f = keys[i] ?: if (i == STABILITY) 0.3f else 1f
			memPutFloat(k + 4, usual * f); memPutInt(k + 12, 1)
			val b = if (a == 0) JNI.callPPI(self, k, entry("rrKey")) else a
			if (Config.bench) log.info("BENCH ray key {} usually {}, now times {} ({})", i, usual, f, b)
		}
	}
	/** For the benchmark: "key:factor+key:factor", k0 leaves out telling materials apart. */
	fun settings(s: String) {
		kinds = !s.contains("k0")
		keys = s.split("+").filter { it.contains(":") }.associate { val (a, b) = it.split(":"); a.toInt() to b.toFloat() }
		if (self != 0L) tune()
	}
	private fun close() {
		if (self == 0L) return
		glFinish()
		glDeleteTextures(textures); textures.fill(0)
		for (m in memory) if (m != 0) glDeleteMemoryObjectsEXT(m)
		memory.fill(0)
		if (semaphore != 0) glDeleteSemaphoresEXT(semaphore)
		semaphore = 0
		JNI.callPV(self, entry("rrClose")); self = 0
	}

	// Each frame

	private var x = 0.0; private var y = 0.0; private var z = 0.0
	private var level: Any? = null
	@JvmStatic fun camera(x: Double, y: Double, z: Double) { this.x = x; this.y = y; this.z = z }
	private class Past(val view: Matrix4f, val projection: Matrix4f, val x: Double, val y: Double, val z: Double, val eye: org.joml.Vector3f, val level: Any?, val at: Long)
	private var previous: Past? = null

	/**
	 * Right after the pack's reflections were drawn. [reflection] is what they went to; [scaled] tells its size, and the
	 * others are the full-size distance, normal and smoothness pictures.
	 */
	@JvmStatic fun run(reflection: Int, rw: Int, rh: Int, depth: Int, normals: Int, smoothness: Int, modelView: Matrix4fc, projection: Matrix4fc) {
		if (!wanted || !patched) return
		val program = glGetInteger(GL_CURRENT_PROGRAM)
		try {
			if (self == 0L || w != rw || h != rh) open(rw, rh)
			val now = System.nanoTime()
			ranAt = now
			val mc = Minecraft.getInstance()
			val view = Matrix4f(modelView); val steady = LevelFrame.unshift(Matrix4f(projection))
			val eye = Matrix4f(view).invert().getTranslation(org.joml.Vector3f())
			val here = Past(view, steady, x, y, z, eye, mc.level, now)
			val p = previous?.takeIf { it.level === here.level && abs(it.x - x) + abs(it.y - y) + abs(it.z - z) < 32 && now - it.at < 500_000_000L }
			previous = here
			val o = p ?: here
			val dx = (x - o.x).toFloat(); val dy = (y - o.y).toFloat(); val dz = (z - o.z).toFloat()
			val far = mc.gameRenderer.renderDistance

			timer.begin()
			for ((i, t) in intArrayOf(reflection, depth, normals, smoothness).withIndex()) { glBindTextureUnit(UNIT + i, t); glBindSampler(UNIT + i, 0) }
			glUseProgram(prepare)
			for (i in 0..3) glUniform1i(i, UNIT + i)
			stackPush().use { st ->
				glUniformMatrix4fv(4, false, Matrix4f(projection).invert().get(st.mallocFloat(16)))
				glUniformMatrix4fv(5, false, Matrix4f(view).invert().get(st.mallocFloat(16)))
				glUniformMatrix4fv(6, false, Matrix4f(o.view).get(st.mallocFloat(16)))
				glUniformMatrix4fv(7, false, Matrix4f(o.projection).get(st.mallocFloat(16)))
				glUniformMatrix4fv(8, false, Matrix4f(steady).mul(view).get(st.mallocFloat(16)))
			}
			glUniform3f(9, dx, dy, dz)
			glUniform1f(10, rough); glUniform1i(11, if (kinds) 1 else 0)
			intArrayOf(0, 1, 2, 4).forEachIndexed { unit, t -> glBindImageTexture(unit, textures[t], 0, false, 0, GL_WRITE_ONLY, FORMATS[t]) }
			glDispatchCompute((w + 7) / 8, (h + 7) / 8, 1)
			glMemoryBarrier(GL_ALL_BARRIER_BITS)
			timer.end()

			val given = ++value; val taken = ++value
			val layouts = IntArray(COUNT) { GL_LAYOUT_GENERAL_EXT }
			signal(given)
			glSignalSemaphoreEXT(semaphore, intArrayOf(), textures, layouts)
			glFlush()
			stackPush().use { st ->
				val f = st.ncalloc(8, 1, 176)
				memPutLong(f, given); memPutLong(f + 8, taken)
				memPutFloat(f + 16, -dx + o.eye.x - eye.x); memPutFloat(f + 20, -dy + o.eye.y - eye.y); memPutFloat(f + 24, -dz + o.eye.z - eye.z)
				memPutFloat(f + 28, 0f); memPutFloat(f + 32, 1e5f)
				memPutInt(f + 36, index++); memPutInt(f + 40, if (p == null) 1 else 0)
				Matrix4f(view).setTranslation(0f, 0f, 0f).getToAddress(f + 48)
				// DirectX counts depth from 0 to 1.
				Matrix4f().m22(0.5f).m32(0.5f).mul(steady).getToAddress(f + 112)
				val r = JNI.callPPI(self, f, entry("rrRun"))
				check(r == 0) { "AMD's denoiser failed ($r)" }
				lastMs = memGetFloat(f + 44).toDouble()
			}
			signal(taken)
			glWaitSemaphoreEXT(semaphore, intArrayOf(), textures, layouts)

			glUseProgram(finish)
			glBindTextureUnit(UNIT, textures[5]); glBindTextureUnit(UNIT + 1, depth)
			glUniform1i(0, UNIT); glUniform1i(1, UNIT + 1)
			glUniform2f(2, 0.05f, far)
			glBindImageTexture(0, reflection, 0, false, 0, GL_READ_WRITE, GL_RGBA16F)
			if (Config.bench) RayRegenTest.look(reflection, textures[4], textures[5], w, h, true)
			glUseProgram(finish)
			glBindImageTexture(0, reflection, 0, false, 0, GL_READ_WRITE, GL_RGBA16F)
			glDispatchCompute((w + 7) / 8, (h + 7) / 8, 1)
			glMemoryBarrier(GL_ALL_BARRIER_BITS)
		} catch (e: Throwable) { fail(e) }
		finally {
			for (i in 0..3) glBindTextureUnit(UNIT + i, 0)
			glUseProgram(program)
			LevelFrame.forgetState()
		}
	}
	private fun signal(v: Long) = stackPush().use { st -> glSemaphoreParameterui64vEXT(semaphore, GL_D3D12_FENCE_VALUE_EXT, st.longs(v)) }

	/** Far from the units the game and Iris keep account of. */
	private const val UNIT = 120
	/** The pack tilts its rays by up to 0.15 (1 - smoothness)², much less than a surface that rough really would. */
	@JvmField var rough = System.getProperty("dualrdna.rrrough")?.toFloatOrNull() ?: 0.35f

	// DirectX counts rows from the top, OpenGL from the bottom.
	private const val PREPARE = """#version 450 core
layout(local_size_x = 8, local_size_y = 8) in;
layout(location = 0) uniform sampler2D reflection;
layout(location = 1) uniform sampler2D depth;
layout(location = 2) uniform sampler2D normals;
layout(location = 3) uniform sampler2D smoothness;
layout(location = 4) uniform mat4 unproject;
layout(location = 5) uniform mat4 unview;
layout(location = 6) uniform mat4 oldView;
layout(location = 7) uniform mat4 oldProjection;
layout(location = 8) uniform mat4 clip;
layout(location = 9) uniform vec3 moved;
layout(location = 10) uniform float rough;
layout(location = 11) uniform bool kinds;
layout(binding = 0, r32f) uniform writeonly image2D outDepth;
layout(binding = 1, rgba16f) uniform writeonly image2D outMotion;
layout(binding = 2, rgba16f) uniform writeonly image2D outNormals;
layout(binding = 3, rgba16f) uniform writeonly image2D outNoisy;
float kindOf(vec4 s) { return kinds ? float((int(s.g * 255.1) * 7 + int(s.r * 8.0)) & 3) / 3.0 : 0.0; }
vec2 fold(vec3 n) {
	n.xy /= abs(n.x) + abs(n.y) + abs(n.z);
	if (n.z < 0.0) n.xy = (1.0 - abs(n.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(n.xy, vec2(0.0)));
	return n.xy * 0.5 + 0.5;
}
void main() {
	ivec2 p = ivec2(gl_GlobalInvocationID.xy); ivec2 size = textureSize(reflection, 0);
	if (any(greaterThanEqual(p, size))) return;
	ivec2 to = ivec2(p.x, size.y - 1 - p.y);
	vec4 c = texelFetch(reflection, p, 0);
	vec2 uv = (vec2(p) + 0.5) / vec2(size);
	ivec2 q = ivec2(uv * vec2(textureSize(depth, 0)));
	float z = texelFetch(depth, q, 0).r;
	vec4 s = texelFetch(smoothness, q, 0);
	// The network never mixes surfaces of different kinds, and there is room for four.
	float kind = kindOf(s);
	bool ours = c.a < 0.0 && !any(isnan(c)) && !any(isinf(c));
	if (ours) c = vec4(max(c.rgb, 0.0), -c.a - 1.0);
	else {
		// It looks at neighbours all the same, so gaps in a surface carry on what surrounds them instead of being black.
		vec4 sum = vec4(0.0); float far = 0.0, best = 1e9;
		for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) {
			ivec2 o = clamp(p + ivec2(x, y), ivec2(0), size - 1);
			vec4 n = texelFetch(reflection, o, 0);
			if (!(n.a < 0.0) || any(isnan(n)) || any(isinf(n))) continue;
			sum += vec4(max(n.rgb, 0.0), 1.0); far += -n.a - 1.0;
			float d = float(x * x + y * y);
			if (d < best) { best = d; kind = kindOf(texelFetch(smoothness, ivec2((vec2(o) + 0.5) / vec2(size) * vec2(textureSize(depth, 0))), 0)); }
		}
		c = sum.a > 0.0 ? vec4(sum.rgb, far) / sum.a : vec4(0.0);
		// Nothing near it, or sky: too far away to count, which leaves it as it is.
		if (sum.a == 0.0 || z >= 1.0) {
			imageStore(outDepth, to, vec4(-1e6)); imageStore(outMotion, to, vec4(0.0)); imageStore(outNormals, to, vec4(0.5, 0.5, 1.0, 0.0)); imageStore(outNoisy, to, vec4(c.rgb, 0.0));
			return;
		}
	}
	vec4 v = unproject * vec4(vec3(uv, z) * 2.0 - 1.0, 1.0); v /= v.w;
	vec4 here = unview * v;
	vec4 old = oldView * vec4(here.xyz + moved, 1.0);
	vec4 a = clip * here; vec4 b = oldProjection * old;
	vec2 motion = (b.xy / b.w - a.xy / a.w) * 0.5;
	vec3 n = texelFetch(normals, q, 0).rgb;
	n = dot(n, n) < 0.01 ? vec3(0.0, 1.0, 0.0) : normalize(n);
	imageStore(outDepth, to, vec4(v.z));
	imageStore(outMotion, to, vec4(motion.x, -motion.y, old.z - v.z, 0.0));
	imageStore(outNormals, to, vec4(fold(n), clamp((1.0 - s.r) * rough, 0.01, 1.0), kind));
	imageStore(outNoisy, to, c);
}"""
	private const val FINISH = """#version 450 core
layout(local_size_x = 8, local_size_y = 8) in;
layout(location = 0) uniform sampler2D clean;
layout(location = 1) uniform sampler2D depth;
layout(location = 2) uniform vec2 range;
layout(binding = 0, rgba16f) uniform image2D reflection;
void main() {
	ivec2 p = ivec2(gl_GlobalInvocationID.xy); ivec2 size = imageSize(reflection);
	if (any(greaterThanEqual(p, size))) return;
	if (!(imageLoad(reflection, p).a < 0.0)) return;
	vec3 c = texelFetch(clean, ivec2(p.x, size.y - 1 - p.y), 0).rgb;
	float z = texelFetch(depth, ivec2((vec2(p) + 0.5) / vec2(size) * vec2(textureSize(depth, 0))), 0).r;
	imageStore(reflection, p, vec4(any(isnan(c)) ? vec3(0.0) : c, 2.0 * range.x / (range.y + range.x - z * (range.y - range.x))));
}"""
}
