package com.lothrazar.storagenetwork.network;

import java.util.List;
import java.util.function.Supplier;
import com.google.common.collect.Lists;
import com.lothrazar.storagenetwork.api.IGuiNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;

/**
 * Refresh the current screen with large data set of stacks.
 *
 * Used by Containers displaying network inventory as well as most other packets that perform small actions
 *
 * Wire format is compact on purpose: an ItemStack is sent as registry id + count + optional tag.
 * The previous version wrote a full CompoundTag per stack (item id, Count, tag round trip), which
 * is several times the bytes and forces the client to parse one NBT compound per entry - that is
 * what stalled the game for a moment every time a big network refreshed the GUI.
 */
public class StackRefreshClientMessage {

  private final int size;
  private final int csize;
  private final List<ItemStack> stacks;
  private final List<ItemStack> craftableStacks;

  public StackRefreshClientMessage(List<ItemStack> stacks, List<ItemStack> craftableStacks) {
    super();
    this.stacks = stacks;
    this.craftableStacks = craftableStacks;
    size = stacks.size();
    csize = craftableStacks.size();
  }

  public static void handle(StackRefreshClientMessage message, Supplier<NetworkEvent.Context> ctx) {
    ctx.get().enqueueWork(() -> {
      Minecraft mc = Minecraft.getInstance();
      if (mc.screen instanceof IGuiNetwork) {
        IGuiNetwork gui = (IGuiNetwork) mc.screen;
        gui.setStacks(message.stacks);
      }
      // Feed the same list to the open container so the recipe book can count network items as craftable.
      if (mc.player != null && mc.player.containerMenu instanceof com.lothrazar.storagenetwork.gui.ContainerNetwork cn) {
        cn.setClientNetworkStacks(message.stacks);
      }
    });
    ctx.get().setPacketHandled(true);
  }

  public static void encode(StackRefreshClientMessage msg, FriendlyByteBuf buf) {
    buf.writeVarInt(msg.size);
    buf.writeVarInt(msg.csize);
    writeStacks(buf, msg.stacks);
    writeStacks(buf, msg.craftableStacks);
  }

  public static StackRefreshClientMessage decode(FriendlyByteBuf buf) {
    int size = buf.readVarInt();
    int csize = buf.readVarInt();
    List<ItemStack> stacks = readStacks(buf, size);
    List<ItemStack> craftableStacks = readStacks(buf, csize);
    return new StackRefreshClientMessage(stacks, craftableStacks);
  }

  private static void writeStacks(FriendlyByteBuf buf, List<ItemStack> stacks) {
    for (ItemStack stack : stacks) {
      if (stack == null || stack.isEmpty()) {
        buf.writeVarInt(0);
        buf.writeVarInt(0);
        buf.writeNbt(null);
        continue;
      }
      buf.writeVarInt(Item.getId(stack.getItem()));
      buf.writeVarInt(stack.getCount());
      buf.writeNbt(stack.getTag());
    }
  }

  private static List<ItemStack> readStacks(FriendlyByteBuf buf, int count) {
    List<ItemStack> out = Lists.newArrayListWithCapacity(count);
    for (int i = 0; i < count; i++) {
      int id = buf.readVarInt();
      int amount = buf.readVarInt();
      CompoundTag tag = buf.readNbt();
      if (id <= 0) {
        out.add(ItemStack.EMPTY);
        continue;
      }
      ItemStack stack = new ItemStack(Item.byId(id), amount);
      if (tag != null) {
        stack.setTag(tag);
      }
      out.add(stack);
    }
    return out;
  }
}
