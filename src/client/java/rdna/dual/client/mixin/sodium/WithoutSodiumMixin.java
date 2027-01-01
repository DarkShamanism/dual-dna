package rdna.dual.client.mixin.sodium;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.function.BiConsumer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import rdna.dual.client.Cull;

/** Minecraft's own chunk drawing. Sodium replaces the method, so this applies only without it. */
@Mixin(LevelRenderer.class)
public class WithoutSodiumMixin {
	@SuppressWarnings({"unchecked", "rawtypes"})
	@WrapOperation(method = "prepareChunkRenders", at = @At(value = "NEW", target = "com/mojang/blaze3d/systems/RenderPass$Draw"))
	private RenderPass.Draw dualrdna$tag(int slot, GpuBuffer vertices, GpuBuffer indices, VertexFormat.IndexType type, int first, int count, BiConsumer upload,
			Operation<RenderPass.Draw> original, @Local BlockPos origin) {
		if (Cull.active) upload = new Cull.Tagged(Cull.section(origin.getX(), origin.getY(), origin.getZ()), upload);
		return original.call(slot, vertices, indices, type, first, count, upload);
	}
}
