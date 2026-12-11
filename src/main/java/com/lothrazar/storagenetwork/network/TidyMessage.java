package com.lothrazar.storagenetwork.network;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import com.lothrazar.storagenetwork.block.main.TileMain;
import com.lothrazar.storagenetwork.gui.ContainerNetwork;
import com.lothrazar.storagenetwork.registry.PacketRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

/**
 * One-click "tidy / merge scattered stacks" request from the terminal GUI.
 */
public class TidyMessage {

  public TidyMessage() {}

  public static void handle(TidyMessage message, Supplier<NetworkEvent.Context> ctx) {
    ctx.get().enqueueWork(() -> {
      ServerPlayer player = ctx.get().getSender();
      if (!(player.containerMenu instanceof ContainerNetwork)) {
        return;
      }
      com.lothrazar.storagenetwork.api.NetworkAccess root = ((ContainerNetwork) player.containerMenu).getNet();
      if (root == null) {
        return;
      }
      root.tidy();
      List<ItemStack> list = root.getStacks();
      PacketRegistry.INSTANCE.sendTo(new StackRefreshClientMessage(list, new ArrayList<>()),
          player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
      player.containerMenu.broadcastChanges();
    });
    ctx.get().setPacketHandled(true);
  }

  public static void encode(TidyMessage msg, FriendlyByteBuf buf) {}

  public static TidyMessage decode(FriendlyByteBuf buf) {
    return new TidyMessage();
  }
}
