package rdna.dual.client

import com.mojang.brigadier.arguments.FloatArgumentType.floatArg
import com.mojang.brigadier.arguments.FloatArgumentType.getFloat
import com.mojang.brigadier.arguments.IntegerArgumentType.getInteger
import com.mojang.brigadier.arguments.IntegerArgumentType.integer
import com.mojang.brigadier.context.CommandContext
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW
import rdna.dual.client.tap.TapBase

object DualRDNAClient : ClientModInitializer {
	override fun onInitializeClient() {
		if (Config.bench) Bench.install()
		Recorder.install()
		var open = false
		KeyBindingHelper.registerKeyBinding(settingsKey)
		val key = KeyBindingHelper.registerKeyBinding(KeyMapping("key.dualrdna.toggle", GLFW.GLFW_KEY_F8, KeyMapping.Category.MISC))
		ClientTickEvents.END_CLIENT_TICK.register { mc ->
			if (mc.player != null) rdna.dual.client.menu.Meter.tick()
			if (report > 0 && mc.player != null && --report == 0) mc.player?.displayClientMessage(Component.literal(running()), false)
			while (settingsKey.consumeClick()) if (mc.screen == null) open = true
			if (open) { open = false; mc.setScreen(CardScreen()) }
			while (key.consumeClick()) {
				// Off and back to whatever was chosen before.
				if (Config.paused) Config.paused = false
				else if (Config.cards != 1 || Config.perCard && Config.helperGen) Config.paused = true
				else Config.cards = 0
				Config.save(); Workload.changed()
				mc.player?.displayClientMessage(Component.literal("DualRDNA: " + if (Config.paused) "second card off" else arrayOf("second card automatic", "second card only generates", "second card on")[Config.cards]), true)
			}
		}
		ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
			dispatcher.register(literal("dualrdna").executes { status(it) }
				.then(literal("settings").executes { open = true; 1 })
				.then(literal("percard")
					.then(literal("on").executes { set(it) { Config.experimental = true } })
					.then(literal("off").executes { set(it) { Config.experimental = false } })
					.then(literal("quality").also { l -> Fsr.names.drop(1).forEachIndexed { i,n ->
						l.then(literal(n).executes { set(it) { Config.quality = i+1 } })
					} })
					.also { root -> listOf("main","helper").forEachIndexed { i,name ->
						root.then(literal(name)
							.then(literal("fsr").then(argument("version",integer(0,4)).executes { c -> set(c) {
								Config.experimental=true; if (i==0) Config.primary=getInteger(c,"version") else Config.secondary=getInteger(c,"version")
							} }))
							.then(literal("framegen").also { l -> listOf("off","on").forEach { option ->
								l.then(literal(option).executes { set(it) {
									Config.experimental=true; if (i==0) Config.mainGen=option=="on" else Config.helperGen=option=="on"
								} })
							} }))
					} })
				.then(literal("record").executes { c ->
					val what = "${java.time.LocalTime.now().toString().take(8).replace(':', '-')}-${if (Config.helperDraws) "two" else "one"}"
					Recorder.done = { f -> net.minecraft.client.Minecraft.getInstance().player?.displayClientMessage(Component.literal("DualRDNA: recording saved as ${f.name}"), false) }
					Recorder.start(what, 20.0)
					c.source.sendFeedback(Component.literal("DualRDNA: recording frames for 20 seconds, move and look around")); 1 })
				.then(literal("share")
                    .then(literal("auto").executes { set(it) { Config.manual = false } })
                    .then(argument("percent", integer(0,60)).executes { c -> set(c) {
                        Config.manual = true; Config.allocation = getInteger(c,"percent")
                    } }))
                .then(literal("cards")
					.then(literal("auto").executes { set(it) { Config.cards = 0; Config.paused = false } })
					.then(literal("one").executes { set(it) { Config.cards = 1; Config.paused = false } })
					.then(literal("two").executes { set(it) { Config.cards = 2; Config.paused = false } }))
				.then(literal("scale").then(argument("times", floatArg(0.5f, 4f)).executes { c -> set(c) { Config.scale = getFloat(c, "times") } }))
				.then(literal("fsr").also { l -> Fsr.names.forEachIndexed { i, n -> l.then(literal(n).executes { set(it) { Config.fsr = i } }) } })
				.then(literal("framegen")
					.then(literal("on").executes { set(it) { Config.framegen = true } })
					.then(literal("off").executes { set(it) { Config.framegen = false } }))
				.then(literal("sharpness").then(argument("amount", floatArg(0f, 1f)).executes { c -> set(c) { Config.sharpness = getFloat(c, "amount") } }))
				.then(literal("delay").then(argument("frames", integer(0, 6)).executes { c -> set(c) { Config.tuneDelay = false; Config.delay = getInteger(c, "frames") } }))
				.then(literal("pixels")
					.then(literal("compact").executes { set(it) { Config.compact = true } })
					.then(literal("exact").executes { set(it) { Config.compact = false } })))
		}
	}

	val settingsKey: KeyMapping = KeyMapping("key.dualrdna.settings", GLFW.GLFW_KEY_F7, KeyMapping.Category.MISC)

	/** Ticks until the game says what the cards really do after a change, once they have had time to start. */
	private var report = 0
	fun reportSoon() { report = 60 }
	/** What each card is doing now, which may differ from what was asked for. */
	fun running(): String {
		if (!TapBase.on) return "DualRDNA: not active. Per-card settings need Iris or Distant Horizons and a working second card."
		if (!Config.perCard) return "DualRDNA: cards ${arrayOf("automatic", "one", "two")[Config.cards]}, ${if (Config.fsr > 0) "FSR 1" else "FSR off"}${if (Config.framegen) ", frame gen" else ""}."
		fun card(name: String, version: Int, scale: CardScale, gen: String?) = "$name: " +
			(if (version == 0) "FSR off" else if (!scale.works(version)) "FSR $version failed (${scale.status})" else "FSR ${scale.status.removePrefix("FSR ")}") + (gen?.let { ", frame gen $it" } ?: "")
		val main = card("Main", Config.primary, LevelFrame.primaryScale, if (!Config.mainGen) null else if (FrameGen.mainDelivering) FrameGen.mainProvider else "starting or unavailable")
		val making = if (!Config.remote) null else Remote.failure ?: if (Remote.ready) Remote.status else "starting"
		val helper = if (Config.paused) "Helper: off (F8)" else if (!LevelFrame.sharing) (if (making == null) "Helper: not in use" else "Helper: only frame gen $making") else card("Helper", Config.secondary, LevelFrame.helperScale, making)
		return "DualRDNA: $main. $helper."
	}

	private fun set(c: CommandContext<FabricClientCommandSource>, change: () -> Unit): Int { change(); Config.save(); Workload.changed()
        c.source.sendFeedback(Component.literal("DualRDNA settings saved. Measuring new frames..."))
        reportSoon()
        return 1 }

	private fun status(c: CommandContext<FabricClientCommandSource>): Int {
		val cards = arrayOf("auto", "one", "two")[Config.cards]
		val lines = arrayListOf("Cards: $cards, scale: ${Config.scale}, delay: ${Config.delay}, pixels: ${if (Config.compact) "compact" else "exact"}")
		if (Config.experimental) {
			lines += "Experimental per-card ${Fsr.names[Config.quality]}. Alternating images may flicker."
			if (!TapBase.on) lines += "Inactive. Requires Iris or DH and a working helper."
			lines += "Main FSR ${Config.primary}, FG ${Config.mainGen}. Helper FSR ${Config.secondary}, FG ${Config.helperGen}."
			if (Config.perCard) lines += "Last upscalers: ${LevelFrame.primaryScale.status} / ${LevelFrame.helperScale.status}"
			Remote.failure?.let { lines += "Helper FG unavailable: $it" }
		}
		if (!Config.perCard) lines += when {
			Config.fsr == 0 -> "FSR: off"
			Fsr1.instead && Config.clash.isEmpty() -> "FSR 1: ${Fsr.names[Config.fsr]}, sharpness ${Config.sharpness}, %.1f ms. Scale is ignored. FSR 4.1 does not work with Iris or Distant Horizons.".format(Fsr1.lastMs)
			Fsr.problem != null -> "FSR unavailable: ${Fsr.problem}"
			else -> "FSR ${Fsr.provider}: ${Fsr.names[Config.fsr]}, sharpness ${Config.sharpness}, %.1f ms. Scale is ignored.".format(Fsr.lastMs)
		}
		if (if (Config.perCard) Config.mainGen || Config.remote else Config.framegen) lines += when {
			!TapBase.on -> "Frame generation needs Iris or Distant Horizons, and the second card found."
			FrameGen.problem != null -> "Frame generation unavailable: ${FrameGen.problem}"
			else -> "Frame generation ${FrameGen.provider}: on, %.1f ms".format(FrameGen.lastMs)
		}
		if (!Mirror.live && !TapBase.on) lines += "Second card ${Helper.reason}."
		else {
			lines += "Main ${Helper.mainName}: %.1f ms".format(LevelFrame.timer.lastMs)
			lines += if (LevelFrame.sharing) "Helper ${Helper.name}: %.1f ms targeting %d%% of the ${if (TapBase.on) "frames" else "picture"}, copy %.1f ms".format(Helper.drawMs, (LevelFrame.share * 100).toInt(), Helper.downloadMs + Helper.uploadMs)
			else "Helper ${Helper.name}: ready, not in use"
		}
		if (TapBase.on) {
            lines += "Requested helper: " + when {
                !Config.nativeTurns -> "native controls suspended"
                Config.manual -> "${Config.allocation}%"
                else -> "adaptive"
            }
            lines += "Schedule: ${Auto.reason}. Queue ${if (LevelFrame.sharing) Config.queue else 0}."
            lines += Workload.summary()
            if (Workload.ready) lines += "Helper assigned ${Workload.assigned}%, delivered ${Workload.delivered}%"
        }
        if (!TapBase.on || Workload.ready) lines += "On screen: %.0f frames a second, %.0f real and %.0f generated".format(Rates.total, Rates.real, Rates.generated)
		lines.forEach { c.source.sendFeedback(Component.literal(it)) }
		return 1
	}
}
