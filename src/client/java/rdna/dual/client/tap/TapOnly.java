package rdna.dual.client.tap;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** With Iris or Distant Horizons installed, points the OpenGL calls of the classes TapMixin names at Tap. */
public class TapOnly implements IMixinConfigPlugin {
	private static final String TAP = "rdna/dual/client/tap/Tap";
	private final boolean iris = FabricLoader.getInstance().isModLoaded("iris"), horizons = FabricLoader.getInstance().isModLoaded("distanthorizons");
	@Override public boolean shouldApplyMixin(String target, String mixin) {
		if (target.startsWith("net.irisshaders.")) return iris;
		if (target.startsWith("com.seibel.")) return horizons;
		if (target.startsWith("net.caffeinemc.") && !FabricLoader.getInstance().isModLoaded("sodium")) return false;
		return iris || horizons;
	}
	@Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {
		if (!mixin.endsWith("TapMixin")) return;
		for (MethodNode m : node.methods) for (AbstractInsnNode i : m.instructions) {
			if (i instanceof MethodInsnNode c && ours(c.owner, c.name + c.desc)) c.owner = TAP;
			else if (i instanceof InvokeDynamicInsnNode d) for (int k = 0; k < d.bsmArgs.length; k++)
				if (d.bsmArgs[k] instanceof Handle h && ours(h.getOwner(), h.getName() + h.getDesc())) d.bsmArgs[k] = new Handle(h.getTag(), TAP, h.getName(), h.getDesc(), false);
		}
	}
	private static boolean ours(String owner, String method) { return owner.startsWith("org/lwjgl/opengl/") && TapNames.METHODS.contains(method); }
	@Override public void onLoad(String pkg) { }
	@Override public String getRefMapperConfig() { return null; }
	@Override public void acceptTargets(Set<String> mine, Set<String> others) { }
	@Override public List<String> getMixins() { return null; }
	@Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) { }
}
