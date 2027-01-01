package rdna.dual.client

/** Pictures handed to the screen in the last full second, real and generated. Only the game's thread shows pictures, so nothing here is locked. */
object Rates {
	private var since = 0L
	private var pictures = 0; private var made = 0
	/** Pictures a second, all of them. */
	var total = 0f; private set
	var generated = 0f; private set
	val real get() = total - generated

	/** A generated picture is about to be shown. [shown] still counts it as a picture. */
	fun generated() { made++ }
	fun shown() {
		pictures++
		val now = System.nanoTime()
		val passed = now - since
		if (passed < 1_000_000_000L) return
		// After a pause, such as loading a world, the old count says nothing.
		if (since != 0L && passed < 5_000_000_000L) { total = pictures * 1e9f / passed; generated = made * 1e9f / passed }
		since = now; pictures = 0; made = 0
	}
}
