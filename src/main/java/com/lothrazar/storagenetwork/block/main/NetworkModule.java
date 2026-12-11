package com.lothrazar.storagenetwork.block.main;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.google.common.collect.Lists;
import com.lothrazar.storagenetwork.StorageNetworkMod;
import com.lothrazar.storagenetwork.api.DimPos;
import com.lothrazar.storagenetwork.api.EnumStorageDirection;
import com.lothrazar.storagenetwork.api.IConnectable;
import com.lothrazar.storagenetwork.api.IConnectableLink;
import com.lothrazar.storagenetwork.api.IItemStackMatcher;
import com.lothrazar.storagenetwork.capability.handler.ItemStackMatcher;
import com.lothrazar.storagenetwork.registry.StorageNetworkCapabilities;
import com.lothrazar.storagenetwork.util.Batch;
import com.lothrazar.storagenetwork.util.RequestBatch;
import com.lothrazar.storagenetwork.util.StackProvider;
import com.lothrazar.storagenetwork.util.UtilInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraftforge.items.ItemHandlerHelper;

/**
 * Responsible for network connection list, cache, requests and single inserts.
 * 
 * Not responsible for processing, import cables, or export cables
 * 
 * @author lothr
 *
 */
public class NetworkModule {

  NetworkCache ch = new NetworkCache();
  private Set<DimPos> connectables = new HashSet<>();
  private boolean shouldRefresh = true;
  // resolved capabilities are stable objects: cache them until the network topology is
  // invalidated, instead of re-resolving a capability + re-sorting for every single
  // getStacks/getAmount/insert/request call (a click used to do that 3+ times).
  private Set<IConnectableLink> cachedStorage = null;
  private List<IConnectableLink> cachedSortedStorage = null;
  // insert fast-path: remember which storage last took a new stack of an item, so repeated inserts
  // (auto-import every tick) top that stack up in O(1) instead of scanning all storages twice.
  private final java.util.Map<String, DimPos> topUpCache = new java.util.HashMap<>();
  // per-network getStacks cache (short TTL + invalidated on any change through this module)
  private List<ItemStack> stacksCacheFiltered = null;
  private long stacksCacheFilteredAt = 0L;
  private List<ItemStack> stacksCacheUnfiltered = null;
  private long stacksCacheUnfilteredAt = 0L;
  private List<ItemStack> stacksCacheSorted = null;
  private long stacksCacheSortedAt = 0L;
  private static final long NET_STACKS_TTL_MS = 100L;
  // per-tick capability queries used to re-resolve every connectable's block entity + capabilities
  // each tick. Cache them and rebuild only on network refresh (~once a second / on topology change).
  private Set<IConnectable> cachedConnectableSet = null;
  private final java.util.Map<DimPos, com.lothrazar.storagenetwork.api.IConnectableItemProcessing> procCapCache = new java.util.HashMap<>();
  private final java.util.Map<DimPos, com.lothrazar.storagenetwork.api.IConnectableItemAutoIO> ioCapCache = new java.util.HashMap<>();

  /**
   * gets list of validated connected nodes, ignoring content or subtype
   * 
   * used by main block -> Import and Export cable
   * 
   * @return
   */
  /** Raw connectable positions (for chunk force-loading). */
  public Set<DimPos> getConnectablePositions() {
    return new HashSet<>(connectables);
  }

  public Set<IConnectable> getConnectables() {    Set<DimPos> positions = new HashSet<>(connectables);
    Set<IConnectable> result = new HashSet<>();
    for (DimPos pos : positions) {
      if (!pos.isLoaded()) {
        continue;
      }
      BlockEntity tileEntity = pos.getTileEntity(BlockEntity.class);
      if (tileEntity == null) {
        continue;
      }
      IConnectable cap = tileEntity.getCapability(StorageNetworkCapabilities.CONNECTABLE_CAPABILITY, null).orElse(null);
      if (cap == null) {
        StorageNetworkMod.LOGGER.info("Somehow stored a dimpos that is not connectable... Skipping " + pos);
        continue;
      }
      result.add(cap);
    }
    return result;
  }

  public List<ItemStack> getStacks() {
    return getStacks(true);
  }

  /**
   * returns huge unsorted list of stacks
   * 
   * respects local node filter settings
   * 
   * @return
   */
  public List<ItemStack> getStacks(boolean isFiltered) {
    long now = System.currentTimeMillis();
    List<ItemStack> cached = isFiltered ? stacksCacheFiltered : stacksCacheUnfiltered;
    long at = isFiltered ? stacksCacheFilteredAt : stacksCacheUnfilteredAt;
    if (cached != null && (now - at) < NET_STACKS_TTL_MS) {
      return copyStacks(cached);
    }
    selfValidate();
    List<ItemStack> result = Lists.newArrayList();
    try {
      result = collectStacks(getConnectableStorage(), isFiltered);
    }
    catch (Exception e) {
      StorageNetworkMod.LOGGER.info("3rd party storage mod has an error", e);
    }
    if (isFiltered) {
      stacksCacheFiltered = copyStacks(result);
      stacksCacheFilteredAt = now;
    }
    else {
      stacksCacheUnfiltered = copyStacks(result);
      stacksCacheUnfilteredAt = now;
    }
    return result;
  }

  private static List<ItemStack> copyStacks(List<ItemStack> in) {
    List<ItemStack> out = Lists.newArrayList();
    for (ItemStack s : in) {
      out.add(s.copy());
    }
    return out;
  }

  private void invalidateStacksCache() {
    stacksCacheFiltered = null;
    stacksCacheUnfiltered = null;
    stacksCacheSorted = null;
  }

  private static String itemKey(ItemStack s) {
    return UtilInventory.getStackKey(s) + "|" + (s.getTag() == null ? "" : s.getTag().toString());
  }

  /**
   * Merges every stored stack into one list per item type.
   *
   * The old version scanned the whole result list for every single stack
   * (O(slots x itemTypes), each step a full NBT compare), which is what made big networks
   * stall the server tick. Now stacks are bucketed by Item first, so only equal-item
   * candidates are compared.
   */
  private List<ItemStack> collectStacks(Collection<IConnectableLink> storages, boolean isFiltered) {
    List<ItemStack> stacks = Lists.newArrayList();
    Map<Item, List<ItemStack>> buckets = new HashMap<>();
    for (IConnectableLink storage : storages) {
      for (ItemStack stack : storage.getStoredStacks(isFiltered)) {
        if (stack == null || stack.isEmpty()) {
          continue;
        }
        List<ItemStack> bucket = buckets.computeIfAbsent(stack.getItem(), k -> new ArrayList<>());
        boolean merged = false;
        for (ItemStack existing : bucket) {
          if (ItemHandlerHelper.canItemStacksStack(stack, existing)) {
            existing.setCount(existing.getCount() + stack.getCount());
            merged = true;
            break;
          }
        }
        if (!merged) {
          bucket.add(stack);
          stacks.add(stack);
        }
      }
    }
    return stacks;
  }

  /**
   * get sorted list of network contents. used by screen containers.
   * 
   * Nodes are sorted by priority, as well as relying on the capability, see IConenctableLink::getStoredStacks
   * 
   * respects local node filter settings
   * 
   * use getStacks() instead if no sort is needed
   * 
   * @return
   */
  public List<ItemStack> getSortedStacks() {
    long now = System.currentTimeMillis();
    if (stacksCacheSorted != null && (now - stacksCacheSortedAt) < NET_STACKS_TTL_MS) {
      return copyStacks(stacksCacheSorted);
    }
    selfValidate();
    boolean isFiltered = true;
    List<ItemStack> result = Lists.newArrayList();
    try {
      result = collectStacks(getSortedConnectableStorage(), isFiltered);
    }
    catch (Exception e) {
      StorageNetworkMod.LOGGER.info("3rd party storage mod has an error", e);
    }
    stacksCacheSorted = copyStacks(result);
    stacksCacheSortedAt = now;
    return result;
  }

  /**
   * 
   * @param filter
   *          for the itemstack request
   * @return totalCount of how much the network contains that match this filter
   */
  public int getAmount(ItemStackMatcher filter) {
    if (filter == null) {
      return 0;
    }
    int totalCount = 0;
    try {
      // walk the storages directly: building and merging the full stack list just to add
      // up counts was pure overhead on big networks
      for (IConnectableLink storage : getConnectableStorage()) {
        for (ItemStack stack : storage.getStoredStacks(true)) {
          if (stack == null || stack.isEmpty() || !filter.match(stack)) {
            continue;
          }
          totalCount += stack.getCount();
        }
      }
    }
    catch (Exception e) {
      StorageNetworkMod.LOGGER.info("3rd party storage mod has an error", e);
    }
    return totalCount;
  }

  /**
   * Perform refresh (regardless of shouldRefresh flag) and reset the flag back to off
   * 
   * @param masterPos
   */
  public void doRefresh(DimPos masterPos) {
    try {
      this.connectables = this.getConnectables(masterPos);
      this.shouldRefresh = false;
      invalidateStorageCache();
      this.topUpCache.clear();
      invalidateStacksCache();
      rebuildConnectableCaches();
      masterPos.getWorld().getChunk(masterPos.getBlockPos()).setUnsaved(true);
    }
    catch (Throwable e) {
      StorageNetworkMod.LOGGER.info("Refresh network error ", e);
    }
  }

  /**
   * @return true if a refresh was requested
   */
  public boolean shouldRefresh() {
    return this.shouldRefresh;
  }

  /** Resolve each connectable's block entity + capabilities ONCE per refresh instead of per tick. */
  private void rebuildConnectableCaches() {
    Set<IConnectable> set = new HashSet<>();
    procCapCache.clear();
    ioCapCache.clear();
    for (DimPos pos : connectables) {
      if (pos == null || !pos.isLoaded()) {
        continue;
      }
      try {
        BlockEntity be = pos.getTileEntity(BlockEntity.class);
        if (be == null) {
          continue;
        }
        IConnectable cap = be.getCapability(StorageNetworkCapabilities.CONNECTABLE_CAPABILITY, null).orElse(null);
        if (cap == null) {
          continue;
        }
        set.add(cap);
        com.lothrazar.storagenetwork.api.IConnectableItemProcessing proc = pos.getCapability(StorageNetworkCapabilities.PROCESSING_CAPABILITY, null);
        if (proc != null) {
          procCapCache.put(pos, proc);
        }
        com.lothrazar.storagenetwork.api.IConnectableItemAutoIO io = pos.getCapability(StorageNetworkCapabilities.CONNECTABLE_AUTO_IO, null);
        if (io != null) {
          ioCapCache.put(pos, io);
        }
      }
      catch (Exception e) {
        StorageNetworkMod.LOGGER.info("cap cache error " + pos, e);
      }
    }
    cachedConnectableSet = set;
  }

  /** Cached connectable set (built on refresh) for the per-tick IO loop. */
  public Set<IConnectable> getCachedConnectables() {
    if (cachedConnectableSet == null) {
      rebuildConnectableCaches();
    }
    return cachedConnectableSet;
  }

  public com.lothrazar.storagenetwork.api.IConnectableItemProcessing getProcessingCap(DimPos pos) {
    return procCapCache.get(pos);
  }

  public com.lothrazar.storagenetwork.api.IConnectableItemAutoIO getAutoIoCap(DimPos pos) {
    return ioCapCache.get(pos);
  }

  /**
   * Set it to need an update at the next possible time. Use when nodes get added/removed/updated
   * 
   */
  public void setShouldRefresh() {
    shouldRefresh = true;
    invalidateStorageCache();
  }

  private void invalidateStorageCache() {
    this.cachedStorage = null;
    this.cachedSortedStorage = null;
  }

  public int getConnectableSize() {
    return connectables == null ? 0 : connectables.size();
  }

  /**
   * 
   * @return total empty count for entire network
   */
  public int emptySlots() {
    int countEmpty = 0;
    for (IConnectableLink storage : getSortedConnectableStorage()) {
      countEmpty += storage.getEmptySlots();
    }
    return countEmpty;
  }

  /**
   * Insert contents into the network. Used by players and import cables.
   * 
   * Only able to use nodes with EnumStorageDirection.IN
   * 
   * always attempts to use the NetworkCache first, and keeps it updated
   * 
   * @param stack
   *          held by your mouse or whatever. object reference will be updated regardless of simulation
   * @param simulate
   *          true to test, false to execute
   * @return count of how many were inserted successfuly
   */
  public int insertStack(ItemStack stack, boolean simulate) {
    if (stack.isEmpty()) {
      return 0;
    }
    String key = itemKey(stack);
    List<IConnectableLink> storages = getSortedConnectableStorage();
    // Fast path (real inserts only): top up the storage that last took a new stack of this item.
    if (!simulate) {
      DimPos cached = this.topUpCache.get(key);
      if (cached != null) {
        IConnectableLink cs = cached.getCapability(StorageNetworkCapabilities.CONNECTABLE_ITEM_STORAGE_CAPABILITY, null);
        if (cs == null || !cs.getSupportedTransferDirection().match(EnumStorageDirection.IN)) {
          this.topUpCache.remove(key);
        }
        else {
          int before = stack.getCount();
          stack = cs.insertIntoExistingStacks(stack, false);
          if (stack.getCount() == before) {
            this.topUpCache.remove(key); // that stack is full now; forget it
          }
          if (stack.isEmpty()) {
            invalidateStacksCache();
            return 0;
          }
        }
      }
    }
    // Pass 1: top up existing partial stacks of the same item across the WHOLE network first, so
    // identical items consolidate into stacks that already exist instead of opening a fresh slot in
    // whichever chest happens to come first (that used to scatter them one-per-slot).
    for (IConnectableLink storage : storages) {
      try {
        if (!storage.getSupportedTransferDirection().match(EnumStorageDirection.IN)) {
          continue;
        }
        stack = storage.insertIntoExistingStacks(stack, simulate);
        if (stack.isEmpty()) {
          if (!simulate) {
            invalidateStacksCache();
          }
          return 0;
        }
      }
      catch (Exception e) {
        StorageNetworkMod.LOGGER.error("insertStack container issue", e);
      }
    }
    // Pass 2: only then open new (empty) slots for whatever is left.
    for (IConnectableLink storage : storages) {
      try {
        if (!storage.getSupportedTransferDirection().match(EnumStorageDirection.IN)) {
          continue;
        }
        int before = stack.getCount();
        stack = storage.insertIntoEmptySlots(stack, simulate);
        if (!simulate && stack.getCount() < before) {
          this.topUpCache.put(key, storage.getPos()); // remember a storage that has room for this item
        }
        if (stack.isEmpty()) {
          if (!simulate) {
            invalidateStacksCache();
          }
          return 0;
        }
      }
      catch (Exception e) {
        StorageNetworkMod.LOGGER.error("insertStack container issue", e);
      }
    }
    if (!simulate) {
      invalidateStacksCache();
    }
    return stack.getCount();
  }

  /**
   * One-click tidy: consolidate identical items that are scattered as partial stacks across many
   * chests. For every item type it packs the stacks full from the earliest slot, moving the excess
   * into the under-filled slots and freeing the trailing slots. Never duplicates or loses items: it
   * only shuffles what is already stored.
   */
  public void tidyNetwork() {
    invalidateStacksCache();
    java.util.LinkedHashMap<String, java.util.List<Object[]>> groups = new java.util.LinkedHashMap<>();
    for (IConnectableLink storage : getSortedConnectableStorage()) {
      int slots;
      try {
        slots = storage.getSlotCount();
      }
      catch (Exception e) {
        continue;
      }
      for (int slot = 0; slot < slots; slot++) {
        ItemStack stack;
        try {
          stack = storage.getSlotStack(slot);
        }
        catch (Exception e) {
          continue;
        }
        if (stack == null || stack.isEmpty()) {
          continue;
        }
        String key = UtilInventory.getStackKey(stack) + "|" + (stack.getTag() == null ? "" : stack.getTag().toString());
        groups.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(new Object[] { storage, slot });
      }
    }
    for (java.util.List<Object[]> locs : groups.values()) {
      if (locs.size() < 2) {
        continue;
      }
      try {
        consolidateGroup(locs);
      }
      catch (Exception e) {
        StorageNetworkMod.LOGGER.error("tidy group error", e);
      }
    }
  }

  private void consolidateGroup(java.util.List<Object[]> locs) {
    IConnectableLink firstStorage = (IConnectableLink) locs.get(0)[0];
    int firstSlot = (int) locs.get(0)[1];
    ItemStack sample = firstStorage.getSlotStack(firstSlot);
    if (sample.isEmpty()) {
      return;
    }
    int max = sample.getMaxStackSize();
    if (max <= 1) {
      return; // unstackable (tools etc.) — nothing to consolidate
    }
    long total = 0;
    for (Object[] loc : locs) {
      total += ((IConnectableLink) loc[0]).getSlotStack((int) loc[1]).getCount();
    }
    int[] desired = new int[locs.size()];
    long rem = total;
    for (int i = 0; i < locs.size(); i++) {
      desired[i] = (int) Math.min(max, rem);
      rem -= desired[i];
    }
    // Pass A: pull the excess out of over-full slots into a shared pool
    java.util.List<ItemStack> pool = new java.util.ArrayList<>();
    for (int i = 0; i < locs.size(); i++) {
      IConnectableLink st = (IConnectableLink) locs.get(i)[0];
      int sl = (int) locs.get(i)[1];
      int cur = st.getSlotStack(sl).getCount();
      if (cur > desired[i]) {
        ItemStack ex = st.extractFromSlot(sl, cur - desired[i], false);
        if (!ex.isEmpty()) {
          pool.add(ex);
        }
      }
    }
    // Pass B: fill the under-full slots from the pool
    for (int i = 0; i < locs.size(); i++) {
      if (pool.isEmpty()) {
        break;
      }
      IConnectableLink st = (IConnectableLink) locs.get(i)[0];
      int sl = (int) locs.get(i)[1];
      int need = desired[i] - st.getSlotStack(sl).getCount();
      while (need > 0 && !pool.isEmpty()) {
        ItemStack p = pool.get(0);
        int give = Math.min(need, p.getCount());
        ItemStack rest = st.insertIntoSlot(sl, p.copyWithCount(give), false);
        int inserted = give - rest.getCount();
        if (inserted <= 0) {
          break; // this slot won't take more
        }
        p.shrink(inserted);
        need -= inserted;
        if (p.isEmpty()) {
          pool.remove(0);
        }
      }
    }
    // Safety: if anything could not be placed, put it back into the (now freed) network slots
    for (ItemStack p : pool) {
      insertStack(p, false);
    }
  }

  /**
   * Request an item out of the network
   * 
   * @param matcher
   *          to filter for what you want exactly
   * @param size
   *          requested
   * @param simulate
   *          true for capability simulation, false to execute transaction
   * @return stack copy if simulated, the real stack if executed
   */
  public ItemStack request(ItemStackMatcher matcher, int size, boolean simulate) {
    if (size == 0 || matcher == null) {
      return ItemStack.EMPTY;
    }
    IItemStackMatcher usedMatcher = matcher;
    int alreadyTransferred = 0;
    for (IConnectableLink storage : getSortedConnectableStorage()) {
      int req = size - alreadyTransferred;
      ItemStack simExtract = storage.extractStack(usedMatcher, req, simulate);
      if (simExtract.isEmpty()) {
        continue;
      }
      // Do not stack items of different types together, i.e. make the filter rules more strict for all further items
      usedMatcher = new ItemStackMatcher(simExtract, matcher.isOre(), matcher.isNbt());
      alreadyTransferred += simExtract.getCount();
      if (alreadyTransferred >= size) {
        break;
      }
    }
    if (!simulate) {
      invalidateStacksCache();
    }
    if (alreadyTransferred <= 0) {
      return ItemStack.EMPTY;
    }
    return ItemHandlerHelper.copyStackWithSize(usedMatcher.getStack(), alreadyTransferred);
  }

  public void executeRequestBatch(RequestBatch batch) {
    if (batch == null) {
      return;
    }
    invalidateStacksCache();
    Batch<StackProvider> availableItems = new Batch<StackProvider>();
    for (IConnectableLink storage : getSortedConnectableStorage()) {
      storage.addToStackProviderBatch(availableItems);
    }
    for (Item item : batch.keySet()) {
      List<StackProvider> availableStacks = availableItems.get(item);
      if (availableStacks != null) {
        for (StackProvider provider : availableStacks) {
          batch.extractStacks(provider.getStorage(), provider.getSlot(), item);
        }
      }
    }
  }

  /**
   * TODO: move or refactor?
   */
  public List<Entry<String, Integer>> getDisplayStrings() {
    Map<String, Integer> mapNamesToCount = new HashMap<>();
    Iterator<DimPos> iter = new HashSet<>(this.connectables).iterator();
    Block bl;
    DimPos p;
    String blockName;
    while (iter.hasNext()) {
      p = iter.next();
      bl = p.getBlockState().getBlock();
      //getTranslatedName client only thanks mojang lol
      blockName = (Component.literal(bl.getDescriptionId())).getString();
      int count = mapNamesToCount.get(blockName) != null ? (mapNamesToCount.get(blockName) + 1) : 1;
      mapNamesToCount.put(blockName, count);
    }
    List<Entry<String, Integer>> listDisplayStrings = Lists.newArrayList();
    for (Entry<String, Integer> e : mapNamesToCount.entrySet()) {
      listDisplayStrings.add(e);
    }
    Collections.sort(listDisplayStrings, new Comparator<Entry<String, Integer>>() {

      @Override
      public int compare(Entry<String, Integer> o1, Entry<String, Integer> o2) {
        return Integer.compare(o2.getValue(), o1.getValue());
      }
    });
    return listDisplayStrings;
  }

  /***
   * scary recursive stuff. the big mess that keeps the network connected and updated in real time
   */
  private void addConnectables(DimPos sourcePos, Set<DimPos> set, DimPos masterPos) {
    if (sourcePos == null || sourcePos.getWorld() == null || !sourcePos.isLoaded()) {
      return;
    }
    // Look in all directions
    for (Direction direction : Direction.values()) {
      DimPos lookPos = sourcePos.offset(direction);
      if (!lookPos.isLoaded()) {
        continue;
      }
      ChunkAccess chunk = lookPos.getChunk();
      if (chunk == null) {
        continue;
      }
      // Prevent having multiple  on a network and break all others.
      TileMain maybeMain = lookPos.getTileEntity(TileMain.class);
      if (maybeMain != null && !lookPos.equals(masterPos.getWorld(), masterPos.getBlockPos())) {
        UtilInventory.nukeAndDrop(lookPos);
        continue;
      }
      BlockEntity tileHere = lookPos.getTileEntity(BlockEntity.class);
      if (tileHere == null) {
        continue;
      }
      IConnectable capabilityConnectable = tileHere.getCapability(StorageNetworkCapabilities.CONNECTABLE_CAPABILITY, direction.getOpposite()).orElse(null);
      if (capabilityConnectable == null) {
        continue;
      }
      if (capabilityConnectable.getPos() == null) {
        capabilityConnectable.setPos(lookPos);
        capabilityConnectable.setMainPos(masterPos);
      }
      if (capabilityConnectable != null) {
        capabilityConnectable.setMainPos(masterPos);
        DimPos realConnectablePos = capabilityConnectable.getPos();
        boolean beenHereBefore = set.contains(realConnectablePos);
        if (beenHereBefore) {
          continue;
        }
        if (realConnectablePos.getWorld() == null) {
          realConnectablePos.setWorld(sourcePos.getWorld());
        }
        set.add(realConnectablePos);
        addConnectables(realConnectablePos, set, masterPos);
        tileHere.setChanged();
        chunk.setUnsaved(true);
      }
    }
  }

  private List<IConnectableLink> getSortedConnectableStorage() {
    List<IConnectableLink> cached = this.cachedSortedStorage;
    if (cached != null) {
      return cached;
    }
    try {
      Set<IConnectableLink> storage = getConnectableStorage();
      Stream<IConnectableLink> stream = storage.stream();
      List<IConnectableLink> sorted = stream.sorted(Comparator.comparingInt(IConnectableLink::getPriority)).collect(Collectors.toList());
      this.cachedSortedStorage = sorted;
      return sorted;
    }
    catch (Exception e) {
      //trying to avoid 
      //java.lang.StackOverflowError: Ticking block entity
      //and similar issues
      StorageNetworkMod.LOGGER.error("Error: network get sorted by priority error, some network components are disconnected ", e);
      return new ArrayList<>();
    }
  }

  private Set<IConnectableLink> getConnectableStorage() {
    Set<IConnectableLink> cached = this.cachedStorage;
    if (cached != null) {
      return cached;
    }
    // Deterministic order: sort by the connectable's own position so when two
    // link cables aim at the same inventory we always pick the same winner
    // (no flicker between refreshes).
    List<DimPos> ordered = new ArrayList<>(connectables);
    ordered.sort(Comparator
        .comparing((DimPos d) -> d.getDimension() == null ? "" : d.getDimension())
        .thenComparingLong(d -> d.getBlockPos() == null ? 0L : d.getBlockPos().asLong()));
    Set<IConnectableLink> result = new HashSet<>();
    Set<DimPos> seenTargets = new HashSet<>();
    for (DimPos dimpos : ordered) {
      if (!dimpos.isLoaded()) {
        continue;
      }
      BlockEntity tileEntity = dimpos.getTileEntity(BlockEntity.class);
      if (tileEntity == null) {
        continue;
      }
      IConnectableLink capConnect = tileEntity.getCapability(StorageNetworkCapabilities.CONNECTABLE_ITEM_STORAGE_CAPABILITY, null).orElse(null);
      if (capConnect == null) {
        continue;
      }
      // Refuse a second storage cap that targets the same inventory another
      // already-accepted cap is targeting. Handles two link cables on one chest
      // and two link cables on the two halves of a double chest.
      DimPos targetKey = canonicalTargetKey(capConnect);
      if (targetKey != null && !seenTargets.add(targetKey)) {
        continue;
      }
      result.add(capConnect);
    }
    this.cachedStorage = result;
    return result;
  }

  /**
   * Stable key identifying the underlying inventory a storage cap reads/writes.
   * Returns the target DimPos, collapsing both halves of a connected vanilla
   * chest to the same canonical half. Returns null when the cap is not bound
   * to an external neighbor (processing, auto-io, etc) so it is never deduped.
   */
  private static DimPos canonicalTargetKey(IConnectableLink cap) {
    DimPos target = cap.getTargetPos();
    if (target == null || target.getWorld() == null) {
      return target;
    }
    try {
      BlockState state = target.getBlockState();
      if (state.getBlock() instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE)) {
        ChestType type = state.getValue(ChestBlock.TYPE);
        if (type != ChestType.SINGLE) {
          BlockPos here = target.getBlockPos();
          BlockPos other = here.relative(ChestBlock.getConnectedDirection(state));
          BlockPos canonical = here.asLong() <= other.asLong() ? here : other;
          return new DimPos(target.getWorld(), canonical);
        }
      }
    }
    catch (Exception e) {
      // Defensive: chunk unloaded mid-refresh, etc. Fall through to raw target.
    }
    return target;
  }

  /**
   * This is a recursively called method that traverses all connectable blocks and stores them in this tiles connectables list.
   *
   * used by refresh
   *
   * @param sourcePos
   *          of main tile
   */
  private Set<DimPos> getConnectables(DimPos masterPos) {
    HashSet<DimPos> result = new HashSet<>();
    addConnectables(masterPos, result, masterPos);
    return result;
  }

  /**
   * TODO: is this needed anymore? isnt it always non-null
   */
  private void selfValidate() {
    if (connectables == null) {
      setShouldRefresh();
    }
  }
}
