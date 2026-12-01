package com.babbaj.pathfinder;

import dev.babbaj.pathfinder.PathSegment;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.babbaj.pathfinder.ExamplePathfinderControl.sendMessage;

/**
 * Holds the current path and keeps it valid against the real world: the loaded chunks are fed to the pathfinder,
 * and when the part of the path that runs through loaded chunks is obstructed it is recalculated from the player's
 * position, either back onto the old path or all the way to the goal.
 * <p>
 * Everything here runs on the client thread.
 */
public final class PathManager {
    private static final int CHECK_INTERVAL_TICKS = 4;
    private static final int CULL_INTERVAL_TICKS = 20 * 30;
    private static final int CULL_DISTANCE_BLOCKS = 2048;
    // a new blockage this close to the one we just rerouted around counts as the same one
    private static final int SAME_BLOCKAGE_DISTANCE_SQ = 3 * 3;

    private final MinecraftClient mc = MinecraftClient.getInstance();

    private PathfinderContext context;

    private final List<BlockPos> path = new ArrayList<>();
    private BlockPos start;
    private BlockPos goal;
    private long seed;
    private boolean refine;
    private boolean active; // computing and/or rerouting this path
    private boolean complete; // the path reaches the goal
    private int playerNear; // index of the path segment the player is closest to

    private Job mainJob; // computes the path towards the goal, appending to it
    private boolean awaitingReplacement; // mainJob is recomputing from scratch, its first segment replaces the path
    private Job rerouteJob; // recomputes the start of the path up to a point further along it

    private final Set<BlockPos> ignoredBlockages = new HashSet<>();
    private BlockPos lastRerouteBlockage;

    private final BlockPos.Mutable lookupPos = new BlockPos.Mutable();
    // same line of sight test as the pathfinder, but against the blocks the client actually has
    private final Raytracer raytracer = new Raytracer(this::isSolidInWorld);

    private PathRenderer renderer;
    private boolean renderDirty;
    private int ticks;

    private static final class Job {
        final AtomicBoolean cancelled = new AtomicBoolean();
        final long startTime = System.currentTimeMillis();

        void cancel() {
            this.cancelled.set(true);
        }

        double seconds() {
            return (System.currentTimeMillis() - this.startTime) / 1000.0;
        }
    }

    private interface SegmentListener {
        void segment(List<BlockPos> points, boolean finished);

        void failed(BlockPos from, BlockPos to);
    }

    public boolean isComputing() {
        return this.mainJob != null || this.rerouteJob != null;
    }

    public void start(long seed, BlockPos start, BlockPos goal, boolean refine) {
        reset();
        this.seed = seed;
        this.start = start;
        this.goal = goal;
        this.refine = refine;
        this.active = true;
        ensureContext();
        startMainJob(start, false);
    }

    /** Stops computing and rerouting, but keeps the path. */
    public boolean cancel() {
        final boolean wasActive = this.active;
        cancelJobs();
        this.active = false;
        return wasActive;
    }

    public void reset() {
        cancelJobs();
        this.active = false;
        this.complete = false;
        this.path.clear();
        this.playerNear = 0;
        this.goal = null;
        this.ignoredBlockages.clear();
        this.lastRerouteBlockage = null;
        this.renderDirty = true;
    }

    private void cancelJobs() {
        if (this.mainJob != null) this.mainJob.cancel();
        if (this.rerouteJob != null) this.rerouteJob.cancel();
        this.mainJob = null;
        this.rerouteJob = null;
        this.awaitingReplacement = false;
    }

    private static boolean isNether(World world) {
        return world != null && world.getRegistryKey() == World.NETHER;
    }

    // the world whose chunks get fed to the pathfinder, null when we aren't in the nether
    private ClientWorld chunkSourceWorld() {
        return isNether(this.mc.world) ? this.mc.world : null;
    }

    private void ensureContext() {
        final ClientWorld world = chunkSourceWorld();
        if (this.context != null && (this.context.world != world || this.context.seed != this.seed)) {
            closeContext();
        }
        if (this.context == null) {
            this.context = new PathfinderContext(this.seed, world);
            if (world != null && this.mc.player != null) {
                this.context.packLoadedChunksAround(this.mc.player.getChunkPos(), this.mc.options.getClampedViewDistance() + 2);
            }
        }
    }

    private void closeContext() {
        if (this.context != null) {
            this.context.close();
            this.context = null;
        }
    }

    public void onChunkLoad(ClientWorld world, WorldChunk chunk) {
        if (this.context != null && this.context.world == world) {
            this.context.packChunk(chunk);
        }
    }

    // nether-pathfinder packs positions the way 1.12.2 BlockPos.toLong did (x:26 | y:12 | z:26),
    // which is not the same layout as modern BlockPos.asLong (x:26 | z:26 | y:12)
    private static final int NUM_XZ_BITS = 26;
    private static final int NUM_Y_BITS = 64 - 2 * NUM_XZ_BITS;
    private static final int Y_SHIFT = NUM_XZ_BITS;
    private static final int X_SHIFT = Y_SHIFT + NUM_Y_BITS;

    static BlockPos unpackBlockPos(long packed) {
        final int x = (int) (packed << (64 - X_SHIFT - NUM_XZ_BITS) >> (64 - NUM_XZ_BITS));
        final int y = (int) (packed << (64 - Y_SHIFT - NUM_Y_BITS) >> (64 - NUM_Y_BITS));
        final int z = (int) (packed << (64 - NUM_XZ_BITS) >> (64 - NUM_XZ_BITS));
        return new BlockPos(x, y, z);
    }

    // the pathfinder kills the process if asked to start outside of the world it generates
    private static BlockPos clampY(BlockPos pos) {
        return new BlockPos(pos.getX(), MathHelper.clamp(pos.getY(), 1, PathfinderContext.NETHER_HEIGHT - 2), pos.getZ());
    }

    private BlockPos playerFeet() {
        return clampY(this.mc.player.getBlockPos());
    }

    /** Runs the pathfinder segment by segment until it reaches {@code to}, the job is cancelled or it fails. */
    private void runSegments(PathfinderContext ctx, Job job, BlockPos from, BlockPos to, SegmentListener listener) {
        ctx.pathFindSegment(from, to, this.refine).whenComplete((segment, ex) -> this.mc.execute(() -> {
            if (job.cancelled.get()) return;
            if (ex != null) {
                ex.printStackTrace();
                listener.failed(from, to);
                return;
            }
            if (segment == null || segment.packed.length == 0) {
                listener.failed(from, to);
                return;
            }
            final List<BlockPos> points = decode(segment);
            listener.segment(points, segment.finished);
            if (!segment.finished && !job.cancelled.get()) {
                runSegments(ctx, job, points.get(points.size() - 1), to, listener);
            }
        }));
    }

    private static List<BlockPos> decode(PathSegment segment) {
        final List<BlockPos> points = new ArrayList<>(segment.packed.length);
        for (long packed : segment.packed) {
            points.add(unpackBlockPos(packed));
        }
        return points;
    }

    private void append(List<BlockPos> points) {
        for (BlockPos p : points) {
            if (this.path.isEmpty() || !this.path.get(this.path.size() - 1).equals(p)) {
                this.path.add(p);
            }
        }
        this.renderDirty = true;
    }

    private static String fmt(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    /**
     * @param replace keep showing the current path until the first segment arrives, then replace it
     */
    private void startMainJob(BlockPos from, boolean replace) {
        final Job job = new Job();
        this.mainJob = job;
        this.awaitingReplacement = replace;
        if (replace) this.complete = false;

        runSegments(this.context, job, from, this.goal, new SegmentListener() {
            @Override
            public void segment(List<BlockPos> points, boolean finished) {
                if (awaitingReplacement) {
                    awaitingReplacement = false;
                    path.clear();
                    playerNear = 0;
                }
                append(points);
                if (finished) {
                    mainJob = null;
                    complete = true;
                    sendMessage(String.format("Found path in %.2f seconds", job.seconds()));
                }
            }

            @Override
            public void failed(BlockPos from, BlockPos to) {
                mainJob = null;
                awaitingReplacement = false;
                sendMessage("No path found from " + fmt(from) + " to " + fmt(to)
                    + " (start is probably enclosed, try moving)");
            }
        });
    }

    private void startRerouteJob(BlockPos from, int rejoinIndex, BlockPos blockage) {
        final Job job = new Job();
        this.rerouteJob = job;
        final List<BlockPos> detour = new ArrayList<>();

        runSegments(this.context, job, from, this.path.get(rejoinIndex), new SegmentListener() {
            @Override
            public void segment(List<BlockPos> points, boolean finished) {
                detour.addAll(points);
                if (finished) {
                    rerouteJob = null;
                    // the path is only ever appended to while this runs, so the index is still valid
                    path.subList(0, rejoinIndex + 1).clear();
                    path.addAll(0, detour);
                    playerNear = 0;
                    renderDirty = true;
                    sendMessage(String.format("Rerouted around %s in %.2f seconds", fmt(blockage), job.seconds()));
                }
            }

            @Override
            public void failed(BlockPos from, BlockPos to) {
                rerouteJob = null;
                // getting back onto the old path doesn't work, find a new one to the goal instead
                sendMessage("Couldn't get around " + fmt(blockage) + " back onto the path, recalculating it");
                recalculate();
            }
        });
    }

    public void tick() {
        if (this.mc.world == null || this.mc.player == null) {
            // disconnected
            if (this.context != null || !this.path.isEmpty()) {
                reset();
                closeContext();
            }
            return;
        }

        if (this.context != null && this.context.world != chunkSourceWorld()) {
            // changed dimension or world, the cached chunks belong to the old one
            final boolean recomputing = this.awaitingReplacement;
            cancelJobs();
            closeContext();
            if (this.active) {
                ensureContext();
                if (!this.complete) {
                    if (recomputing || this.path.isEmpty()) {
                        startMainJob(this.path.isEmpty() ? this.start : playerFeet(), recomputing);
                    } else {
                        startMainJob(this.path.get(this.path.size() - 1), false);
                    }
                }
            }
        }

        this.ticks++;
        if (this.ticks % CHECK_INTERVAL_TICKS == 0) {
            checkForBlockage();
        }
        if (this.ticks % CULL_INTERVAL_TICKS == 0 && this.context != null && !isComputing()) {
            this.context.cullFarChunks(this.mc.player.getChunkPos(), CULL_DISTANCE_BLOCKS);
        }
    }

    private static Vec3d corner(BlockPos pos) {
        // path points are the centers of air cubes, the min corner of the block is that center
        return new Vec3d(pos.getX(), pos.getY(), pos.getZ());
    }

    private static Vec3d closestPointOnSegment(Vec3d p, Vec3d a, Vec3d b) {
        final Vec3d ab = b.subtract(a);
        final double lenSq = ab.lengthSquared();
        if (lenSq == 0) return a;
        final double t = MathHelper.clamp(p.subtract(a).dotProduct(ab) / lenSq, 0, 1);
        return a.add(ab.multiply(t));
    }

    private void updatePlayerNear(Vec3d player) {
        int best = 0;
        double bestDistSq = Double.MAX_VALUE;
        for (int i = 0; i + 1 < this.path.size(); i++) {
            final double d = closestPointOnSegment(player, corner(this.path.get(i)), corner(this.path.get(i + 1))).squaredDistanceTo(player);
            if (d < bestDistSq) {
                bestDistSq = d;
                best = i;
            }
        }
        this.playerNear = best;
    }

    private boolean isLoaded(BlockPos pos) {
        return this.mc.world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private void checkForBlockage() {
        if (!this.active || this.path.size() < 2 || this.rerouteJob != null || this.awaitingReplacement) return;
        if (this.context == null || this.context.world == null || this.context.world != this.mc.world) return;

        final Vec3d player = this.mc.player.getPos();
        updatePlayerNear(player);

        // only the part of the path that runs through loaded chunks can be checked
        int rangeEnd = this.playerNear + 1;
        while (rangeEnd < this.path.size() && isLoaded(this.path.get(rangeEnd))) {
            rangeEnd++;
        }

        for (int i = this.playerNear; i + 1 < rangeEnd; i++) {
            // always check whole segments: those are exactly the lines the pathfinder verified, so with unchanged
            // blocks the result is guaranteed to agree with it
            final BlockPos blockage = findBlockage(corner(this.path.get(i)), corner(this.path.get(i + 1)));
            if (blockage != null) {
                reroute(blockage, rangeEnd);
                return;
            }
        }
        this.lastRerouteBlockage = null;
    }

    private void reroute(BlockPos blockage, int rangeEnd) {
        if (this.lastRerouteBlockage != null && this.lastRerouteBlockage.getSquaredDistance(blockage) <= SAME_BLOCKAGE_DISTANCE_SQ) {
            // the new path goes through it again, don't keep recalculating forever
            this.ignoredBlockages.add(blockage);
            this.lastRerouteBlockage = null;
            sendMessage("Path is still blocked at " + fmt(blockage) + " after rerouting, ignoring it");
            return;
        }
        this.lastRerouteBlockage = blockage;

        // make sure the pathfinder sees the obstruction (and anything else that changed around it)
        this.context.packLoadedChunksAround(new ChunkPos(blockage), 1);

        final BlockPos feet = playerFeet();
        final int rejoin = rangeEnd - 1;
        // rejoin the old path at the edge of the loaded area, unless that would mean going backwards
        if (rejoin > this.playerNear && this.path.get(rejoin).getSquaredDistance(this.goal) < feet.getSquaredDistance(this.goal)) {
            startRerouteJob(feet, rejoin, blockage);
        } else {
            sendMessage("Path blocked at " + fmt(blockage) + ", recalculating it");
            recalculate();
        }
    }

    /** Computes a new path from the player to the goal, the current one is shown until it arrives. */
    private void recalculate() {
        if (this.mainJob != null) this.mainJob.cancel();
        startMainJob(playerFeet(), true);
    }

    private boolean isSolidInWorld(int x, int y, int z) {
        final ClientWorld world = this.mc.world;
        // only loaded chunks can be checked, the rest of the path is based on the seed
        if (!world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) return false;
        this.lookupPos.set(x, y, z);
        return !world.getBlockState(this.lookupPos).isAir() && !this.ignoredBlockages.contains(this.lookupPos);
    }

    /** Returns the first solid block on the line from {@code from} to {@code to}, or null. */
    private BlockPos findBlockage(Vec3d from, Vec3d to) {
        final int[] hit = this.raytracer.raytrace(from.x, from.y, from.z, to.x, to.y, to.z);
        return hit == null ? null : new BlockPos(hit[0], hit[1], hit[2]);
    }

    public void render(WorldRenderContext context) {
        if (this.renderDirty) {
            this.renderDirty = false;
            if (this.renderer != null) {
                this.renderer.deleteBuffer();
                this.renderer = null;
            }
            if (this.path.size() >= 2) {
                this.renderer = new PathRenderer(this.path, context.camera().getPos());
            }
        }
        if (this.renderer == null || !isNether(this.mc.world)) return;

        PathRenderer.preRender();
        this.renderer.drawLine(context.positionMatrix(), context.projectionMatrix(), context.camera().getPos());
        PathRenderer.postRender();
    }
}
