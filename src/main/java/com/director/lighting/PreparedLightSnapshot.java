package com.director.lighting;

import java.util.List;

/**
 * Immutable, thread-safe spatial sampling snapshot with precomputed per-light constants (Phase 2.10-G.2).
 *
 * <p>Hoists position-independent trigonometry, cone cosines, line segment deltas/inverse lengths,
 * area-light basis vectors, and exact conservative AABBs out of the high-frequency per-block/per-entity
 * {@link PointLightSampler} loop while preserving mathematical equivalence with {@link LightGeometry}.</p>
 */
public final class PreparedLightSnapshot {
    public static final PreparedLightSnapshot EMPTY = new PreparedLightSnapshot(List.of(), new PreparedLight[0]);

    private final List<PointLight> lights;
    final PreparedLight[] activeLights;

    private PreparedLightSnapshot(List<PointLight> lights, PreparedLight[] activeLights) {
        this.lights = lights;
        this.activeLights = activeLights;
    }

    public static PreparedLightSnapshot of(List<PointLight> lights) {
        if (lights == null || lights.isEmpty()) {
            return EMPTY;
        }
        List<PointLight> immutable = List.copyOf(lights);
        int activeCount = 0;
        for (int i = 0; i < immutable.size(); i++) {
            PointLight light = immutable.get(i);
            if (light != null && light.enabled() && light.brightness() > 0f) {
                activeCount++;
            }
        }
        if (activeCount == 0) {
            return new PreparedLightSnapshot(immutable, new PreparedLight[0]);
        }
        PreparedLight[] prepared = new PreparedLight[activeCount];
        int idx = 0;
        for (int i = 0; i < immutable.size(); i++) {
            PointLight light = immutable.get(i);
            if (light != null && light.enabled() && light.brightness() > 0f) {
                prepared[idx++] = new PreparedLight(light);
            }
        }
        return new PreparedLightSnapshot(immutable, prepared);
    }

    public List<PointLight> lights() {
        return lights;
    }

    public boolean hasActiveLights() {
        return activeLights.length > 0;
    }

    public int activeCount() {
        return activeLights.length;
    }

    /** Precomputed, immutable per-light sampling data. */
    static final class PreparedLight {
        final double x, y, z;
        final double brightness;
        final double range;
        final double rangeSq;
        final double invRange;
        final double falloff;
        final boolean linearFalloff;
        final boolean quadraticFalloff;
        final LightType type;

        // Exact conservative AABB (expanded by range) for fast rejection
        final double minX, minY, minZ, maxX, maxY, maxZ;

        // AREA basis
        final double areaCosY, areaSinY, areaCosP, areaSinP;
        final double halfWidth, halfHeight;

        // LINE segments (local to light origin x,y,z)
        final int segCount;
        final double[] segAx, segAy, segAz;
        final double[] segVx, segVy, segVz;
        final double[] segInvDen;

        // Spotlight cone
        final boolean spotlight;
        final double spotDirX, spotDirY, spotDirZ;
        final double outerCos, innerCos, invConeSpan;

        PreparedLight(PointLight light) {
            this.x = light.x();
            this.y = light.y();
            this.z = light.z();
            this.brightness = light.brightness();
            this.range = light.range();
            this.rangeSq = this.range * this.range;
            this.invRange = this.range > 0.0 ? (1.0 / this.range) : 0.0;
            this.falloff = light.falloff();
            this.linearFalloff = (light.falloff() == 1.0f);
            this.quadraticFalloff = (light.falloff() == 2.0f);
            this.type = light.type();

            double yawRad = Math.toRadians(light.yaw());
            double pitchRad = Math.toRadians(light.pitch());
            double cosY = Math.cos(yawRad);
            double sinY = Math.sin(yawRad);
            double cosP = Math.cos(pitchRad);
            double sinP = Math.sin(pitchRad);

            // Area basis
            if (this.type == LightType.AREA) {
                this.areaCosY = cosY;
                this.areaSinY = sinY;
                this.areaCosP = cosP;
                this.areaSinP = sinP;
                this.halfWidth = light.width() * 0.5;
                this.halfHeight = light.height() * 0.5;
            } else {
                this.areaCosY = 1.0;
                this.areaSinY = 0.0;
                this.areaCosP = 1.0;
                this.areaSinP = 0.0;
                this.halfWidth = 0.0;
                this.halfHeight = 0.0;
            }

            // Line segments
            if (this.type == LightType.LINE && light.anchors().size() >= 2) {
                List<LightPoint> anchors = light.anchors();
                int count = anchors.size() - 1;
                this.segCount = count;
                this.segAx = new double[count];
                this.segAy = new double[count];
                this.segAz = new double[count];
                this.segVx = new double[count];
                this.segVy = new double[count];
                this.segVz = new double[count];
                this.segInvDen = new double[count];
                for (int i = 0; i < count; i++) {
                    LightPoint a = anchors.get(i);
                    LightPoint b = anchors.get(i + 1);
                    double vx = b.x() - a.x();
                    double vy = b.y() - a.y();
                    double vz = b.z() - a.z();
                    double den = vx * vx + vy * vy + vz * vz;
                    this.segAx[i] = a.x();
                    this.segAy[i] = a.y();
                    this.segAz[i] = a.z();
                    this.segVx[i] = vx;
                    this.segVy[i] = vy;
                    this.segVz[i] = vz;
                    this.segInvDen[i] = den < 1e-12 ? 0.0 : (1.0 / den);
                }
            } else {
                this.segCount = 0;
                this.segAx = null;
                this.segAy = null;
                this.segAz = null;
                this.segVx = null;
                this.segVy = null;
                this.segVz = null;
                this.segInvDen = null;
            }

            // Spotlight cone constants
            LightRig rig = light.rig();
            this.spotlight = rig != null && rig.spotlight();
            if (this.spotlight) {
                this.spotDirX = sinY * cosP;
                this.spotDirY = -sinP;
                this.spotDirZ = cosY * cosP;
                double halfAngle = rig.angle() * 0.5;
                this.outerCos = Math.cos(Math.toRadians(halfAngle));
                this.innerCos = Math.cos(Math.toRadians(halfAngle * (1.0 - rig.softness())));
                double span = this.innerCos - this.outerCos;
                this.invConeSpan = (span > 0.0 && Double.isFinite(span)) ? (1.0 / span) : 0.0;
            } else {
                this.spotDirX = 0.0;
                this.spotDirY = 0.0;
                this.spotDirZ = 1.0;
                this.outerCos = 1.0;
                this.innerCos = 1.0;
                this.invConeSpan = 0.0;
            }

            // Exact conservative AABB expanded by range
            double bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ;
            if (this.type == LightType.POINT) {
                bMinX = this.x;
                bMinY = this.y;
                bMinZ = this.z;
                bMaxX = this.x;
                bMaxY = this.y;
                bMaxZ = this.z;
            } else if (this.type == LightType.LINE) {
                bMinX = Double.POSITIVE_INFINITY;
                bMinY = Double.POSITIVE_INFINITY;
                bMinZ = Double.POSITIVE_INFINITY;
                bMaxX = Double.NEGATIVE_INFINITY;
                bMaxY = Double.NEGATIVE_INFINITY;
                bMaxZ = Double.NEGATIVE_INFINITY;
                List<LightPoint> anchors = light.anchors();
                for (int i = 0; i < anchors.size(); i++) {
                    LightPoint a = anchors.get(i);
                    double wx = this.x + a.x();
                    double wy = this.y + a.y();
                    double wz = this.z + a.z();
                    if (wx < bMinX) bMinX = wx;
                    if (wy < bMinY) bMinY = wy;
                    if (wz < bMinZ) bMinZ = wz;
                    if (wx > bMaxX) bMaxX = wx;
                    if (wy > bMaxY) bMaxY = wy;
                    if (wz > bMaxZ) bMaxZ = wz;
                }
                if (anchors.isEmpty()) {
                    bMinX = bMaxX = this.x;
                    bMinY = bMaxY = this.y;
                    bMinZ = bMaxZ = this.z;
                }
            } else {
                // AREA: exact 4 corners using same basis as LightGeometry.areaPoint
                double ex = Math.abs(cosY * this.halfWidth) + Math.abs(sinY * sinP * this.halfHeight);
                double ey = Math.abs(cosP * this.halfHeight);
                double ez = Math.abs(sinY * this.halfWidth) + Math.abs(cosY * sinP * this.halfHeight);
                bMinX = this.x - ex;
                bMaxX = this.x + ex;
                bMinY = this.y - ey;
                bMaxY = this.y + ey;
                bMinZ = this.z - ez;
                bMaxZ = this.z + ez;
            }
            this.minX = bMinX - this.range;
            this.minY = bMinY - this.range;
            this.minZ = bMinZ - this.range;
            this.maxX = bMaxX + this.range;
            this.maxY = bMaxY + this.range;
            this.maxZ = bMaxZ + this.range;
        }

        double distanceSquared(double px, double py, double pz) {
            double dx = px - x;
            double dy = py - y;
            double dz = pz - z;
            if (type == LightType.POINT) {
                return dx * dx + dy * dy + dz * dz;
            }
            if (type == LightType.AREA) {
                double lx = areaCosY * dx - areaSinY * dz;
                double lz = areaSinY * dx + areaCosY * dz;
                double ly = areaCosP * dy + areaSinP * lz;
                double normal = -areaSinP * dy + areaCosP * lz;
                double ex = Math.abs(lx) - halfWidth;
                if (ex < 0.0) ex = 0.0;
                double ey = Math.abs(ly) - halfHeight;
                if (ey < 0.0) ey = 0.0;
                return ex * ex + ey * ey + normal * normal;
            }
            double result = Double.POSITIVE_INFINITY;
            for (int i = 0; i < segCount; i++) {
                double ax = segAx[i], ay = segAy[i], az = segAz[i];
                double vx = segVx[i], vy = segVy[i], vz = segVz[i];
                double invDen = segInvDen[i];
                double t;
                if (invDen == 0.0) {
                    t = 0.0;
                } else {
                    t = ((dx - ax) * vx + (dy - ay) * vy + (dz - az) * vz) * invDen;
                    if (t < 0.0) t = 0.0;
                    else if (t > 1.0) t = 1.0;
                }
                double ex = dx - ax - t * vx;
                double ey = dy - ay - t * vy;
                double ez = dz - az - t * vz;
                double d2 = ex * ex + ey * ey + ez * ez;
                if (d2 < result) result = d2;
            }
            return result;
        }

        double cone(double px, double py, double pz) {
            double dx = px - x, dy = py - y, dz = pz - z;
            double lenSq = dx * dx + dy * dy + dz * dz;
            if (lenSq < 1e-16) {
                return 1.0;
            }
            double cosine = (dx * spotDirX + dy * spotDirY + dz * spotDirZ) / Math.sqrt(lenSq);
            if (cosine <= outerCos) return 0.0;
            if (cosine >= innerCos || invConeSpan == 0.0) return 1.0;
            double t = (cosine - outerCos) * invConeSpan;
            return t * t * (3.0 - 2.0 * t);
        }
    }
}
