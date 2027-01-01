package rdna.dual.client.tap;

/**
 * Whose turn it is to draw. Shader packs build on their previous frame, and with the cards taking turns
 * the previous frame a card has is its own, so "previous" values are kept once per card.
 */
public final class Turn {
	/** 0 main card, 1 helper. */
	public static int card;
	/** Both cards draw this frame, so both remember it. */
	public static boolean both;
	private static final int[] frames = new int[2];
	private static final long[] started = new long[2];
	private static float seconds;
	private static long now;

	public static void begin(int card, boolean both) {
		Turn.card = card; Turn.both = both;
		now = System.nanoTime();
		seconds = started[card] == 0 ? 0 : (float) Math.min((now - started[card]) / 1e9, 1);
		for (int i = 0; i < 2; i++) if (i == card || both) { frames[i] = (frames[i] + 1) % 720720; started[i] = now; }
	}
	/** Frames this card has drawn. Shader packs alternate on this. */
	public static int frame() { return frames[card]; }
	/** Seconds since this card's last frame. */
	public static float seconds() { return seconds; }
}
