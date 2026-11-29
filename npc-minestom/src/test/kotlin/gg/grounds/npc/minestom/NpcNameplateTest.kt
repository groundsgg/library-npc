package gg.grounds.npc.minestom

import gg.grounds.npc.minestom.nameplate.NpcNameplate
import java.util.concurrent.TimeUnit
import net.kyori.adventure.text.Component
import net.minestom.server.MinecraftServer
import net.minestom.server.coordinate.Pos
import net.minestom.server.coordinate.Vec
import net.minestom.server.entity.MetadataDef
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta.BillboardConstraints
import net.minestom.server.entity.metadata.display.TextDisplayMeta
import net.minestom.server.event.instance.RemoveEntityFromInstanceEvent
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NpcNameplateTest {
    private fun label(fixture: RendererFixture) =
        NpcNameplate(Component.text("Guide")) {
                it.translation = Vec(0.0, 1.0, 0.0)
                it.billboardRenderConstraints = BillboardConstraints.VERTICAL
            }
            .also { it.setInstance(fixture.instance, Pos(0.0, 42.0, 0.0)).join() }

    @Test
    fun `pose and translation reject invalid parameters without reserving the viewer`() {
        MinecraftServer.init()
        RendererFixture().use { fixture ->
            val player = fixture.player(Pos(0.0, 42.0, 0.0))
            val label = label(fixture)
            player.connection.packets.clear()
            for (invalid in
                listOf(
                    Vec(Double.NaN, 0.0, 0.0),
                    Vec(0.0, Double.POSITIVE_INFINITY, 0.0),
                    Vec(0.0, 0.0, Double.NEGATIVE_INFINITY),
                )) {
                assertThrows(IllegalArgumentException::class.java) {
                    label.translateFor(player, invalid, 0)
                }
                assertThrows(IllegalArgumentException::class.java) {
                    label.poseFor(player, invalid.asPos(), 0)
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                label.translateFor(player, Vec.ZERO, -1)
            }
            assertThrows(IllegalArgumentException::class.java) {
                label.poseFor(player, Pos.ZERO, -1)
            }
            assertThrows(IllegalArgumentException::class.java) {
                label.poseFor(player, Pos.ZERO, 0, -1)
            }
            assertThrows(IllegalArgumentException::class.java) {
                label.poseFor(player, Pos(0.0, 42.0, 0.0, Float.NaN, 0f), 0)
            }
            assertTrue(player.connection.packets.isEmpty())
            val lease = requireNotNull(label.poseFor(player, Pos(0.0, 45.0, 0.0, 90f, 0f), 5))
            assertThrows(IllegalArgumentException::class.java) { lease.update(Pos.ZERO, -1) }
            lease.close()
        }
    }

    @Test
    fun `exclusive pose keeps the entity and neighbor unchanged and returns with interpolation`() {
        MinecraftServer.init()
        RendererFixture().use { fixture ->
            val player = fixture.player(Pos(0.0, 42.0, 0.0))
            val neighbor = fixture.player(Pos(1.0, 42.0, 0.0))
            val label = label(fixture)
            player.connection.packets.clear()
            neighbor.connection.packets.clear()
            val lease = requireNotNull(label.poseFor(player, Pos(0.0, 45.0, 0.0, 90f, 0f), 5, 5))
            assertNull(label.poseFor(player, Pos.ZERO, 0))
            assertNull(label.translateFor(player, Vec.ZERO, 0))
            lease.update(Pos(0.0, 46.0, 0.0, 90f, 0f), 2)
            val moved = player.connection.packets.filterIsInstance<EntityMetaDataPacket>()
            assertEquals(2, moved.size)
            assertTrue(moved.all { it.entityId() == label.entityId })
            val metadata = moved.last().entries()
            assertEquals(
                Vec(0.0, 4.0, 0.0),
                metadata[MetadataDef.Display.TRANSLATION.index()]!!.value(),
            )
            assertEquals(
                2,
                metadata[MetadataDef.Display.TRANSFORMATION_INTERPOLATION_DURATION.index()]!!
                    .value(),
            )
            assertEquals(
                BillboardConstraints.FIXED.ordinal.toByte(),
                metadata[MetadataDef.Display.BILLBOARD_CONSTRAINTS.index()]!!.value(),
            )
            val rotation =
                metadata[MetadataDef.Display.ROTATION_LEFT.index()]!!.value() as FloatArray
            assertArrayEquals(floatArrayOf(0f, -0.70710677f, 0f, 0.70710677f), rotation, 0.00001f)
            lease.close()
            val restored =
                player.connection.packets.filterIsInstance<EntityMetaDataPacket>().last().entries()
            assertEquals(
                Vec(0.0, 1.0, 0.0),
                restored[MetadataDef.Display.TRANSLATION.index()]!!.value(),
            )
            assertEquals(
                5,
                restored[MetadataDef.Display.TRANSFORMATION_INTERPOLATION_DURATION.index()]!!
                    .value(),
            )
            assertEquals(
                BillboardConstraints.VERTICAL.ordinal.toByte(),
                restored[MetadataDef.Display.BILLBOARD_CONSTRAINTS.index()]!!.value(),
            )
            val count = player.connection.packets.size
            lease.close()
            lease.update(Pos.ZERO, 0)
            assertEquals(count, player.connection.packets.size)
            assertTrue(neighbor.connection.packets.isEmpty())
            assertEquals(Vec(0.0, 1.0, 0.0), (label.entityMeta as TextDisplayMeta).translation)
            requireNotNull(label.translateFor(player, Vec(0.0, 2.0, 0.0), 3)).close()
        }
    }

    @Test
    fun `audience refresh and hide are connection specific and closing hide is idempotent`() {
        MinecraftServer.init()
        RendererFixture().use { fixture ->
            val player = fixture.player(Pos(0.0, 42.0, 0.0))
            val neighbor = fixture.player(Pos(1.0, 42.0, 0.0))
            val label = label(fixture)
            var ready = false
            label.setAudience { it === neighbor || ready }
            assertFalse(player in label.viewers)
            assertNull(label.poseFor(player, Pos.ZERO, 0))
            ready = true
            label.refreshAudience()
            assertTrue(player in label.viewers)
            val hide = requireNotNull(label.hideFor(player))
            assertNull(label.hideFor(player))
            assertFalse(player in label.viewers)
            assertTrue(neighbor in label.viewers)
            hide.close()
            hide.close()
            assertTrue(player in label.viewers)
        }
    }

    @Test
    fun `instance departure invalidates old leases before the same connection returns`() {
        MinecraftServer.init()
        RendererFixture().use { fixture ->
            RendererFixture().use { destination ->
                val player = fixture.player(Pos(0.0, 42.0, 0.0))
                val label = label(fixture)
                val oldPose = requireNotNull(label.poseFor(player, Pos(0.0, 45.0, 0.0), 0))
                val oldHide = requireNotNull(label.hideFor(player))
                switchInstance(player, destination, fixture)
                switchInstance(player, fixture, destination)
                assertTrue(player in label.viewers)
                val current = requireNotNull(label.poseFor(player, Pos(0.0, 45.0, 0.0), 0))
                val currentHide = requireNotNull(label.hideFor(player))
                player.connection.packets.clear()
                oldPose.close()
                oldHide.close()
                assertFalse(player in label.viewers)
                currentHide.close()
                player.connection.packets.clear()
                oldPose.update(Pos(0.0, 47.0, 0.0), 0)
                assertTrue(player.connection.packets.isEmpty())
                assertNull(label.translateFor(player, Vec.ZERO, 0))
                current.close()
                requireNotNull(label.translateFor(player, Vec.ZERO, 0)).close()
            }
        }
    }

    @Test
    fun `reconnect and removed label never receive writes from stale leases`() {
        MinecraftServer.init()
        RendererFixture().use { fixture ->
            val old = fixture.player(Pos(0.0, 42.0, 0.0))
            val label = label(fixture)
            val pose = requireNotNull(label.poseFor(old, Pos(0.0, 45.0, 0.0), 0))
            val hide = requireNotNull(label.hideFor(old))
            old.remove()
            val replacement = fixture.player(Pos(0.0, 42.0, 0.0), old.uuid)
            assertTrue(replacement in label.viewers)
            val current = requireNotNull(label.poseFor(replacement, Pos(0.0, 44.0, 0.0), 0))
            old.connection.packets.clear()
            replacement.connection.packets.clear()
            pose.update(Pos.ZERO, 0)
            pose.close()
            hide.close()
            assertTrue(old.connection.packets.isEmpty())
            assertTrue(replacement.connection.packets.isEmpty())
            label.remove()
            replacement.connection.packets.clear()
            current.update(Pos.ZERO, 0)
            current.close()
            assertTrue(replacement.connection.packets.isEmpty())
            assertNull(label.hideFor(replacement))
            assertNull(label.poseFor(replacement, Pos.ZERO, 0))
        }
    }

    @Test
    fun `pose survives tracking reentry without leaking its transform to a neighbor`() {
        MinecraftServer.init()
        RendererFixture().use { fixture ->
            val player = fixture.player(Pos(0.0, 42.0, 0.0))
            val neighbor = fixture.player(Pos(1.0, 42.0, 0.0))
            val label = label(fixture)
            val lease = requireNotNull(label.poseFor(player, Pos(0.0, 45.0, 0.0), 5))
            player.teleport(Pos(200.0, 42.0, 0.0)).join()
            assertFalse(player in label.viewers)
            lease.update(Pos(0.0, 46.0, 0.0), 0)
            player.connection.packets.clear()
            neighbor.connection.packets.clear()
            player.teleport(Pos(0.0, 42.0, 0.0)).join()
            assertTrue(player in label.viewers)
            val metadata =
                player.connection.packets
                    .filterIsInstance<EntityMetaDataPacket>()
                    .last { it.entityId() == label.entityId }
                    .entries()
            assertEquals(
                Vec(0.0, 4.0, 0.0),
                metadata[MetadataDef.Display.TRANSLATION.index()]!!.value(),
            )
            assertTrue(
                neighbor.connection.packets.filterIsInstance<EntityMetaDataPacket>().none {
                    it.entityId() == label.entityId
                }
            )
            lease.close()
        }
    }

    @Test
    fun `label move and removal detach departure cleanup from the previous instance`() {
        MinecraftServer.init()
        RendererFixture().use { fixture ->
            RendererFixture().use { destination ->
                assertFalse(
                    fixture.instance
                        .eventNode()
                        .hasListener(RemoveEntityFromInstanceEvent::class.java)
                )
                val label = label(fixture)
                assertTrue(
                    fixture.instance
                        .eventNode()
                        .hasListener(RemoveEntityFromInstanceEvent::class.java)
                )
                label.setInstance(destination.instance, Pos(0.0, 42.0, 0.0)).join()
                assertFalse(
                    fixture.instance
                        .eventNode()
                        .hasListener(RemoveEntityFromInstanceEvent::class.java)
                )
                assertTrue(
                    destination.instance
                        .eventNode()
                        .hasListener(RemoveEntityFromInstanceEvent::class.java)
                )
                label.remove()
                assertFalse(
                    destination.instance
                        .eventNode()
                        .hasListener(RemoveEntityFromInstanceEvent::class.java)
                )
            }
        }
    }

    private fun switchInstance(
        player: TestPlayer,
        destination: RendererFixture,
        source: RendererFixture,
    ) {
        val future = player.setInstance(destination.instance, Pos(0.0, 42.0, 0.0))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!future.isDone && System.nanoTime() < deadline) {
            MinecraftServer.getSchedulerManager().process()
            destination.instance.tick(0)
            source.instance.tick(0)
            Thread.yield()
        }
        future.get(1, TimeUnit.SECONDS)
    }
}
