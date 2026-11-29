package gg.grounds.npc.minestom.nameplate

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import java.util.function.Predicate
import kotlin.math.cos
import kotlin.math.sin
import net.kyori.adventure.text.Component
import net.minestom.server.coordinate.Point
import net.minestom.server.coordinate.Pos
import net.minestom.server.entity.Entity
import net.minestom.server.entity.EntityType
import net.minestom.server.entity.Metadata
import net.minestom.server.entity.MetadataDef
import net.minestom.server.entity.Player
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta
import net.minestom.server.entity.metadata.display.TextDisplayMeta
import net.minestom.server.event.EventListener
import net.minestom.server.event.instance.RemoveEntityFromInstanceEvent
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket

/**
 * A standalone NPC label. The host owns its instance, position and removal, and may supply normal
 * text or a resource-pack component using the same display lifecycle. The host must place this
 * entity in an instance, configure shared metadata before acquiring leases, and remove it when
 * done.
 *
 * Call mutations and lease operations on the owning instance's thread, as for ordinary Minestom
 * entities. Leases belong to a concrete Player connection, never a UUID. Leaving the instance or
 * removing the label invalidates them; leaving tracking range alone retains a pose for reentry.
 * Closing any lease more than once is harmless. No lease owns or removes the shared label.
 *
 * @param text readable text or a pack-styled Adventure component
 * @param style initial shared display metadata configuration
 */
public open class NpcNameplate
@JvmOverloads
constructor(text: Component, style: Consumer<TextDisplayMeta> = Consumer {}) :
    Entity(EntityType.TEXT_DISPLAY) {
    @Volatile private var audience = Predicate<Player> { true }
    private val hidden = ConcurrentHashMap<Player, Any>()

    private class ViewerPose(val translation: Point, val yaw: Float? = null)

    private val poses = ConcurrentHashMap<Player, ViewerPose>()

    private val departures: EventListener<RemoveEntityFromInstanceEvent> =
        EventListener.of(RemoveEntityFromInstanceEvent::class.java) { event ->
            if (event.entity === this) {
                hidden.clear()
                poses.clear()
                event.instance.eventNode().removeListener(departures)
            } else if (event.entity is Player) {
                hidden.remove(event.entity)
                poses.remove(event.entity)
            }
        }

    /**
     * An exclusive per-connection pose override. Close on the owning instance's thread to restore
     * the current shared display, using the return duration selected at acquisition.
     */
    public interface PoseLease : AutoCloseable {
        /**
         * Move to finite world coordinates and yaw in degrees over nonnegative Minecraft ticks (50
         * ms each). Pitch is unused. Updates after close or invalidation do nothing.
         */
        public fun update(position: Pos, interpolationTicks: Int)

        /** Restore once; invalidated or already closed leases have no effect. */
        override fun close()
    }

    init {
        setNoGravity(true)
        setHasPhysics(false)
        val meta = entityMeta as TextDisplayMeta
        meta.text = text
        style.accept(meta)
        updateViewableRule { audience.test(it) && !hidden.containsKey(it) }
    }

    /** Set the additional visibility rule within Minestom's normal tracking range. */
    public fun setAudience(audience: Predicate<Player>) {
        this.audience = audience
        refreshAudience()
    }

    /** Reevaluate the audience after data referenced by the predicate changes. */
    public fun refreshAudience(): Unit = updateViewableRule()

    /**
     * Move the existing display for one viewer, keeping its entity ID and ordinary audience.
     * [offset] is a finite display-local translation in blocks, added to shared translation.
     * [interpolationTicks] is nonnegative, in Minecraft ticks (50 ms each). Closing restores the
     * shared transform immediately. Returns null if invisible or another pose lease is active.
     */
    public fun translateFor(
        player: Player,
        offset: Point,
        interpolationTicks: Int,
    ): AutoCloseable? {
        requireFinite(offset, interpolationTicks)
        val pose = ViewerPose((entityMeta as TextDisplayMeta).translation.add(offset))
        if (!acquirePose(player, pose, interpolationTicks)) return null
        val closed = AtomicBoolean()
        return AutoCloseable { if (closed.compareAndSet(false, true)) releasePose(player, pose) }
    }

    /**
     * Display the same entity at a world position and fixed yaw for one viewer. Closing
     * interpolates back to the shared pose over [returnInterpolationTicks]. Coordinates are finite
     * world blocks and yaw is finite degrees; pitch is unused. Both durations are nonnegative
     * Minecraft ticks (50 ms each). Returns null if invisible or a translation/pose lease is
     * active.
     */
    @JvmOverloads
    public fun poseFor(
        player: Player,
        position: Pos,
        interpolationTicks: Int,
        returnInterpolationTicks: Int = 0,
    ): PoseLease? {
        require(returnInterpolationTicks >= 0)
        val initial = viewerPose(position, interpolationTicks)
        if (!acquirePose(player, initial, interpolationTicks)) return null
        return object : PoseLease {
            private var current: ViewerPose? = initial

            @Synchronized
            override fun update(position: Pos, interpolationTicks: Int) {
                val previous = current ?: return
                val next = viewerPose(position, interpolationTicks)
                if (previous.translation == next.translation && previous.yaw == next.yaw) return
                if (!poses.replace(player, previous, next)) return
                current = next
                if (visibleTo(player)) sendPose(player, next, interpolationTicks)
            }

            @Synchronized
            override fun close() {
                val previous = current ?: return
                current = null
                releasePose(player, previous, returnInterpolationTicks)
            }
        }
    }

    private fun visibleTo(player: Player) =
        !isRemoved && player.instance === instance && player.isOnline && player in viewers

    private fun acquirePose(player: Player, pose: ViewerPose, ticks: Int): Boolean {
        if (!visibleTo(player) || poses.putIfAbsent(player, pose) != null) return false
        try {
            sendPose(player, pose, ticks)
        } catch (failure: Exception) {
            poses.remove(player, pose)
            throw failure
        }
        return true
    }

    private fun releasePose(player: Player, pose: ViewerPose, ticks: Int = 0) {
        if (poses.remove(player, pose) && visibleTo(player)) sendPose(player, null, ticks)
    }

    private fun requireFinite(point: Point, ticks: Int) {
        require(point.x().isFinite() && point.y().isFinite() && point.z().isFinite())
        require(ticks >= 0)
    }

    private fun viewerPose(target: Pos, ticks: Int): ViewerPose {
        requireFinite(target, ticks)
        require(target.yaw().isFinite())
        val relative = target.sub(position).asVec()
        return ViewerPose(
            relative.rotateAroundY(Math.toRadians(position.yaw().toDouble())),
            target.yaw(),
        )
    }

    /** Attach connection cleanup to this label's current instance lifecycle. */
    override fun spawn() {
        super.spawn()
        instance!!.eventNode().addListener(departures)
    }

    /** Replay an active private pose when the same connection reenters tracking range. */
    override fun updateNewViewer(player: Player) {
        super.updateNewViewer(player)
        poses[player]?.let { sendPose(player, it, 0) }
    }

    private fun sendPose(player: Player, pose: ViewerPose?, interpolationTicks: Int) {
        val meta = entityMeta as TextDisplayMeta
        val halfAngle = pose?.yaw?.let { Math.toRadians((position.yaw() - it).toDouble()) / 2 }
        val rotation =
            if (halfAngle == null) meta.leftRotation
            else floatArrayOf(0f, sin(halfAngle).toFloat(), 0f, cos(halfAngle).toFloat())
        val billboard =
            if (pose?.yaw == null) meta.billboardRenderConstraints
            else AbstractDisplayMeta.BillboardConstraints.FIXED
        player.sendPacket(
            EntityMetaDataPacket(
                entityId,
                mapOf(
                    MetadataDef.Display.TRANSLATION.index() to
                        Metadata.Vector3(pose?.translation ?: meta.translation),
                    MetadataDef.Display.INTERPOLATION_DELAY.index() to Metadata.VarInt(0),
                    MetadataDef.Display.TRANSFORMATION_INTERPOLATION_DURATION.index() to
                        Metadata.VarInt(interpolationTicks),
                    MetadataDef.Display.ROTATION_LEFT.index() to Metadata.Quaternion(rotation),
                    MetadataDef.Display.BILLBOARD_CONSTRAINTS.index() to
                        Metadata.Byte(billboard.ordinal.toByte()),
                ),
            )
        )
    }

    /**
     * Hide this label for one online connection in the same instance until close or departure.
     * Returns null if unavailable or already hidden. The audience predicate still applies on close.
     */
    @Synchronized
    public fun hideFor(player: Player): AutoCloseable? {
        if (
            isRemoved ||
                player.instance !== instance ||
                !player.isOnline ||
                hidden.containsKey(player)
        )
            return null
        val token = Any()
        hidden[player] = token
        try {
            refreshAudience()
        } catch (failure: Exception) {
            hidden.remove(player, token)
            throw failure
        }
        val closed = AtomicBoolean()
        return AutoCloseable { if (closed.compareAndSet(false, true)) restore(player, token) }
    }

    @Synchronized
    private fun restore(player: Player, token: Any) {
        if (!hidden.remove(player, token)) return
        if (!isRemoved && player.instance === instance && player.isOnline) refreshAudience()
    }
}
