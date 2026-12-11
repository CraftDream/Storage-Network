package com.lothrazar.storagenetwork.api;

import java.util.List;
import com.lothrazar.storagenetwork.capability.handler.ItemStackMatcher;
import net.minecraft.world.item.ItemStack;

/**
 * A uniform view over "some set of networks". A single {@link net.minecraft.world.level.block.entity.BlockEntity}
 * Main implements it for one network; {@link com.lothrazar.storagenetwork.block.main.GlobalNetwork}
 * implements it as the aggregate of every registered network (across dimensions) so remotes can be
 * used without binding and always see the combined contents.
 */
public interface NetworkAccess {

  List<ItemStack> getStacks();

  List<ItemStack> getSortedStacks();

  int getAmount(ItemStackMatcher filter);

  ItemStack request(ItemStackMatcher matcher, int size, boolean simulate);

  int insertStack(ItemStack stack, boolean simulate);

  void tidy();
}
