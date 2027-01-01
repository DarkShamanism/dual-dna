package rdna.dual.client.mixin.sodium;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.textures.GpuSampler;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBuffer;
import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import net.caffeinemc.mods.sodium.client.gl.device.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gl.tessellation.GlTessellation;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex;
import net.caffeinemc.mods.sodium.client.render.chunk.SharedQuadIndexBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderInterface;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import rdna.dual.client.Cull;
import rdna.dual.client.RawMirror;
import rdna.dual.client.sodium.SectionTags;

/** Gives each card only the chunk sections that reach its columns. */
@Mixin(value = DefaultChunkRenderer.class, remap = false)
public class DefaultChunkRendererMixin {
	private static final String SELF = "Lnet/caffeinemc/mods/sodium/client/render/chunk/DefaultChunkRenderer;";
	private static final String BATCH = "Lnet/caffeinemc/mods/sodium/client/gl/device/MultiDrawBatch;";

	@Shadow @Final private SharedQuadIndexBuffer sharedIndexBuffer;

	@Unique private static int dualrdna$section;
	@Unique private static MultiDrawBatch dualrdna$mine;
	@Unique private static final byte[] dualrdna$cards = new byte[256];
	@Unique private RenderRegion dualrdna$region;
	@Unique private int dualrdna$who;

	// Remember which section every draw came from; Sodium keeps the finished list between frames.

	@WrapOperation(method = "fillCommandBuffer", at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/data/SectionRenderDataStorage;getDataPointer(I)J"))
	private static long dualrdna$note(SectionRenderDataStorage storage, int section, Operation<Long> original) {
		dualrdna$section = section;
		return original.call(storage, section);
	}

	@WrapOperation(method = "fillCommandBuffer", at = {
		@At(value = "INVOKE", target = SELF + "addLocalIndexedDrawCommands(" + BATCH + "JI)V"),
		@At(value = "INVOKE", target = SELF + "addSharedIndexedDrawCommands(" + BATCH + "JI)V")})
	private static void dualrdna$tag(MultiDrawBatch batch, long mesh, int mask, Operation<Void> original) {
		int from = batch.size;
		original.call(batch, mesh, mask);
		byte[] tags = ((SectionTags) (Object) batch).dualrdna$sections();
		for (int i = from; i < batch.size; i++) tags[i] = (byte) dualrdna$section;
	}

	@WrapOperation(method = "render", at = @At(value = "INVOKE", target = SELF + "setModelMatrixUniforms(Lnet/caffeinemc/mods/sodium/client/render/chunk/shader/ChunkShaderInterface;Lnet/caffeinemc/mods/sodium/client/render/chunk/region/RenderRegion;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;Lnet/caffeinemc/mods/sodium/client/gl/buffer/GlBuffer;)V"))
	private void dualrdna$region(ChunkShaderInterface shader, RenderRegion region, CameraTransform camera, GlBuffer data, Operation<Void> original) {
		dualrdna$region = region;
		if (!RawMirror.active()) { original.call(shader, region, camera, data); return; }
		dualrdna$who = Cull.box(region.getOriginX(), region.getOriginY(), region.getOriginZ(), 128, 64, 128);
		RawMirror.region(data.handle(), region.getOriginX() - camera.intX - camera.fracX, region.getOriginY() - camera.intY - camera.fracY,
			region.getOriginZ() - camera.intZ - camera.fracZ, Math.toIntExact(System.currentTimeMillis() - region.getCreationTime()));
		if ((dualrdna$who & Cull.MAIN) != 0) original.call(shader, region, camera, data);
	}

	@WrapOperation(method = "render", at = @At(value = "INVOKE", target = SELF + "executeDrawBatch(Lnet/caffeinemc/mods/sodium/client/gl/device/CommandList;Lnet/caffeinemc/mods/sodium/client/gl/tessellation/GlTessellation;" + BATCH + ")V"))
	private void dualrdna$draw(CommandList commands, GlTessellation tessellation, MultiDrawBatch batch, Operation<Void> original,
			ChunkRenderMatrices matrices, CommandList commandList, ChunkRenderListIterable lists, TerrainRenderPass pass, CameraTransform camera,
			FogParameters fog, boolean indexed, GpuSampler sampler) {
		if (!RawMirror.active()) { original.call(commands, tessellation, batch); return; }
		RenderRegion region = dualrdna$region;
		int vertices = region.getResources().getGeometryBuffer().handle();
		int indices = (pass.isTranslucent() && indexed ? region.getResources().getIndexBuffer() : sharedIndexBuffer.getBufferObject()).handle();
		int n = batch.size;
		if (!Cull.active || dualrdna$who != Cull.BOTH) {
			if ((dualrdna$who & Cull.HELPER) != 0) RawMirror.draw(vertices, indices, batch.pElementCount, batch.pBaseVertex, batch.pElementPointer, n);
			if ((dualrdna$who & Cull.MAIN) != 0) original.call(commands, tessellation, batch);
			return;
		}
		// The border between the cards crosses this region: hand out its sections one by one.
		byte[] tags = ((SectionTags) (Object) batch).dualrdna$sections();
		MultiDrawBatch mine = dualrdna$mine;
		if (mine == null || ((SectionTags) (Object) mine).dualrdna$sections().length < n) {
			if (mine != null) mine.delete();
			dualrdna$mine = mine = new MultiDrawBatch(Math.max(n, 2048));
		}
		java.util.Arrays.fill(dualrdna$cards, (byte) 0);
		int m = 0;
		RawMirror.open(vertices, indices, n);
		for (int i = 0; i < n; i++) {
			int s = tags[i] & 255;
			int cards = dualrdna$cards[s];
			if (cards == 0) {
				cards = Cull.section(region.getOriginX() + (LocalSectionIndex.unpackX(s) << 4), region.getOriginY() + (LocalSectionIndex.unpackY(s) << 4), region.getOriginZ() + (LocalSectionIndex.unpackZ(s) << 4));
				dualrdna$cards[s] = (byte) cards;
			}
			int count = MemoryUtil.memGetInt(batch.pElementCount + i * 4L), base = MemoryUtil.memGetInt(batch.pBaseVertex + i * 4L);
			long offset = MemoryUtil.memGetAddress(batch.pElementPointer + i * 8L);
			if ((cards & Cull.HELPER) != 0) RawMirror.add(count, base, offset);
			if ((cards & Cull.MAIN) != 0) {
				MemoryUtil.memPutInt(mine.pElementCount + m * 4L, count);
				MemoryUtil.memPutInt(mine.pBaseVertex + m * 4L, base);
				MemoryUtil.memPutAddress(mine.pElementPointer + m * 8L, offset);
				m++;
			}
		}
		RawMirror.close();
		mine.size = m;
		if (m > 0) original.call(commands, tessellation, mine);
	}
}
