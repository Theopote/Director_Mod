package com.director.actor.prop;

import com.director.actor.runtime.ActorPerformanceMetrics;
import com.director.mixin.accessor.BlockDisplayEntityAccessor;
import com.director.mixin.accessor.DisplayEntityAccessor;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.item.ItemDisplayContext;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.AffineTransformation;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Objects;

/**
 * One client-only display entity owned by one RuntimeProp. Never changes server blocks or inventory.
 *
 * <p>Phase 2.8-G.2.3:
 * <ul>
 *   <li>Exact deterministic dirty-checking against defensive copies of committed state (zero epsilon drift).</li>
 *   <li>Instance-local scratch math objects (no static shared state; safe across actors and preview/export).</li>
 *   <li>Visual resource identity tracking ({@link ResourceIdentity}) so descriptor/type/asset updates rebuild
 *       cleanly and {@code unavailable} recovers automatically when an invalid resource is repaired.</li>
 *   <li>Explicit {@link DisplayEntity#discard()} when hidden so invisible props never cast shadows or leak into
 *       Sodium/Iris shader passes in Minecraft 1.21.10.</li>
 * </ul>
 */
public final class ActorPropPreviewVisual {

    /**
     * Visual resource identity for dirty-checking and {@code unavailable} recovery.
     * Captures descriptor ID, visual type, resolved asset ID, and {@link PropRegistry#revisionOf(String)}.
     */
    record ResourceIdentity(String propId, PropVisualType visualType, String assetId, long propRevision) {
        static ResourceIdentity of(PropDescriptor descriptor) {
            if (descriptor == null) return new ResourceIdentity("", null, "", 0L);
            String id = descriptor.getId() == null ? "" : descriptor.getId();
            String asset = descriptor.getBlockStateId() == null ? "" : descriptor.getBlockStateId();
            long rev = PropRegistry.getInstance().revisionOf(id);
            return new ResourceIdentity(id, descriptor.getVisualType(), asset, rev);
        }
    }

    /**
     * Package-private backend abstraction decoupling deterministic dirty-checking &amp; lifecycle
     * state transitions from Minecraft's {@link DisplayEntity} / {@link ClientWorld} for pure-Java unit tests.
     * Production always uses {@link MinecraftDisplayBackend}.
     */
    interface VisualBackend<W, E> {
        E create(W world, PropDescriptor descriptor);
        boolean isRemoved(E entity);
        boolean isItemDisplay(E entity);
        void setItemDisplayContext(E entity, ItemDisplayContext context);
        void setPosition(E entity, float x, float y, float z);
        void setTransformation(E entity, Matrix4f localAffine);
        void discard(E entity);
    }

    private static final VisualBackend<ClientWorld, DisplayEntity> MINECRAFT_BACKEND =
            new VisualBackend<>() {
                @Override
                public DisplayEntity create(ClientWorld world, PropDescriptor descriptor) {
                    DisplayEntity created = createMinecraftEntity(world, descriptor);
                    if (created != null) {
                        created.setInvulnerable(true);
                        created.setNoGravity(true);
                        created.setSilent(true);
                        world.addEntity(created);
                    }
                    return created;
                }

                @Override
                public boolean isRemoved(DisplayEntity entity) {
                    return entity.isRemoved();
                }

                @Override
                public boolean isItemDisplay(DisplayEntity entity) {
                    return entity instanceof DisplayEntity.ItemDisplayEntity;
                }

                @Override
                public void setItemDisplayContext(DisplayEntity entity, ItemDisplayContext context) {
                    if (entity instanceof DisplayEntity.ItemDisplayEntity item) {
                        item.setItemDisplayContext(context);
                    }
                }

                @Override
                public void setPosition(DisplayEntity entity, float x, float y, float z) {
                    // Snap both current and previous-tick coordinates so newly spawned or live-dragged
                    // props never flash from (0,0,0) or jitter against 20-TPS tickDelta interpolation.
                    entity.refreshPositionAndAngles(x, y, z, 0f, 0f);
                }

                @Override
                public void setTransformation(DisplayEntity entity, Matrix4f localAffine) {
                    ((DisplayEntityAccessor) entity).director$invokeSetTransformation(
                            new AffineTransformation(new Matrix4f(localAffine)));
                }

                @Override
                public void discard(DisplayEntity entity) {
                    entity.discard();
                }
            };

    private final VisualBackend<Object, Object> backend;

    // Active entity & world ownership
    private Object entity;
    private Object world;
    private long entityGeneration;

    // Failure & recovery state (G23-04)
    private boolean unavailable;
    private ResourceIdentity failedResource;

    // Committed visual state — always defensive copies, never external Matrix4f references (G23-01)
    private ResourceIdentity committedResource;
    private boolean committedVisible;
    private boolean hasCommittedOrigin;
    private final Vector3f committedOrigin = new Vector3f();
    private boolean hasCommittedLocal;
    private final Matrix4f committedLocal = new Matrix4f();
    private ItemDisplayContext committedItemContext;

    // Instance-local scratch math objects (G23-02: never static, never shared)
    private final Vector3f scratchOrigin = new Vector3f();
    private final Matrix4f scratchLocal = new Matrix4f();
    private final Vector3f scratchLocalTranslation = new Vector3f();

    @SuppressWarnings("unchecked")
    public ActorPropPreviewVisual() {
        this.backend = (VisualBackend<Object, Object>) (VisualBackend<?, ?>) MINECRAFT_BACKEND;
    }

    /** Package-private constructor for deterministic pure-Java lifecycle &amp; dirty-checking tests. */
    @SuppressWarnings("unchecked")
    <W, E> ActorPropPreviewVisual(VisualBackend<W, E> backend) {
        this.backend = (VisualBackend<Object, Object>) Objects.requireNonNull(backend, "backend");
    }

    public boolean isUnavailable() { return unavailable; }
    boolean hasLiveEntity() { return entity != null && !backend.isRemoved(entity); }
    long entityGeneration() { return entityGeneration; }

    /** Block displays use a corner origin; props use a centered half-block default size. */
    public static Matrix4f modelTransform(PropVisualType type, Matrix4f socket) {
        return modelTransform(type, socket, 1);
    }

    public static Matrix4f modelTransform(PropVisualType type, Matrix4f socket, float scale) {
        if (!Float.isFinite(scale) || scale < .01f || scale > 10)
            throw new IllegalArgumentException("Invalid prop scale");
        return modelTransformInto(type, socket, scale, new Matrix4f());
    }

    private static Matrix4f modelTransformInto(PropVisualType type, Matrix4f socket, float scale, Matrix4f dest) {
        dest.set(socket).scale(scale);
        if (type == PropVisualType.BLOCK) dest.scale(.5f).translate(-.5f, -.5f, -.5f);
        return dest;
    }

    static ItemDisplayContext resolveItemContext(String itemPose, ActorPropSlot slot) {
        return switch (itemPose == null ? "FIXED" : itemPose) {
            case "HAND" -> slot == ActorPropSlot.OFF_HAND
                    ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                    : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
            case "HEAD" -> ItemDisplayContext.HEAD;
            default -> ItemDisplayContext.FIXED;
        };
    }

    public void sync(ClientWorld nextWorld, PropDescriptor descriptor, Matrix4f socket,
                     boolean visible, float scale, String itemPose, ActorPropSlot slot) {
        syncInternal(nextWorld, descriptor, socket, visible, scale, itemPose, slot);
    }

    /** Package-private generic entry point sharing 100% of production dirty-checking logic with tests. */
    void syncInternal(Object nextWorld, PropDescriptor descriptor, Matrix4f socket,
                      boolean visible, float scale, String itemPose, ActorPropSlot slot) {
        var metrics = ActorPerformanceMetrics.get();
        boolean measure = metrics.isEnabled();
        long t0 = measure ? System.nanoTime() : 0L;
        if (measure) metrics.propVisualSyncAttemptCount.incrementAndGet();

        try {
            // 1. World change: mandatory full reset, never reuse across ClientWorlds.
            if (nextWorld != world) {
                dispose();
                world = nextWorld;
            }

            // 2. Hidden or invalid input: discard live entity cleanly (no invisible shadow/shader leaks).
            if (nextWorld == null || descriptor == null || socket == null || !socket.isFinite() || !visible) {
                if (entity != null || committedVisible) {
                    if (measure) metrics.propVisualVisibilityChangeCount.incrementAndGet();
                    discard();
                    committedVisible = false;
                } else if (measure) {
                    metrics.propVisualNoopCount.incrementAndGet();
                }
                return;
            }

            // 3. External entity removal check (e.g., /kill or world chunk unload).
            boolean externallyRemoved = false;
            if (entity != null && backend.isRemoved(entity)) {
                entity = null;
                clearCommittedTransformState();
                externallyRemoved = true;
            }

            // 4. Visual resource identity check & unavailable recovery (G23-04 / G23-05).
            ResourceIdentity nextResource = ResourceIdentity.of(descriptor);
            boolean resourceChanged = committedResource != null && !committedResource.equals(nextResource);
            if (resourceChanged && entity != null) {
                discard();
                if (measure) metrics.propVisualResourceRebuildCount.incrementAndGet();
            }
            if (unavailable) {
                if (nextResource.equals(failedResource)) {
                    if (measure) metrics.propVisualNoopCount.incrementAndGet();
                    return;
                }
                // Resource changed / was repaired -> clear unavailable and retry creation.
                unavailable = false;
                failedResource = null;
            }

            // 5. Create display entity if missing.
            boolean newlyCreated = false;
            if (entity == null) {
                entity = backend.create(nextWorld, descriptor);
                if (entity == null) {
                    unavailable = true;
                    failedResource = nextResource;
                    committedVisible = false;
                    return;
                }
                entityGeneration++;
                newlyCreated = true;
                committedResource = nextResource;
                if (measure) {
                    metrics.displayEntityCreatedCount.incrementAndGet();
                    if (!committedVisible) metrics.propVisualVisibilityChangeCount.incrementAndGet();
                    if (externallyRemoved) metrics.propVisualResourceRebuildCount.incrementAndGet();
                }
                committedVisible = true;
                clearCommittedTransformState();
            }

            // 6. Validate scale and compute target origin + local affine matrix using instance-local scratch objects.
            if (!Float.isFinite(scale) || scale < .01f || scale > 10)
                throw new IllegalArgumentException("Invalid prop scale");

            socket.getTranslation(scratchOrigin);
            normalizeZero(scratchOrigin);

            modelTransformInto(descriptor.getVisualType(), socket, scale, scratchLocal);
            scratchLocal.getTranslation(scratchLocalTranslation).sub(scratchOrigin);
            scratchLocal.setTranslation(scratchLocalTranslation);
            normalizeZero(scratchLocal);

            boolean isItem = backend.isItemDisplay(entity);
            ItemDisplayContext nextContext = isItem ? resolveItemContext(itemPose, slot) : null;

            boolean contextDirty = isItem && (newlyCreated || nextContext != committedItemContext);
            boolean posDirty = newlyCreated || !hasCommittedOrigin || !exactEquals(committedOrigin, scratchOrigin);
            boolean xformDirty = newlyCreated || !hasCommittedLocal || !exactEquals(committedLocal, scratchLocal);

            if (!contextDirty && !posDirty && !xformDirty) {
                if (measure) metrics.propVisualNoopCount.incrementAndGet();
                return;
            }

            // 7. Submit only dirty channels.
            if (measure) metrics.propVisualSyncCount.incrementAndGet();

            if (contextDirty) {
                backend.setItemDisplayContext(entity, nextContext);
                committedItemContext = nextContext;
                if (measure) metrics.propVisualItemContextUpdateCount.incrementAndGet();
            }
            if (posDirty) {
                backend.setPosition(entity, scratchOrigin.x, scratchOrigin.y, scratchOrigin.z);
                committedOrigin.set(scratchOrigin);
                hasCommittedOrigin = true;
                if (measure) metrics.propVisualPositionUpdateCount.incrementAndGet();
            }
            if (xformDirty) {
                backend.setTransformation(entity, scratchLocal);
                committedLocal.set(scratchLocal);
                hasCommittedLocal = true;
                if (measure) metrics.propVisualTransformUpdateCount.incrementAndGet();
            }
        } finally {
            if (measure) {
                metrics.propVisualSyncNanos.addAndGet(System.nanoTime() - t0);
            }
        }
    }

    private void clearCommittedTransformState() {
        hasCommittedOrigin = false;
        hasCommittedLocal = false;
        committedItemContext = null;
    }

    private static DisplayEntity createMinecraftEntity(ClientWorld world, PropDescriptor descriptor) {
        var id = Identifier.tryParse(descriptor.getBlockStateId() == null ? "" : descriptor.getBlockStateId());
        if (id == null) return null;
        if (descriptor.getVisualType() == PropVisualType.BLOCK && Registries.BLOCK.containsId(id)) {
            var display = new DisplayEntity.BlockDisplayEntity(EntityType.BLOCK_DISPLAY, world);
            ((BlockDisplayEntityAccessor) display).director$invokeSetBlockState(Registries.BLOCK.get(id).getDefaultState());
            return display;
        }
        if (descriptor.getVisualType() == PropVisualType.ITEM && Registries.ITEM.containsId(id)) {
            var display = new DisplayEntity.ItemDisplayEntity(EntityType.ITEM_DISPLAY, world);
            display.setItemStack(new ItemStack(Registries.ITEM.get(id)));
            display.setItemDisplayContext(ItemDisplayContext.FIXED);
            return display;
        }
        return null; // Unsupported custom models do not silently render a different asset.
    }

    private void discard() {
        if (entity != null) {
            backend.discard(entity);
            if (ActorPerformanceMetrics.get().isEnabled()) {
                ActorPerformanceMetrics.get().displayEntityDiscardedCount.incrementAndGet();
            }
        }
        entity = null;
        committedResource = null;
        clearCommittedTransformState();
    }

    public void dispose() {
        discard();
        world = null;
        unavailable = false;
        failedResource = null;
        committedVisible = false;
    }

    private static float normZero(float v) {
        return v == 0.0f ? 0.0f : v;
    }

    private static void normalizeZero(Vector3f v) {
        v.x = normZero(v.x);
        v.y = normZero(v.y);
        v.z = normZero(v.z);
    }

    private static void normalizeZero(Matrix4f m) {
        m.m00(normZero(m.m00())).m01(normZero(m.m01())).m02(normZero(m.m02())).m03(normZero(m.m03()));
        m.m10(normZero(m.m10())).m11(normZero(m.m11())).m12(normZero(m.m12())).m13(normZero(m.m13()));
        m.m20(normZero(m.m20())).m21(normZero(m.m21())).m22(normZero(m.m22())).m23(normZero(m.m23()));
        m.m30(normZero(m.m30())).m31(normZero(m.m31())).m32(normZero(m.m32())).m33(normZero(m.m33()));
    }

    private static boolean exactEquals(Vector3f a, Vector3f b) {
        return Float.floatToIntBits(a.x) == Float.floatToIntBits(b.x)
                && Float.floatToIntBits(a.y) == Float.floatToIntBits(b.y)
                && Float.floatToIntBits(a.z) == Float.floatToIntBits(b.z);
    }

    private static boolean exactEquals(Matrix4f a, Matrix4f b) {
        return Float.floatToIntBits(a.m00()) == Float.floatToIntBits(b.m00())
                && Float.floatToIntBits(a.m01()) == Float.floatToIntBits(b.m01())
                && Float.floatToIntBits(a.m02()) == Float.floatToIntBits(b.m02())
                && Float.floatToIntBits(a.m03()) == Float.floatToIntBits(b.m03())
                && Float.floatToIntBits(a.m10()) == Float.floatToIntBits(b.m10())
                && Float.floatToIntBits(a.m11()) == Float.floatToIntBits(b.m11())
                && Float.floatToIntBits(a.m12()) == Float.floatToIntBits(b.m12())
                && Float.floatToIntBits(a.m13()) == Float.floatToIntBits(b.m13())
                && Float.floatToIntBits(a.m20()) == Float.floatToIntBits(b.m20())
                && Float.floatToIntBits(a.m21()) == Float.floatToIntBits(b.m21())
                && Float.floatToIntBits(a.m22()) == Float.floatToIntBits(b.m22())
                && Float.floatToIntBits(a.m23()) == Float.floatToIntBits(b.m23())
                && Float.floatToIntBits(a.m30()) == Float.floatToIntBits(b.m30())
                && Float.floatToIntBits(a.m31()) == Float.floatToIntBits(b.m31())
                && Float.floatToIntBits(a.m32()) == Float.floatToIntBits(b.m32())
                && Float.floatToIntBits(a.m33()) == Float.floatToIntBits(b.m33());
    }
}
