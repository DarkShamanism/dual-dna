package rdna.dual.client.tap;

import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.LoggerFactory;
import rdna.dual.client.Batch;
import rdna.dual.client.Between;
import rdna.dual.client.Config;
import rdna.dual.client.Helper;

import java.nio.ByteBuffer;

/** What the generated recorder shares: whose turn it is, the open batch, and the calls that need special care. Render thread only. */
public class TapBase {
	/** Codes below 100 are ours, the rest are generated. */
	static final int UNIFORM_AT = 1, BLOCK_AT = 2, SOURCE = 3, BUFFER_WRITE = 4, MULTI_DRAW = 5, TEX_1D = 6, TEX_2D = 7, TEX_3D = 8, TEX_SUB = 9, SAMPLERS = 10, WRITE = 11, FRAME = 12, FINISH = 13, MARK = 14, KEEP = 15, DISTANCES = 16;

	/** Calls are being recorded. Decided before the game makes its first one, so nothing is missed. */
	public static boolean on = (FabricLoader.getInstance().isModLoaded("iris") || FabricLoader.getInstance().isModLoaded("distanthorizons")) && Config.INSTANCE.enabled && Config.INSTANCE.getClash().isEmpty();
	/** Which cards do the drawing right now. Everything else always goes to both. */
	public static boolean main = true, helper = false;
	/** Something that later frames build on was just created in the middle of a frame. */
	public static boolean created;
	private static boolean live;
	private static int open;
	private static Thread thread;
	protected static Batch b = new Batch();
	public static long sent;

	protected static boolean rec() {
		if (!on) return false;
		Thread t = Thread.currentThread();
		if (thread == null) thread = t;
		if (thread != t) return false;
		mend(); whole = false; start = b.n;
		return true;
	}
	/** Where the call being recorded began, and whether it is complete. A call that failed halfway would garble everything after it. */
	private static int start;
	private static boolean whole = true;
	private static void mend() { if (!whole) { b.n = start; whole = true; } }
	protected static void all(int[] v) { if (v == null) { b.put(-1); return; } b.put(v.length); for (int x : v) b.put(x); }
	protected static void all(float[] v) { if (v == null) { b.put(-1); return; } b.put(v.length); for (float x : v) b.put(Float.floatToRawIntBits(x)); }
	protected static void end() {
		whole = true;
		if (open == 0 && live && (b.n > 30_000 || b.getBytes() > 2_000_000)) flush();
	}
	protected static void created(int matters) {
		if (matters == 0 || !world) return;
		// Both cards must take part in setting this up.
		created = true; main = true; helper = true;
	}
	protected static void split() { if (world) Between.bind(); }

	/** The world is being drawn. */
	public static boolean world;

	public static void start() {
		live = on && Helper.INSTANCE.start();
		if (!live) on = false;
	}
	public static void flush() {
		if (!live || b.n == 0 || open > 0) return;
		if (Helper.INSTANCE.getFailed()) { stop(); return; }
		sent += b.getBytes();
		Helper.INSTANCE.submit(b);
		b = Helper.INSTANCE.freeBatch();
	}
	/** Gives up on the second card for good. */
	public static void stop() {
		if (on) LoggerFactory.getLogger("dualrdna").error("Continuing on one card");
		on = false; live = false; main = true; helper = false;
	}

	protected static long copy(long from, long size) {
		long p = b.alloc(size); MemoryUtil.memCopy(from, p, size); return p;
	}
	protected static long copy(ByteBuffer x) { return copy(MemoryUtil.memAddress(x), x.remaining()); }
	protected static void text(CharSequence s) { b.objects.add(s.toString()); b.put(b.objects.size() - 1); }

	// Written through mapped memory, which no OpenGL call shows

	public static void write(int buffer, long offset, long data, long size) {
		if (size <= 0 || !rec()) return;
		b.put(WRITE); b.put(buffer); b.putLong(offset); b.putLong(size); b.putLong(copy(data, size)); end();
	}
	/** Room in the current batch that stays valid until {@link #closeShadow}. */
	public static long openShadow(long size) { open++; return b.alloc(size); }
	public static void closeShadow(int buffer, long offset, long size, long data) {
		open--;
		if (!on) return;
		mend();
		b.put(WRITE); b.put(buffer); b.putLong(offset); b.putLong(size); b.putLong(data); end();
	}
	/** Two triangles per four corners, as Sodium lists them for every chunk. */
	public static void quads(int buffer, int quads) {
		if (!rec()) return;
		long size = quads * 24L, p = b.alloc(size), q = p;
		for (int v = 0; v < quads * 4; v += 4, q += 24) {
			MemoryUtil.memPutInt(q, v); MemoryUtil.memPutInt(q + 4, v + 1); MemoryUtil.memPutInt(q + 8, v + 2);
			MemoryUtil.memPutInt(q + 12, v + 2); MemoryUtil.memPutInt(q + 16, v + 3); MemoryUtil.memPutInt(q + 20, v);
		}
		b.put(WRITE); b.put(buffer); b.putLong(0); b.putLong(size); b.putLong(p); end();
	}

	// Frames

	public static void frame() { if (on) { mend(); b.put(FRAME); end(); } }
	public static void finish(int texture, int w, int h, int outW, int outH, int slot, boolean compact) {
		mend(); b.put(FINISH); b.put(texture); b.put(w); b.put(h); b.put(outW); b.put(outH); b.put(slot); b.put(compact ? 1 : 0);
		flush();
	}
	/** Keeps a copy of a depth texture that is about to be cleared. */
	public static void keep(int texture, int w, int h, int format) {
		if (!on) return;
		mend(); b.put(KEEP); b.put(texture); b.put(w); b.put(h); b.put(format); end();
	}
	/** The next {@link #finish} sends distances along. */
	public static void distances(int depth, boolean kept, int horizon, float near, float far, float horizonNear, float horizonFar) {
		if (!on) return;
		mend(); b.put(DISTANCES); b.put(depth); b.put(kept ? 1 : 0); b.put(horizon);
		b.put(Float.floatToRawIntBits(near)); b.put(Float.floatToRawIntBits(far)); b.put(Float.floatToRawIntBits(horizonNear)); b.put(Float.floatToRawIntBits(horizonFar)); end();
	}
	/** The helper reports this number once it has worked through everything recorded so far. */
	public static void mark(int number) { if (on) { mend(); b.put(MARK); b.put(number); flush(); } }

	// Calls that need special care

	public static int glGetUniformLocation(int program, CharSequence name) {
		int at = GL46C.glGetUniformLocation(program, name);
		if (at >= 0 && rec()) { b.put(UNIFORM_AT); b.put(program); b.put(at); text(name); end(); }
		return at;
	}
	public static int glGetUniformBlockIndex(int program, CharSequence name) {
		int at = GL46C.glGetUniformBlockIndex(program, name);
		if (at >= 0 && rec()) { b.put(BLOCK_AT); b.put(program); b.put(at); text(name); end(); }
		return at;
	}
	public static String glGetActiveUniformBlockName(int program, int at) {
		String name = GL46C.glGetActiveUniformBlockName(program, at);
		if (rec()) { b.put(BLOCK_AT); b.put(program); b.put(at); text(name); end(); }
		return name;
	}
	public static void nglShaderSource(int shader, int count, long strings, long lengths) {
		GL46C.nglShaderSource(shader, count, strings, lengths);
		if (!rec()) return;
		StringBuilder s = new StringBuilder();
		for (int i = 0; i < count; i++) {
			long p = MemoryUtil.memGetAddress(strings + 8L * i);
			int n = lengths == 0 ? -1 : MemoryUtil.memGetInt(lengths + 4L * i);
			s.append(n < 0 ? MemoryUtil.memUTF8(p) : MemoryUtil.memUTF8(p, n));
		}
		b.put(SOURCE); b.put(shader); text(s); end();
	}
	public static void nglBufferSubData(int target, long offset, long size, long data) {
		GL46C.nglBufferSubData(target, offset, size, data);
		if (rec()) { b.put(BUFFER_WRITE); b.put(target); b.putLong(offset); b.putLong(size); b.putLong(copy(data, size)); end(); }
	}
	public static void nglMultiDrawElementsBaseVertex(int mode, long counts, int type, long offsets, int n, long bases) {
		if (main) GL46C.nglMultiDrawElementsBaseVertex(mode, counts, type, offsets, n, bases);
		if (helper && rec()) {
			b.put(MULTI_DRAW); b.put(mode); b.put(type); b.put(n);
			b.putLong(copy(counts, n * 4L)); b.putLong(copy(offsets, n * 8L)); b.putLong(copy(bases, n * 4L)); end();
		}
	}
	public static void glGenBuffers(int[] ids) { for (int i = 0; i < ids.length; i++) ids[i] = Tap.glGenBuffers(); }
	public static void glGenTextures(int[] ids) { for (int i = 0; i < ids.length; i++) ids[i] = Tap.glGenTextures(); }
	public static void glDeleteTextures(int[] ids) { for (int id : ids) Tap.glDeleteTextures(id); }
	public static void glBindSamplers(int first, int[] ids) {
		GL46C.glBindSamplers(first, ids);
		if (rec()) { b.put(SAMPLERS); b.put(first); b.put(ids.length); for (int x : ids) b.put(x); end(); }
	}

	// Pictures. The helper always gets tightly packed rows.

	private static int align = 4, rowLength, skipRows, skipPixels, imageHeight, skipImages;
	public static void glPixelStorei(int name, int v) {
		GL46C.glPixelStorei(name, v);
		switch (name) {
			case GL46C.GL_UNPACK_ALIGNMENT -> align = v;
			case GL46C.GL_UNPACK_ROW_LENGTH -> rowLength = v;
			case GL46C.GL_UNPACK_SKIP_ROWS -> skipRows = v;
			case GL46C.GL_UNPACK_SKIP_PIXELS -> skipPixels = v;
			case GL46C.GL_UNPACK_IMAGE_HEIGHT -> imageHeight = v;
			case GL46C.GL_UNPACK_SKIP_IMAGES -> skipImages = v;
			default -> { }
		}
	}
	private static int pixelBytes(int format, int type) {
		switch (type) {
			case GL46C.GL_UNSIGNED_BYTE_3_3_2, GL46C.GL_UNSIGNED_BYTE_2_3_3_REV: return 1;
			case GL46C.GL_UNSIGNED_SHORT_5_6_5, GL46C.GL_UNSIGNED_SHORT_5_6_5_REV, GL46C.GL_UNSIGNED_SHORT_4_4_4_4, GL46C.GL_UNSIGNED_SHORT_4_4_4_4_REV,
				 GL46C.GL_UNSIGNED_SHORT_5_5_5_1, GL46C.GL_UNSIGNED_SHORT_1_5_5_5_REV: return 2;
			case GL46C.GL_UNSIGNED_INT_8_8_8_8, GL46C.GL_UNSIGNED_INT_8_8_8_8_REV, GL46C.GL_UNSIGNED_INT_10_10_10_2, GL46C.GL_UNSIGNED_INT_2_10_10_10_REV,
				 GL46C.GL_UNSIGNED_INT_24_8, GL46C.GL_UNSIGNED_INT_10F_11F_11F_REV, GL46C.GL_UNSIGNED_INT_5_9_9_9_REV: return 4;
			case GL46C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV: return 8;
			default:
		}
		int size = switch (type) {
			case GL46C.GL_BYTE, GL46C.GL_UNSIGNED_BYTE -> 1;
			case GL46C.GL_SHORT, GL46C.GL_UNSIGNED_SHORT, GL46C.GL_HALF_FLOAT -> 2;
			default -> 4;
		};
		return size * switch (format) {
			case GL46C.GL_RG, GL46C.GL_RG_INTEGER -> 2;
			case GL46C.GL_RGB, GL46C.GL_BGR, GL46C.GL_RGB_INTEGER, GL46C.GL_BGR_INTEGER -> 3;
			case GL46C.GL_RGBA, GL46C.GL_BGRA, GL46C.GL_RGBA_INTEGER, GL46C.GL_BGRA_INTEGER -> 4;
			default -> 1;
		};
	}
	private static long pixels(long from, int w, int h, int d, int format, int type) {
		if (from == 0 || w <= 0 || h <= 0 || d <= 0) return 0;
		int bpp = pixelBytes(format, type);
		long row = (long) w * bpp, stride = (long) (rowLength > 0 ? rowLength : w) * bpp;
		stride = (stride + align - 1) / align * align;
		long image = stride * (imageHeight > 0 ? imageHeight : h);
		long to = b.alloc(row * h * d), q = to;
		for (int z = 0; z < d; z++) for (int y = 0; y < h; y++, q += row)
			MemoryUtil.memCopy(from + (z + skipImages) * image + (y + skipRows) * stride + (long) skipPixels * bpp, q, row);
		return to;
	}
	public static void glTexImage1D(int target, int level, int internal, int w, int border, int format, int type, ByteBuffer data) {
		GL46C.glTexImage1D(target, level, internal, w, border, format, type, data);
		if (rec()) { long p = pixels(MemoryUtil.memAddressSafe(data), w, 1, 1, format, type); b.put(TEX_1D); b.put(target); b.put(level); b.put(internal); b.put(w); b.put(format); b.put(type); b.putLong(p); end(); }
	}
	public static void glTexImage2D(int target, int level, int internal, int w, int h, int border, int format, int type, ByteBuffer data) {
		GL46C.glTexImage2D(target, level, internal, w, h, border, format, type, data);
		if (rec()) { long p = pixels(MemoryUtil.memAddressSafe(data), w, h, 1, format, type); b.put(TEX_2D); b.put(target); b.put(level); b.put(internal); b.put(w); b.put(h); b.put(format); b.put(type); b.putLong(p); end(); }
	}
	public static void glTexImage3D(int target, int level, int internal, int w, int h, int d, int border, int format, int type, ByteBuffer data) {
		GL46C.glTexImage3D(target, level, internal, w, h, d, border, format, type, data);
		if (rec()) { long p = pixels(MemoryUtil.memAddressSafe(data), w, h, d, format, type); b.put(TEX_3D); b.put(target); b.put(level); b.put(internal); b.put(w); b.put(h); b.put(d); b.put(format); b.put(type); b.putLong(p); end(); }
	}
	public static void glTexSubImage2D(int target, int level, int x, int y, int w, int h, int format, int type, long data) {
		GL46C.glTexSubImage2D(target, level, x, y, w, h, format, type, data);
		sub(target, level, x, y, w, h, format, type, data);
	}
	public static void glTexSubImage2D(int target, int level, int x, int y, int w, int h, int format, int type, ByteBuffer data) {
		GL46C.glTexSubImage2D(target, level, x, y, w, h, format, type, data);
		sub(target, level, x, y, w, h, format, type, MemoryUtil.memAddress(data));
	}
	private static void sub(int target, int level, int x, int y, int w, int h, int format, int type, long data) {
		if (data == 0 || w <= 0 || h <= 0 || !rec()) return;
		long p = pixels(data, w, h, 1, format, type);
		b.put(TEX_SUB); b.put(target); b.put(level); b.put(x); b.put(y); b.put(w); b.put(h); b.put(format); b.put(type); b.putLong(p); end();
	}
}
