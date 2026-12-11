package com.lothrazar.storagenetwork.util;

import org.apache.commons.lang3.tuple.Triple;
import com.lothrazar.storagenetwork.StorageNetworkMod;
import com.lothrazar.storagenetwork.api.DimPos;
import com.lothrazar.storagenetwork.block.main.TileMain;
import com.lothrazar.storagenetwork.registry.ConfigRegistry;
import com.lothrazar.storagenetwork.registry.SsnRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.network.NetworkHooks;

public class UtilRemote {

  public static void searchAndOpen(ServerPlayer player, ServerLevel serverWorld) {
    //TODO: search for data tag? or for a list?
    Triple<String, Integer, ItemStack> searchResult = UtilInventory.getCurioRemote(player, SsnRegistry.Items.CRAFTING_REMOTE.get());
    ItemStack curioRemote = searchResult.getRight();
    if (!curioRemote.isEmpty()) {
      UtilRemote.openRemote(serverWorld, player, curioRemote, SsnRegistry.Items.CRAFTING_REMOTE.get());
    }
    else { //crafting is the upgrade, so otherwise do regular 
      searchResult = UtilInventory.getCurioRemote(player, SsnRegistry.Items.INVENTORY_REMOTE.get());
      curioRemote = searchResult.getRight();
      if (!curioRemote.isEmpty()) {
        UtilRemote.openRemote(serverWorld, player, curioRemote, SsnRegistry.Items.INVENTORY_REMOTE.get());
      }
      else {
        //TODO: refactor this to be much smarter this nested stuff is terrible
        searchResult = UtilInventory.getCurioRemote(player, SsnRegistry.Items.EXPANDED_REMOTE.get());
        curioRemote = searchResult.getRight();
        if (!curioRemote.isEmpty()) {
          UtilRemote.openRemote(serverWorld, player, curioRemote, SsnRegistry.Items.EXPANDED_REMOTE.get());
        }
      }
    }
  }

  @SuppressWarnings("deprecation")
  public static boolean openRemote(Level world, Player player, ItemStack itemStackIn, MenuProvider theRemoteItem) {
    if (world.isClientSide) {
      return false;
    }
    // Remotes are no longer bound to a single network: they open the global aggregate of every
    // network (see GlobalNetwork), so there is no DimPos / range / chunk-loaded check to do here.
    NetworkHooks.openScreen((ServerPlayer) player, theRemoteItem);
    return true;
  }
}
