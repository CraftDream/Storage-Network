package com.lothrazar.storagenetwork.block.main;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.lothrazar.storagenetwork.StorageNetworkMod;
import com.lothrazar.storagenetwork.api.DimPos;
import com.lothrazar.storagenetwork.api.NetworkAccess;
import com.lothrazar.storagenetwork.capability.handler.ItemStackMatcher;
import com.lothrazar.storagenetwork.util.UtilInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.items.ItemHandlerHelper;

/**
 * Aggregate of every registered main network, used by remote terminals so they no longer need to be
 * bound: the remote simply sees the sum of every network's contents (across dimensions).
 *
 * It also force-loads the chunks of each network's controller and every connected inventory (the
 * player chose "keep all networks permanently loaded"), so remote contents are always reachable.
 */
public class GlobalNetwork implements NetworkAccess {

  private static final GlobalNetwork INSTANCE = new GlobalNetwork();

  public static GlobalNetwork get() {
    return INSTANCE;
  }

  private final Set<TileMain> nets = new HashSet<>();
  private final Map<TileMain, Map<ServerLevel, Set<Long>>> forced = new HashMap<>();
  private final List<TileMain> registrationOrder = new ArrayList<>();
  private List<ItemStack> stacksCache = null;
  private long stacksCacheAt = 0L;
  private static final long STACKS_TTL_MS = 250L;

  /** True if a load cap / force-load-off is configured (so we must keep enforcing it each refresh). */
  public boolean isLoadingPolicyActive() {
    try {
      if (StorageNetworkMod.CONFIG == null) {
        return false;
      }
      return !StorageNetworkMod.CONFIG.forceLoadAllNetworks() || StorageNetworkMod.CONFIG.maxForceLoadedNetworks() >= 0;
    }
    catch (Exception e) {
      return false;
    }
  }

  private synchronized void invalidateCache() {
    stacksCache = null;
  }

  // ------------------------------------------------------------------ registry + chunk loading
  public synchronized void register(TileMain main) {
    if (main.getLevel() == null || main.getLevel().isClientSide) {
      return;
    }
    nets.add(main);
    if (!registrationOrder.contains(main)) {
      registrationOrder.add(main);
    }
    invalidateCache();
    refreshChunks(main);
  }

  public synchronized void unregister(TileMain main) {
    releaseChunks(main);
    nets.remove(main);
    registrationOrder.remove(main);
    invalidateCache();
  }

  private List<TileMain> snapshot() {
    synchronized (this) {
      return new ArrayList<>(nets);
    }
  }

  /** Recompute which chunks must be force-loaded for this network (main + every connected inventory). */
  public synchronized void refreshChunks(TileMain main) {
    if (!(main.getLevel() instanceof ServerLevel mainLevel)) {
      return;
    }
    boolean forceAll = true;
    int cap = -1;
    try {
      if (StorageNetworkMod.CONFIG != null) {
        forceAll = StorageNetworkMod.CONFIG.forceLoadAllNetworks();
        cap = StorageNetworkMod.CONFIG.maxForceLoadedNetworks();
      }
    }
    catch (Exception e) {
      // keep defaults
    }
    if (!forceAll) {
      releaseChunks(main);
      return;
    }
    if (cap >= 0) {
      int idx = registrationOrder.indexOf(main);
      if (idx >= 0 && idx < registrationOrder.size() - cap) {
        releaseChunks(main); // beyond the cap (keep the most-recently-registered)
        return;
      }
    }
    Map<ServerLevel, Set<Long>> desired = new HashMap<>();
    addChunk(desired, mainLevel, main.getBlockPos());
    for (DimPos dp : main.getNetwork().getConnectablePositions()) {
      if (dp == null || dp.getBlockPos() == null || !(dp.getWorld() instanceof ServerLevel sl)) {
        continue;
      }
      addChunk(desired, sl, dp.getBlockPos());
    }
    Map<ServerLevel, Set<Long>> prev = forced.getOrDefault(main, Collections.emptyMap());
    for (Map.Entry<ServerLevel, Set<Long>> e : prev.entrySet()) {
      Set<Long> want = desired.getOrDefault(e.getKey(), Collections.emptySet());
      for (Long c : e.getValue()) {
        if (!want.contains(c)) {
          setForce(e.getKey(), main.getBlockPos(), c, false);
        }
      }
    }
    for (Map.Entry<ServerLevel, Set<Long>> e : desired.entrySet()) {
      Set<Long> had = prev.getOrDefault(e.getKey(), Collections.emptySet());
      for (Long c : e.getValue()) {
        if (!had.contains(c)) {
          setForce(e.getKey(), main.getBlockPos(), c, true);
        }
      }
    }
    forced.put(main, desired);
  }

  private void releaseChunks(TileMain main) {
    Map<ServerLevel, Set<Long>> prev = forced.remove(main);
    if (prev != null) {
      for (Map.Entry<ServerLevel, Set<Long>> e : prev.entrySet()) {
        for (Long c : e.getValue()) {
          setForce(e.getKey(), main.getBlockPos(), c, false);
        }
      }
    }
  }

  private static void addChunk(Map<ServerLevel, Set<Long>> map, ServerLevel level, BlockPos pos) {
    long key = ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
    map.computeIfAbsent(level, k -> new HashSet<>()).add(key);
  }

  private static void setForce(ServerLevel level, BlockPos owner, long chunkLong, boolean add) {
    try {
      ForgeChunkManager.forceChunk(level, StorageNetworkMod.MODID, owner, ChunkPos.getX(chunkLong), ChunkPos.getZ(chunkLong), add, true);
    }
    catch (Exception e) {
      StorageNetworkMod.LOGGER.error("forceChunk failed", e);
    }
  }

  // ------------------------------------------------------------------ aggregate contents
  @Override
  public List<ItemStack> getStacks() {
    long now = System.currentTimeMillis();
    synchronized (this) {
      if (stacksCache != null && (now - stacksCacheAt) < STACKS_TTL_MS) {
        return copyOf(stacksCache);
      }
    }
    Map<String, ItemStack> merged = new LinkedHashMap<>();
    for (TileMain main : snapshot()) {
      for (ItemStack stack : main.getNetwork().getStacks()) {
        if (stack == null || stack.isEmpty()) {
          continue;
        }
        String key = UtilInventory.getStackKey(stack) + "|" + (stack.getTag() == null ? "" : stack.getTag().toString());
        ItemStack existing = merged.get(key);
        if (existing == null) {
          merged.put(key, stack.copy());
        }
        else {
          existing.grow(stack.getCount());
        }
      }
    }
    List<ItemStack> result = new ArrayList<>(merged.values());
    synchronized (this) {
      stacksCache = copyOf(result);
      stacksCacheAt = now;
    }
    return result;
  }

  private static List<ItemStack> copyOf(List<ItemStack> in) {
    List<ItemStack> out = new ArrayList<>(in.size());
    for (ItemStack s : in) {
      out.add(s.copy());
    }
    return out;
  }

  @Override
  public List<ItemStack> getSortedStacks() {
    return getStacks();
  }

  @Override
  public int getAmount(ItemStackMatcher filter) {
    int total = 0;
    for (TileMain main : snapshot()) {
      total += main.getNetwork().getAmount(filter);
    }
    return total;
  }

  @Override
  public ItemStack request(ItemStackMatcher matcher, int size, boolean simulate) {
    ItemStack result = ItemStack.EMPTY;
    ItemStackMatcher used = matcher;
    int remaining = size;
    for (TileMain main : snapshot()) {
      if (remaining <= 0) {
        break;
      }
      ItemStack part = main.getNetwork().request(used, remaining, simulate);
      if (part.isEmpty()) {
        continue;
      }
      if (result.isEmpty()) {
        result = part.copy();
        // Lock onto this exact item+NBT so later networks can only contribute the SAME stack.
        used = new ItemStackMatcher(result.copy(), matcher.isOre(), true);
      }
      else if (ItemStack.isSameItemSameTags(result, part)) {
        result.grow(part.getCount());
      }
      else {
        // Should not happen after narrowing; put the extracted stack back so nothing is lost.
        main.getNetwork().insertStack(part.copy(), false);
        continue;
      }
      remaining -= part.getCount();
    }
    if (!simulate) {
      invalidateCache();
    }
    return result;
  }

  @Override
  public int insertStack(ItemStack stack, boolean simulate) {
    int remaining = stack.getCount();
    for (TileMain main : snapshot()) {
      if (remaining <= 0) {
        break;
      }
      ItemStack attempt = ItemHandlerHelper.copyStackWithSize(stack, remaining);
      remaining = main.getNetwork().insertStack(attempt, simulate);
    }
    if (!simulate) {
      invalidateCache();
    }
    return remaining;
  }

  @Override
  public void tidy() {
    for (TileMain main : snapshot()) {
      main.getNetwork().tidyNetwork();
    }
    invalidateCache();
  }
}
