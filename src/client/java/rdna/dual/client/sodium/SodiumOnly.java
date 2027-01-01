package rdna.dual.client.sodium;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** Applies the Sodium hooks only when Sodium is installed. */
public class SodiumOnly implements IMixinConfigPlugin {
	private final boolean present = FabricLoader.getInstance().isModLoaded("sodium");
	@Override public boolean shouldApplyMixin(String target, String mixin) { return present != mixin.endsWith("WithoutSodiumMixin"); }
	@Override public void onLoad(String pkg) { }
	@Override public String getRefMapperConfig() { return null; }
	@Override public void acceptTargets(Set<String> mine, Set<String> others) { }
	@Override public List<String> getMixins() { return null; }
	@Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) { }
	@Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) { }
}
