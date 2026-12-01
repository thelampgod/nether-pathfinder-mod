package com.babbaj.pathfinder;

/**
 * Java port of nether-pathfinder's raytracer (Refiner.cpp, "An efficient parametric algorithm for octree traversal"),
 * so that line of sight checks against the real world agree exactly with the lines the pathfinder's refiner considers
 * clear. That matters for rays that only touch a block along a face, edge or corner, which happens all the time because
 * every path point is on a block corner: a simpler voxel walk disagrees with the pathfinder on those and would see
 * obstructions that the pathfinder routes straight through again.
 * <p>
 * Includes the fix from nether-pathfinder after 1.6 for rays that only touch a node (1.6 calls exit() there).
 * Not thread safe, use one instance per thread.
 */
public final class Raytracer {
    @FunctionalInterface
    public interface SolidLookup {
        boolean isSolid(int x, int y, int z);
    }

    private static final double INF = Double.POSITIVE_INFINITY;

    private static final int MISS = 0;
    private static final int HIT = 1;
    private static final int FINISHED = 2;

    private static final int PLANE_YZ = 0;
    private static final int PLANE_XZ = 1;
    private static final int PLANE_XY = 2;

    private final SolidLookup solid;

    // state of the current raytrace
    private int a;
    private double targetLen;
    private int exitPlane;
    private int hitX, hitY, hitZ;

    public Raytracer(SolidLookup solid) {
        this.solid = solid;
    }

    /**
     * @return the solid block the line from 1 to 2 hits first, or null if there is line of sight
     */
    public int[] raytrace(double x1, double y1, double z1, double x2, double y2, double z2) {
        final double vx = x2 - x1, vy = y2 - y1, vz = z2 - z1;
        final double magnitude = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (magnitude == 0) return null;
        final double dx = vx / magnitude, dy = vy / magnitude, dz = vz / magnitude;
        this.targetLen = magnitude;

        // the algorithm only works in positive directions so the ray gets reflected around the center of each node
        this.a = 0;
        if (dx < 0.0) this.a |= 4;
        if (dy < 0.0) this.a |= 2;
        if (dz < 0.0) this.a |= 1;

        int nx = ((int) Math.floor(x1)) & ~15;
        int ny = ((int) Math.floor(y1)) & ~15;
        int nz = ((int) Math.floor(z1)) & ~15;
        while (true) {
            final double cx = nx + 8, cy = ny + 8, cz = nz + 8;
            double ox = x1, oy = y1, oz = z1, rdx = dx, rdy = dy, rdz = dz;
            if ((this.a & 4) != 0) {
                ox = cx - (ox - cx);
                rdx = -rdx;
            }
            if ((this.a & 2) != 0) {
                oy = cy - (oy - cy);
                rdy = -rdy;
            }
            if ((this.a & 1) != 0) {
                oz = cz - (oz - cz);
                rdz = -rdz;
            }

            final int result = raytrace16x(ox, oy, oz, rdx, rdy, rdz, nx, ny, nz);
            if (result == HIT) return new int[]{this.hitX, this.hitY, this.hitZ};
            if (result == FINISHED) return null;

            switch (this.exitPlane) {
                case PLANE_XY -> nz += (this.a & 1) != 0 ? -16 : 16;
                case PLANE_XZ -> ny += (this.a & 2) != 0 ? -16 : 16;
                default -> nx += (this.a & 4) != 0 ? -16 : 16;
            }
        }
    }

    private int raytrace16x(double ox, double oy, double oz, double dx, double dy, double dz, int x, int y, int z) {
        final double divx = 1 / dx;
        final double divy = 1 / dy;
        final double divz = 1 / dz;

        final double tx0 = (x - ox) * divx;
        final double tx1 = ((x + 16) - ox) * divx;
        final double ty0 = (y - oy) * divy;
        final double ty1 = ((y + 16) - oy) * divy;
        final double tz0 = (z - oz) * divz;
        final double tz1 = ((z + 16) - oz) * divz;

        final double tmin = max(tx0, ty0, tz0);
        final double tmax = min(tx1, ty1, tz1);
        if (tmin <= tmax) {
            final int result = procSubtree(16, ox, oy, oz, tx0, ty0, tz0, tx1, ty1, tz1, x, y, z);
            if (result != MISS) return result;
        } else if (tmin >= this.targetLen) {
            // the ray only touches this node along an edge or at a corner, and ends there
            return FINISHED;
        }
        this.exitPlane = exitPlane(tx1, ty1, tz1);
        return MISS;
    }

    private int procSubtree(int size, double ox, double oy, double oz,
                            double tx0, double ty0, double tz0, double tx1, double ty1, double tz1,
                            int x, int y, int z) {
        // if this node is behind us
        if (tx1 < 0.0 || ty1 < 0.0 || tz1 < 0.0) {
            return MISS;
        }
        if (tx0 >= this.targetLen || ty0 >= this.targetLen || tz0 >= this.targetLen) {
            return FINISHED;
        }

        if (size == 1) {
            if (!this.solid.isSolid(x, y, z)) return MISS;
            this.hitX = x;
            this.hitY = y;
            this.hitZ = z;
            return HIT;
        }

        final double txm = m(ox, x, x + size, tx0, tx1);
        final double tym = m(oy, y, y + size, ty0, ty1);
        final double tzm = m(oz, z, z + size, tz0, tz1);
        final int half = size / 2;
        final int a = this.a;

        int currNode = firstNode(tx0, ty0, tz0, txm, tym, tzm);
        int result;
        do {
            switch (currNode) {
                case 0 -> {
                    result = procSubtree(half, ox, oy, oz, tx0, ty0, tz0, txm, tym, tzm, dx(x, a, half), dy(y, a, half), dz(z, a, half));
                    if (result != MISS) return result;
                    currNode = newNode(txm, 4, tym, 2, tzm, 1);
                }
                case 1 -> {
                    result = procSubtree(half, ox, oy, oz, tx0, ty0, tzm, txm, tym, tz1, dx(x, 1 ^ a, half), dy(y, 1 ^ a, half), dz(z, 1 ^ a, half));
                    if (result != MISS) return result;
                    currNode = newNode(txm, 5, tym, 3, tz1, 8);
                }
                case 2 -> {
                    result = procSubtree(half, ox, oy, oz, tx0, tym, tz0, txm, ty1, tzm, dx(x, 2 ^ a, half), dy(y, 2 ^ a, half), dz(z, 2 ^ a, half));
                    if (result != MISS) return result;
                    currNode = newNode(txm, 6, ty1, 8, tzm, 3);
                }
                case 3 -> {
                    result = procSubtree(half, ox, oy, oz, tx0, tym, tzm, txm, ty1, tz1, dx(x, 3 ^ a, half), dy(y, 3 ^ a, half), dz(z, 3 ^ a, half));
                    if (result != MISS) return result;
                    currNode = newNode(txm, 7, ty1, 8, tz1, 8);
                }
                case 4 -> {
                    result = procSubtree(half, ox, oy, oz, txm, ty0, tz0, tx1, tym, tzm, dx(x, 4 ^ a, half), dy(y, 4 ^ a, half), dz(z, 4 ^ a, half));
                    if (result != MISS) return result;
                    currNode = newNode(tx1, 8, tym, 6, tzm, 5);
                }
                case 5 -> {
                    result = procSubtree(half, ox, oy, oz, txm, ty0, tzm, tx1, tym, tz1, dx(x, 5 ^ a, half), dy(y, 5 ^ a, half), dz(z, 5 ^ a, half));
                    if (result != MISS) return result;
                    currNode = newNode(tx1, 8, tym, 7, tz1, 8);
                }
                case 6 -> {
                    result = procSubtree(half, ox, oy, oz, txm, tym, tz0, tx1, ty1, tzm, dx(x, 6 ^ a, half), dy(y, 6 ^ a, half), dz(z, 6 ^ a, half));
                    if (result != MISS) return result;
                    currNode = newNode(tx1, 8, ty1, 8, tzm, 7);
                }
                default -> {
                    return procSubtree(half, ox, oy, oz, txm, tym, tzm, tx1, ty1, tz1, dx(x, 7 ^ a, half), dy(y, 7 ^ a, half), dz(z, 7 ^ a, half));
                }
            }
        } while (currNode < 8);
        return MISS;
    }

    // position of daughter i (bit 2 = x, bit 1 = y, bit 0 = z)
    private static int dx(int x, int i, int half) {
        return x + ((i & 4) != 0 ? half : 0);
    }

    private static int dy(int y, int i, int half) {
        return y + ((i & 2) != 0 ? half : 0);
    }

    private static int dz(int z, int i, int half) {
        return z + ((i & 1) != 0 ? half : 0);
    }

    private static double m(double origin, int nodeMin, int nodeMax, double t0, double t1) {
        if (t0 == INF || t1 == INF) {
            final int center = (nodeMin + nodeMax) / 2;
            return origin < center ? INF : -INF;
        }
        return 0.5 * (t0 + t1);
    }

    private static int firstNode(double tx0, double ty0, double tz0, double txm, double tym, double tzm) {
        int answer = 0;
        if (tx0 > ty0) {
            if (tx0 > tz0) { // plane YZ
                if (tym < tx0) answer |= 2;
                if (tzm < tx0) answer |= 1;
                return answer;
            }
        } else {
            if (ty0 > tz0) { // plane XZ
                if (txm < ty0) answer |= 4;
                if (tzm < ty0) answer |= 1;
                return answer;
            }
        }
        // plane XY
        if (txm < tz0) answer |= 4;
        if (tym < tz0) answer |= 2;
        return answer;
    }

    private static int newNode(double txm, int x, double tym, int y, double tzm, int z) {
        int out = z; // plane XY
        if (txm < tym) {
            out = txm < tzm ? x : out; // plane YZ
        } else {
            out = tym < tzm ? y : out; // plane XZ
        }
        return out;
    }

    private static int exitPlane(double tx1, double ty1, double tz1) {
        if (tx1 < ty1) {
            if (tx1 < tz1) return PLANE_YZ;
        } else {
            if (ty1 < tz1) return PLANE_XZ;
        }
        return PLANE_XY;
    }

    // NaN in the second argument is ignored, like the C++ version
    private static double max(double x, double y) {
        if (Double.isNaN(y)) return x;
        return x > y ? x : y;
    }

    private static double max(double x, double y, double z) {
        return max(max(x, y), z);
    }

    private static double min(double x, double y) {
        if (Double.isNaN(y)) return x;
        return x < y ? x : y;
    }

    private static double min(double x, double y, double z) {
        return min(min(x, y), z);
    }
}
