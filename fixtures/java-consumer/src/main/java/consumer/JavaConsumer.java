package consumer;

import gg.grounds.npc.core.animation.NpcPoseSampler;
import gg.grounds.npc.core.math.NpcTransform;
import gg.grounds.npc.core.math.NpcVector3;
import gg.grounds.npc.core.model.NpcBounds;
import gg.grounds.npc.core.model.NpcModel;
import gg.grounds.npc.core.model.NpcPart;
import gg.grounds.npc.minestom.*;
import gg.grounds.npc.minestom.NpcHandle;
import gg.grounds.npc.minestom.presentation.NpcPresentationHandle;
import gg.grounds.npc.minestom.presentation.NpcPresentationOptions;
import gg.grounds.npc.minestom.presentation.NpcPresentationResult;
import gg.grounds.npc.minestom.presentation.NpcPresentationStart;
import gg.grounds.npc.minestom.transform.NpcRenderTransform;
import java.util.*;

public final class JavaConsumer {
  // Compiled against Maven artifacts, with no composite or implementation imports.
  public static java.util.concurrent.CompletionStage<Void> gesture(
      NpcHandle parent, net.minestom.server.entity.Player player) {
    NpcPresentationStart start =
        parent.preparePresentation(NpcPresentationOptions.builder(player).build());
    return start
        .ready()
        .thenCompose(
            result -> {
              if (!(result instanceof NpcPresentationResult.Ready ready)) return start.cancel();
              NpcPresentationHandle handle = ready.getHandle();
              return handle
                  .publish()
                  .thenCompose(v -> handle.playClip("wave"))
                  .thenCompose(v -> handle.followSharedHeadLook())
                  .handle(
                      (v, error) ->
                          start
                              .cancel()
                              .thenCompose(
                                  ignored ->
                                      error == null
                                          ? java.util.concurrent.CompletableFuture
                                              .<Void>completedFuture(null)
                                          : java.util.concurrent.CompletableFuture
                                              .<Void>failedFuture(error)))
                  .thenCompose(next -> next);
            });
  }

  public static void nameplate(net.minestom.server.entity.Player player) throws Exception {
    var label =
        new gg.grounds.npc.minestom.nameplate.NpcNameplate(
            net.kyori.adventure.text.Component.text("Guide"), meta -> meta.setLineWidth(160));
    label.setAudience(viewer -> viewer == player);
    label.refreshAudience();
    try (var hidden = label.hideFor(player);
        var translated = label.translateFor(player, net.minestom.server.coordinate.Vec.ZERO, 5);
        var pose = label.poseFor(player, net.minestom.server.coordinate.Pos.ZERO, 5, 5)) {
      if (pose != null) pose.update(net.minestom.server.coordinate.Pos.ZERO, 0);
    }
    var plain =
        new gg.grounds.npc.minestom.nameplate.NpcNameplate(
            net.kyori.adventure.text.Component.text("Guide"));
    try (var pose = plain.poseFor(player, net.minestom.server.coordinate.Pos.ZERO, 0)) {}
  }

  public static void main(String[] args) {
    origin("npc-core", NpcModel.class);
    origin("npc-minestom", gg.grounds.npc.minestom.NpcRenderer.class);
    var model =
        new NpcModel(
            "example:java",
            new NpcBounds(NpcVector3.ZERO, NpcVector3.ONE),
            List.of(),
            List.of(
                new NpcPart(
                    null,
                    "example:cube",
                    NpcVector3.ZERO,
                    NpcVector3.ZERO,
                    NpcVector3.ZERO,
                    NpcVector3.ONE)),
            Map.of(),
            Map.of());
    if (NpcPoseSampler.sample(model, null, 0.0).getParts().size() != 1) throw new AssertionError();
    var root = new NpcRenderTransform(new NpcTransform(NpcVector3.ZERO), null);
    if (!root.getRoot().getPosition().equals(NpcVector3.ZERO)) throw new AssertionError();
    System.out.println("Java consumer OK: " + model.getId());
  }

  private static void origin(String module, Class<?> type) {
    try {
      var path =
          java.nio.file.Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
      System.out.println("NPC_ORIGIN " + module + " " + path);
    } catch (java.net.URISyntaxException error) {
      throw new IllegalStateException(error);
    }
  }
}
