package com.babbaj.pathfinder;

import dev.babbaj.pathfinder.NetherPathfinder;
import dev.babbaj.pathfinder.Octree;
import dev.babbaj.pathfinder.PathSegment;
import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.PalettedContainer;
import net.minecraft.world.chunk.WorldChunk;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Owns a native pathfinder context for one world + seed.
 * <p>
 * The native context does no synchronization of its own, so every native call (chunk packing, pathfinding, culling)
 * runs on a single worker thread. Public methods must be called from the client thread.
 */
public final class PathfinderContext {
    // the 1.12.2 nether generator is 128 blocks tall, and the pathfinder stays below this
    public static final int NETHER_HEIGHT = 128;
    // nether-pathfinder stores nether chunks as 256 blocks tall (same as the 1.21 nether)
    private static final int CHUNK_HEIGHT = 256;
    private static final int SECTIONS = CHUNK_HEIGHT / 16;

    public final long seed;
    public final ClientWorld world;
    private final long context;
    private final ExecutorService executor;
    private boolean closed;

    public PathfinderContext(long seed, ClientWorld world) {
        this.seed = seed;
        this.world = world;
        this.context = NetherPathfinder.newContext(seed, null, NetherPathfinder.DIMENSION_NETHER, NETHER_HEIGHT, true);
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "nether-pathfinder");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Copies the chunk's blocks on the calling thread and writes them into the native cache in the background,
     * replacing any generated terrain for that chunk.
     */
    @SuppressWarnings("unchecked")
    public void packChunk(WorldChunk chunk) {
        if (this.closed) return;
        final ChunkPos pos = chunk.getPos();
        final ChunkSection[] sections = chunk.getSectionArray();
        final int bottom = chunk.getBottomSectionCoord();
        // copying the palette is cheap and makes it safe to read off thread
        final PalettedContainer<BlockState>[] copies = new PalettedContainer[SECTIONS];
        for (int i = 0; i < SECTIONS; i++) {
            final int idx = i - bottom;
            if (idx >= 0 && idx < sections.length && !sections[idx].isEmpty()) {
                copies[i] = sections[idx].getBlockStateContainer().copy();
            }
        }

        this.executor.execute(() -> {
            // the allocated chunk isn't necessarily zeroed so every block has to be written
            final long ptr = NetherPathfinder.allocateAndInsertChunk(this.context, pos.x, pos.z);
            for (int i = 0; i < SECTIONS; i++) {
                final PalettedContainer<BlockState> section = copies[i];
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            final boolean solid = section != null && !section.get(x, y, z).isAir();
                            Octree.setBlock(ptr, x, (i << 4) | y, z, solid);
                        }
                    }
                }
            }
        });
    }

    public void packChunkIfLoaded(int chunkX, int chunkZ) {
        final WorldChunk chunk = this.world.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
        if (chunk != null) {
            packChunk(chunk);
        }
    }

    public void packLoadedChunksAround(ChunkPos center, int radius) {
        for (int x = center.x - radius; x <= center.x + radius; x++) {
            for (int z = center.z - radius; z <= center.z + radius; z++) {
                packChunkIfLoaded(x, z);
            }
        }
    }

    /**
     * Computes one path segment (at most ~0.5s of searching unless no progress can be made).
     * Completes with null if no path could be found.
     */
    public CompletableFuture<PathSegment> pathFindSegment(BlockPos start, BlockPos end, boolean refine) {
        if (this.closed) return CompletableFuture.failedFuture(new IllegalStateException("context closed"));
        return CompletableFuture.supplyAsync(() ->
            // airIfFake=false: generate terrain from the seed for chunks we haven't seen
            // fakeChunkCost=1: don't prefer real chunks over generated ones
            NetherPathfinder.pathFind(this.context,
                start.getX(), start.getY(), start.getZ(),
                end.getX(), end.getY(), end.getZ(),
                true, refine, 10000, false, 1.0),
            this.executor);
    }

    /** Frees cached chunks (real and generated) further than maxDistanceBlocks from the given chunk. */
    public void cullFarChunks(ChunkPos center, int maxDistanceBlocks) {
        if (this.closed) return;
        this.executor.execute(() -> NetherPathfinder.cullFarChunks(this.context, center.x, center.z, maxDistanceBlocks));
    }

    public void close() {
        if (this.closed) return;
        this.closed = true;
        // runs after any task that is still queued
        this.executor.execute(() -> NetherPathfinder.freeContext(this.context));
        this.executor.shutdown();
    }
}
