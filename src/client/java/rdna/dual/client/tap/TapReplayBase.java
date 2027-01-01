package rdna.dual.client.tap;

import org.lwjgl.opengl.GL46C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import rdna.dual.client.Batch;
import rdna.dual.client.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;

/** Keeps the helper's own names for everything the main card has, and performs the calls that need special care. Helper thread only. */
public abstract class TapReplayBase {
	private static final Logger LOG = LoggerFactory.getLogger("dualrdna");
	/** Told about frame boundaries. */
	public interface Frames {
		void begin();
		void firstDraw();
		void finish(int texture, int w, int h, int outW, int outH, int slot, boolean compact);
		void reached(int mark);
		void keep(int texture, int w, int h, int format);
		void distances(int depth, boolean kept, int horizon, float near, float far, float horizonNear, float horizonFar);
	}
	public Frames frames;

	protected static final class Program { int[] uniforms = new int[0], blocks = new int[0]; }
	protected int[] tex = new int[4096], buf = new int[4096], prog = new int[1024], fbo = new int[256], vao = new int[256], smp = new int[256];
	protected final HashMap<Integer, Program> programs = new HashMap<>();
	private Program program;
	private int programKey;
	private boolean drawn = true;
	private int errors;

	protected static int[] set(int[] t, int at, int v) {
		if (at >= t.length) t = Arrays.copyOf(t, Math.max(at + 1, t.length * 2));
		t[at] = v; return t;
	}
	protected static int get(int[] t, int at) { return at >= 0 && at < t.length ? t[at] : 0; }
	protected static long lng(int[] a, int i) { return a[i] & 0xFFFFFFFFL | (long) a[i + 1] << 32; }
	private final HashMap<Integer, int[]> ints = new HashMap<>();
	private final HashMap<Integer, float[]> floats = new HashMap<>();
	/** Null is recorded as length -1: some calls take it to mean zero. */
	protected int[] ints(int[] a, int p, int n) { if (n < 0) return null; int[] r = ints.computeIfAbsent(n, int[]::new); System.arraycopy(a, p, r, 0, n); return r; }
	protected float[] floats(int[] a, int p, int n) { if (n < 0) return null; float[] r = floats.computeIfAbsent(n, float[]::new); for (int i = 0; i < n; i++) r[i] = Float.intBitsToFloat(a[p + i]); return r; }
	protected void use(int p) { program = programs.get(p); programKey = p; }
	/** The helper's own program in use, to restore after our own work. */
	public int currentProgram() { return get(prog, programKey); }
	public int texture(int id) { return get(tex, id); }
	protected int location(int at) { return at < 0 || program == null || at >= program.uniforms.length ? -1 : program.uniforms[at]; }
	protected int block(int p, int at) { Program g = programs.get(p); return g == null || at >= g.blocks.length || at < 0 ? 0 : g.blocks[at]; }
	protected void draw() { if (!drawn) { drawn = true; frames.firstDraw(); } }

	protected abstract int step(int[] a, int p, ArrayList<Object> o);

	public void run(Batch b) {
		int[] a = b.ints; int p = 0;
		while (p < b.n) {
			int at = p;
			p = step(a, p, b.objects);
			if (Config.INSTANCE.debug) check(a, at, p);
		}
		int e = GL46C.glGetError();
		if (e != 0 && errors++ < 10) LOG.warn("helper GL error 0x{} in a batch of {} ints", Integer.toHexString(e), b.n);
		GL46C.glFlush();
	}
	private void check(int[] a, int at, int p) {
		int e = GL46C.glGetError();
		if (e != 0 && errors++ < 30) LOG.warn("helper GL error 0x{} in {} {}", Integer.toHexString(e), TapNames.of(a[at]), Arrays.toString(Arrays.copyOfRange(a, at + 1, Math.min(p, at + 20))));
	}
	private Program program(int id) { return programs.computeIfAbsent(id, k -> new Program()); }
	private static int[] pair(int[] t, int at, int v) {
		if (at >= t.length) { int n = t.length; t = Arrays.copyOf(t, at + 8); Arrays.fill(t, n, t.length, -1); }
		t[at] = v; return t;
	}

	protected int custom(int[] a, int p, ArrayList<Object> o) {
		switch (a[p]) {
			case TapBase.UNIFORM_AT -> {
				Program g = program(a[p + 1]); g.uniforms = pair(g.uniforms, a[p + 2], GL46C.glGetUniformLocation(get(prog, a[p + 1]), (String) o.get(a[p + 3])));
				if (programKey == a[p + 1]) program = g;
				return p + 4;
			}
			case TapBase.BLOCK_AT -> {
				Program g = program(a[p + 1]); g.blocks = pair(g.blocks, a[p + 2], GL46C.glGetUniformBlockIndex(get(prog, a[p + 1]), (String) o.get(a[p + 3])));
				if (programKey == a[p + 1]) program = g;
				return p + 4;
			}
			case TapBase.SOURCE -> { GL46C.glShaderSource(get(prog, a[p + 1]), (String) o.get(a[p + 2])); return p + 3; }
			case TapBase.BUFFER_WRITE -> { GL46C.nglBufferSubData(a[p + 1], lng(a, p + 2), lng(a, p + 4), lng(a, p + 6)); return p + 8; }
			case TapBase.WRITE -> { GL46C.nglNamedBufferSubData(get(buf, a[p + 1]), lng(a, p + 2), lng(a, p + 4), lng(a, p + 6)); return p + 8; }
			case TapBase.MULTI_DRAW -> { draw(); GL46C.nglMultiDrawElementsBaseVertex(a[p + 1], lng(a, p + 4), a[p + 2], lng(a, p + 6), a[p + 3], lng(a, p + 8)); return p + 10; }
			case TapBase.TEX_1D -> { GL46C.glTexImage1D(a[p + 1], a[p + 2], a[p + 3], a[p + 4], 0, a[p + 5], a[p + 6], lng(a, p + 7)); return p + 9; }
			case TapBase.TEX_2D -> { GL46C.glTexImage2D(a[p + 1], a[p + 2], a[p + 3], a[p + 4], a[p + 5], 0, a[p + 6], a[p + 7], lng(a, p + 8)); return p + 10; }
			case TapBase.TEX_3D -> { GL46C.glTexImage3D(a[p + 1], a[p + 2], a[p + 3], a[p + 4], a[p + 5], a[p + 6], 0, a[p + 7], a[p + 8], lng(a, p + 9)); return p + 11; }
			case TapBase.TEX_SUB -> { GL46C.glTexSubImage2D(a[p + 1], a[p + 2], a[p + 3], a[p + 4], a[p + 5], a[p + 6], a[p + 7], a[p + 8], lng(a, p + 9)); return p + 11; }
			case TapBase.SAMPLERS -> { for (int i = 0; i < a[p + 2]; i++) GL46C.glBindSampler(a[p + 1] + i, get(smp, a[p + 3 + i])); return p + 3 + a[p + 2]; }
			case TapBase.FRAME -> { drawn = false; frames.begin(); return p + 1; }
			case TapBase.FINISH -> { frames.finish(get(tex, a[p + 1]), a[p + 2], a[p + 3], a[p + 4], a[p + 5], a[p + 6], a[p + 7] != 0); return p + 8; }
			case TapBase.KEEP -> { frames.keep(get(tex, a[p + 1]), a[p + 2], a[p + 3], a[p + 4]); return p + 5; }
			case TapBase.DISTANCES -> {
				frames.distances(get(tex, a[p + 1]), a[p + 2] != 0, get(tex, a[p + 3]), Float.intBitsToFloat(a[p + 4]), Float.intBitsToFloat(a[p + 5]), Float.intBitsToFloat(a[p + 6]), Float.intBitsToFloat(a[p + 7]));
				return p + 8;
			}
			case TapBase.MARK -> { frames.reached(a[p + 1]); return p + 2; }
			default -> throw new IllegalStateException("bad recorded call " + a[p] + " at " + p);
		}
	}
}
