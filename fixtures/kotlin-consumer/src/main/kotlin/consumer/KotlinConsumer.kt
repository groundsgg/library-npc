package consumer

import gg.grounds.npc.core.animation.NpcPoseSampler
import gg.grounds.npc.core.math.NpcVector3
import gg.grounds.npc.core.model.NpcBounds
import gg.grounds.npc.core.model.NpcModel
import gg.grounds.npc.core.model.NpcPart
import gg.grounds.npc.minestom.*
import gg.grounds.npc.minestom.NpcHandle
import gg.grounds.npc.minestom.presentation.NpcPresentationOptions
import gg.grounds.npc.minestom.presentation.NpcPresentationResult
import java.util.concurrent.CompletionStage
import net.minestom.server.entity.Player

fun gesture(parent: NpcHandle, player: Player): CompletionStage<Void> {
    val start = parent.preparePresentation(NpcPresentationOptions.builder(player).build())
    return start.ready().thenCompose { result ->
        when (result) {
            is NpcPresentationResult.Ready ->
                result.handle
                    .publish()
                    .thenCompose { result.handle.applyHeadLook(20.0, -10.0) }
                    .handle { _, failure ->
                        start.cancel().thenCompose {
                            if (failure == null)
                                java.util.concurrent.CompletableFuture.completedFuture<Void>(null)
                            else java.util.concurrent.CompletableFuture.failedFuture<Void>(failure)
                        }
                    }
                    .thenCompose { it }
            is NpcPresentationResult.Rejected -> start.cancel()
        }
    }
}

fun nameplate(player: Player) {
    val label =
        gg.grounds.npc.minestom.nameplate.NpcNameplate(
            net.kyori.adventure.text.Component.text("Guide")
        ) {
            it.lineWidth = 160
        }
    label.setAudience { it === player }
    label.refreshAudience()
    label.hideFor(player)?.use {}
    label.translateFor(player, net.minestom.server.coordinate.Vec.ZERO, 5)?.use {}
    label.poseFor(player, net.minestom.server.coordinate.Pos.ZERO, 5, 5)?.use {
        it.update(net.minestom.server.coordinate.Pos.ZERO, 0)
    }
}

fun main() {
    listOf(
            "npc-core" to NpcModel::class.java,
            "npc-minestom" to gg.grounds.npc.minestom.NpcRenderer::class.java,
        )
        .forEach { (module, type) ->
            val path = java.nio.file.Path.of(type.protectionDomain.codeSource.location.toURI())
            println("NPC_ORIGIN $module $path")
        }

    val model =
        NpcModel(
            "example:kotlin",
            NpcBounds(NpcVector3.ZERO, NpcVector3.ONE),
            emptyList(),
            listOf(
                NpcPart(null, "example:cube", NpcVector3.ZERO, NpcVector3.ZERO, NpcVector3.ZERO)
            ),
            emptyMap(),
            emptyMap(),
        )
    check(NpcPoseSampler.sample(model, null, 0.0).parts.size == 1)
    println("Kotlin consumer OK: ${model.id}")
}
