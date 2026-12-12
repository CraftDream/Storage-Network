package com.lothrazar.storagenetwork.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import com.google.common.collect.Lists;
import com.lothrazar.storagenetwork.StorageNetworkMod;
import com.lothrazar.storagenetwork.block.main.TileMain;
import com.lothrazar.storagenetwork.api.NetworkAccess;
import com.lothrazar.storagenetwork.capability.handler.ItemStackMatcher;
import com.lothrazar.storagenetwork.network.StackRefreshClientMessage;
import com.lothrazar.storagenetwork.registry.PacketRegistry;
import com.lothrazar.storagenetwork.util.SsnConsts;
import net.minecraft.core.NonNullList;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.StackedContents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.inventory.RecipeBookType;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.wrapper.PlayerMainInvWrapper;
import net.minecraftforge.network.NetworkDirection;

public abstract class ContainerNetwork extends RecipeBookMenu<CraftingContainer> {

  public abstract TileMain getTileMain();

  /** Network view used for this container's data operations. Block terminals use their own main;
   *  remote terminals override this to return the global aggregate (no binding needed). */
  public NetworkAccess getNet() {
    return getTileMain();
  }

  public abstract void slotChanged();

  protected final ResultContainer resultInventory;
  protected Inventory playerInv;
  protected ResultSlot result;
  protected List<Slot> playerSlots = new ArrayList<Slot>();
  protected boolean recipeLocked = false;
  protected Player player;
  protected CraftingRecipe recipeCurrent;
  private NetworkCraftingInventory matrix;
  /** how many items in each crafting-grid slot came from the network / from the player inventory
   *  (so on close each stack can go back where it came from). */
  private final int[] gridFromNetwork = new int[9];
  private final int[] gridFromInventory = new int[9];
  private boolean lastTakeFromNetwork = false;
  protected int xPlayer = 8;
  protected int yPlayer = 174;
  protected int yCrafting = this.yPlayer - 64;
  /** horizontal nudge applied to every slot in this container (used to keep the lower section
   *  centred in a wider panel); subclasses set it before binding slots. */
  protected int xOffset = 0;
  /** extra nudge applied only to the crafting 3x3 grid + result slot (frees room on the left
   *  for the recipe book button). */
  protected int craftOffset = 0;
  /** client-side copy of the synced network stack list, used so the recipe book can count network
   *  items when deciding whether a recipe is craftable. */
  protected java.util.List<ItemStack> clientNetworkStacks = java.util.Collections.emptyList();

  public void setClientNetworkStacks(java.util.List<ItemStack> stacks) {
    this.clientNetworkStacks = (stacks == null) ? java.util.Collections.emptyList() : stacks;
  }

  protected ContainerNetwork(MenuType<?> type, int id) {
    super(type, id);
    this.resultInventory = new ResultContainer();
  }

  public NetworkCraftingInventory getCraftMatrix() {
    return matrix;
  }

  public void setCraftMatrix(NetworkCraftingInventory matrixIn) {
    matrix = matrixIn;
  }

  public abstract boolean isCrafting();

  // ---- vanilla recipe book (RecipeBookMenu) support -------------------------------------------------
  // The slot order already matches vanilla CraftingMenu (result slot = 0, 3x3 grid = 1..9), which is
  // exactly what ServerPlaceRecipe / RecipeBookComponent expect.
  public void fillCraftSlotsStackedContents(StackedContents contents) {
    if (getCraftMatrix() != null) {
      getCraftMatrix().fillStackedContents(contents);
    }
    // Also count the storage network's items, so the recipe book marks recipes that are craftable
    // from the network (not just the player inventory) as craftable.
    java.util.List<ItemStack> netStacks = null;
    if (this.player != null && this.player.level().isClientSide) {
      netStacks = this.clientNetworkStacks;
    }
    else {
      NetworkAccess net = getNet();
      if (net != null) {
        netStacks = net.getStacks();
      }
    }
    if (netStacks != null) {
      for (ItemStack s : netStacks) {
        if (s != null && !s.isEmpty()) {
          contents.accountStack(s, s.getCount());
        }
      }
    }
  }

  public void clearCraftingContent() {
    if (getCraftMatrix() != null) {
      getCraftMatrix().clearContent();
      resultInventory.clearContent();
    }
  }

  public boolean recipeMatches(Recipe<? super CraftingContainer> recipe) {
    return getCraftMatrix() != null && player != null && recipe.matches(getCraftMatrix(), player.level());
  }

  public int getResultSlotIndex() {
    return 0;
  }

  public int getGridWidth() {
    return 3;
  }

  public int getGridHeight() {
    return 3;
  }

  public int getSize() {
    return 9;
  }

  public RecipeBookType getRecipeBookType() {
    return RecipeBookType.CRAFTING;
  }

  public boolean shouldMoveToInventory(int slotIndex) {
    return slotIndex != getResultSlotIndex();
  }

  /**
   * Place a recipe into the 3x3 grid, sourcing ingredients from the player's inventory FIRST and
   * then from the storage network. Vanilla's default only looks at the inventory (and bails out via
   * StackedContents.canCraft when the inventory lacks the items), so we drive the layout ourselves
   * with the vanilla PlaceRecipe algorithm but our own item source.
   */
  public void handlePlacement(boolean placeAll, Recipe<?> recipe, ServerPlayer player) {
    if (!this.isCrafting() || getCraftMatrix() == null || !(recipe instanceof CraftingRecipe)) {
      return;
    }
    // return whatever is currently in the grid back to where it came from, resetting the source map
    returnCraftingContents(player);
    int craftCount = computeCraftCount(recipe, placeAll);
    new NetPlaceRecipe().placeRecipe(getGridWidth(), getGridHeight(), getResultSlotIndex(), recipe,
        recipe.getIngredients().iterator(), craftCount);
    this.slotsChanged(this.getCraftMatrix());
    this.broadcastChanges();
  }

  /**
   * How many crafts to fill in one go. For a single click this is 1; for "craft all" it is the
   * largest number of crafts supported by the COMBINED stock (player inventory + storage network),
   * computed by reserving each grid cell's requirement from the shared pool so we do not drain one
   * ingredient first.
   */
  private int computeCraftCount(Recipe<?> recipe, boolean placeAll) {
    if (!placeAll) {
      return 1;
    }
    java.util.Map<net.minecraft.world.item.Item, Integer> avail = new java.util.HashMap<>();
    Inventory inv = this.player.getInventory();
    for (int i = 0; i < inv.getContainerSize(); i++) {
      ItemStack s = inv.getItem(i);
      if (!s.isEmpty()) {
        avail.merge(s.getItem(), s.getCount(), Integer::sum);
      }
    }
    NetworkAccess main = getNet();
    if (main != null) {
      for (ItemStack s : main.getStacks()) {
        if (!s.isEmpty()) {
          avail.merge(s.getItem(), s.getCount(), Integer::sum);
        }
      }
    }
    java.util.List<Ingredient> cells = new java.util.ArrayList<>();
    for (Ingredient ing : recipe.getIngredients()) {
      if (ing != null && !ing.isEmpty()) {
        cells.add(ing);
      }
    }
    if (cells.isEmpty()) {
      return 1;
    }
    for (int c = 64; c >= 1; c--) {
      java.util.Map<net.minecraft.world.item.Item, Integer> tmp = new java.util.HashMap<>(avail);
      boolean ok = true;
      for (Ingredient ing : cells) {
        boolean placed = false;
        for (ItemStack opt : ing.getItems()) {
          net.minecraft.world.item.Item it = opt.getItem();
          int have = tmp.getOrDefault(it, 0);
          if (have >= c) {
            tmp.put(it, have - c);
            placed = true;
            break;
          }
        }
        if (!placed) {
          ok = false;
          break;
        }
      }
      if (ok) {
        return c;
      }
    }
    return 1;
  }

  /** Take one matching item: player inventory first, then the network. Sets lastTakeFromNetwork. */
  private ItemStack takeIngredient(Ingredient ingredient) {
    this.lastTakeFromNetwork = false;
    if (ingredient == null || ingredient.isEmpty()) {
      return ItemStack.EMPTY;
    }
    Inventory inv = this.player.getInventory();
    for (ItemStack option : ingredient.getItems()) {
      if (option.isEmpty()) {
        continue;
      }
      int slot = inv.findSlotMatchingUnusedItem(option);
      if (slot != -1 && !inv.getItem(slot).isEmpty()) {
        return inv.removeItem(slot, 1);
      }
    }
    NetworkAccess main = getNet();
    if (main != null) {
      for (ItemStack option : ingredient.getItems()) {
        if (option.isEmpty()) {
          continue;
        }
        ItemStack got = main.request(new ItemStackMatcher(option, false, true), 1, false);
        if (got.isEmpty()) {
          got = main.request(new ItemStackMatcher(option, false, false), 1, false);
        }
        if (!got.isEmpty()) {
          this.lastTakeFromNetwork = true;
          return got.copyWithCount(1);
        }
      }
    }
    return ItemStack.EMPTY;
  }

  private void recordSource(int slotIndex, ItemStack one) {
    int idx = slotIndex - getResultSlotIndex() - 1;
    if (idx >= 0 && idx < 9) {
      if (this.lastTakeFromNetwork) {
        this.gridFromNetwork[idx] += one.getCount();
      }
      else {
        this.gridFromInventory[idx] += one.getCount();
      }
    }
  }

  private final class NetPlaceRecipe implements net.minecraft.recipebook.PlaceRecipe<Ingredient> {

    @Override
    public void addItemToSlot(java.util.Iterator<Ingredient> iterator, int slotIndex, int amount, int gridWidth, int gridHeight) {
      if (!iterator.hasNext()) {
        return;
      }
      Ingredient ingredient = iterator.next();
      if (ingredient == null || ingredient.isEmpty()) {
        return;
      }
      Slot slot = ContainerNetwork.this.getSlot(slotIndex);
      for (int i = 0; i < amount; i++) {
        ItemStack current = slot.getItem();
        if (!current.isEmpty() && current.getCount() >= current.getMaxStackSize()) {
          break;
        }
        ItemStack one = takeIngredient(ingredient);
        if (one.isEmpty()) {
          break;
        }
        if (current.isEmpty()) {
          slot.set(one);
          recordSource(slotIndex, one);
        }
        else if (ItemStack.isSameItemSameTags(current, one)) {
          current.grow(one.getCount());
          slot.setChanged();
          recordSource(slotIndex, one);
        }
        else {
          giveBack(ContainerNetwork.this.player, getNet(), one, false);
          break;
        }
      }
    }
  }


  public Slot getResultSlot() {
    return result;
  }

  public List<Slot> getPlayerSlots() {
    return playerSlots;
  }

  protected void bindPlayerInvo(Inventory playerInv) {
    this.player = playerInv.player;
    //player inventory
    for (int i = 0; i < 3; ++i) {
      for (int j = 0; j < 9; ++j) {
        Slot slot = addSlot(new Slot(playerInv, j + i * 9 + 9, xPlayer + xOffset + j * SsnConsts.SQ, yPlayer + i * SsnConsts.SQ));
        playerSlots.add(slot);
      }
    }
  }

  @Override
  public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
    if (!this.isCrafting()) {
      return super.canTakeItemForPickAll(stack, slot);
    }
    return slot.container != result && super.canTakeItemForPickAll(stack, slot);
  }

  public void bindHotbar() {
    //player hotbar
    for (int i = 0; i < 9; ++i) {
      Slot slot = addSlot(new Slot(playerInv, i, xPlayer + xOffset + i * SsnConsts.SQ, yPlayer + 4 + 3 * SsnConsts.SQ)); // 232
      playerSlots.add(slot);
    }
  }

  protected void bindGrid() {
    int index = 0;
    //3x3 crafting grid
    for (int i = 0; i < 3; ++i) {
      for (int j = 0; j < 3; ++j) {
        Slot slot = addSlot(new Slot(matrix, index++, 8 + xOffset + craftOffset + j * SsnConsts.SQ, yCrafting + i * SsnConsts.SQ));
        playerSlots.add(slot);
      }
    }
  }

  @Override
  public void removed(Player playerIn) {
    // Return anything left in the crafting grid (including items the recipe book pulled in) to the
    // storage network first, then to the player inventory — instead of dropping it on the ground.
    if (this.matrix != null && !playerIn.level().isClientSide) {
      returnCraftingContents(playerIn);
    }
    slotChanged();
    super.removed(playerIn);
  }

  /** Put each grid stack back where it came from: network items to the network, inventory items to
   *  the inventory. Anything the network refuses overflows to the inventory; never dropped. */
  private void returnCraftingContents(Player playerIn) {
    NetworkAccess main = getNet();
    for (int i = 0; i < this.matrix.getContainerSize() && i < 9; i++) {
      ItemStack stack = this.matrix.getItem(i);
      if (stack.isEmpty()) {
        continue;
      }
      int slotCount = stack.getCount();
      int netPart = Math.min(slotCount, this.gridFromNetwork[i]);
      int invPart = slotCount - netPart;
      if (netPart > 0) {
        giveBack(playerIn, main, ItemHandlerHelper.copyStackWithSize(stack, netPart), true); // network first
      }
      if (invPart > 0) {
        giveBack(playerIn, main, ItemHandlerHelper.copyStackWithSize(stack, invPart), false); // inventory first
      }
    }
    this.matrix.clearContent();
    this.resultInventory.setItem(0, ItemStack.EMPTY);
    java.util.Arrays.fill(this.gridFromNetwork, 0);
    java.util.Arrays.fill(this.gridFromInventory, 0);
  }

  /**
   * Give a stack back to its natural home first, spill over to the other side, and only drop on the
   * ground if BOTH the player inventory and the network are full.
   */
  private void giveBack(Player playerIn, NetworkAccess main, ItemStack stack, boolean networkFirst) {
    if (stack.isEmpty()) {
      return;
    }
    ItemStack remaining = stack.copy();
    if (networkFirst) {
      remaining = insertToNetwork(main, remaining);
      remaining = insertToInventory(playerIn, remaining);
    }
    else {
      remaining = insertToInventory(playerIn, remaining);
      remaining = insertToNetwork(main, remaining);
    }
    if (!remaining.isEmpty()) {
      playerIn.drop(remaining, false);
    }
  }

  private ItemStack insertToNetwork(NetworkAccess main, ItemStack stack) {
    if (main == null || stack.isEmpty()) {
      return stack;
    }
    int total = stack.getCount();
    int remainder = main.insertStack(stack.copy(), false); // returns the not-inserted count
    if (remainder <= 0) {
      return ItemStack.EMPTY;
    }
    return ItemHandlerHelper.copyStackWithSize(stack, Math.min(total, remainder));
  }

  private ItemStack insertToInventory(Player playerIn, ItemStack stack) {
    if (stack.isEmpty()) {
      return stack;
    }
    return ItemHandlerHelper.insertItemStacked(new PlayerMainInvWrapper(playerIn.getInventory()), stack.copy(), false);
  }

  @Override
  public void slotsChanged(Container inventoryIn) {
    if (recipeLocked) {
      return;
    }
    super.slotsChanged(inventoryIn);
    this.recipeCurrent = null;
    findMatchingRecipe(this.containerId, this.player.level(), this.player, this.matrix, this.resultInventory);
  }

  //it runs on server tho
  protected void findMatchingRecipeClient(Level world, CraftingContainer inventory, ResultContainer result) {
    Optional<CraftingRecipe> optional = world.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, inventory, world);
    if (optional.isPresent()) {
      CraftingRecipe icraftingrecipe = optional.get();
      this.recipeCurrent = icraftingrecipe;
    }
  }

  //from WorkbenchContainer::slotChangedCraftingGrid
  private void findMatchingRecipe(int containerId, Level world, Player player, CraftingContainer inventory, ResultContainer result) {
    if (!world.isClientSide) {
      final int slotId = 0;
      ServerPlayer serverplayerentity = (ServerPlayer) player;
      ItemStack itemstack = ItemStack.EMPTY;
      Optional<CraftingRecipe> optional = world.getServer().getRecipeManager().getRecipeFor(RecipeType.CRAFTING, inventory, world);
      if (optional.isPresent()) {
        CraftingRecipe icraftingrecipe = optional.get();
        if (result.setRecipeUsed(world, serverplayerentity, icraftingrecipe)) {
          itemstack = icraftingrecipe.assemble(inventory, world.registryAccess());
          this.recipeCurrent = icraftingrecipe;
        }
      }
      result.setItem(slotId, itemstack);
      serverplayerentity.connection.send(new ClientboundContainerSetSlotPacket(containerId, this.incrementStateId(), slotId, itemstack));
    }
  }

  @Override
  public ItemStack quickMoveStack(Player playerIn, int slotIndex) {
    Level level = playerIn.level();
    if (level.isClientSide) {
      return ItemStack.EMPTY;
    }
    ItemStack itemstack = ItemStack.EMPTY;
    Slot slot = this.slots.get(slotIndex);
    if (slot != null && slot.hasItem()) {
      ItemStack itemstack1 = slot.getItem();
      itemstack = itemstack1.copy();
      NetworkAccess tileMain = this.getNet();
      if (this.isCrafting() && slotIndex == 0) {
        craftShift(playerIn, tileMain);
        return ItemStack.EMPTY;
      }
      else if (tileMain != null) {
        int rest = tileMain.insertStack(itemstack1, false);
        ItemStack stack = rest == 0 ? ItemStack.EMPTY : ItemHandlerHelper.copyStackWithSize(itemstack1, rest);
        slot.set(stack);
        broadcastChanges();
        List<ItemStack> list = tileMain.getSortedStacks();
        if (playerIn instanceof ServerPlayer) {
          ServerPlayer sp = (ServerPlayer) playerIn;
          PacketRegistry.INSTANCE.sendTo(new StackRefreshClientMessage(list, new ArrayList<>()),
              sp.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
        }
        if (stack.isEmpty()) {
          return ItemStack.EMPTY;
        }
        slot.onTake(playerIn, itemstack1);
        return ItemStack.EMPTY;
      }
      if (itemstack1.getCount() == 0) {
        slot.set(ItemStack.EMPTY);
      }
      else {
        slot.setChanged();
      }
      if (itemstack1.getCount() == itemstack.getCount()) {
        return ItemStack.EMPTY;
      }
      slot.onTake(playerIn, itemstack1);
    }
    return itemstack;
  }

  /**
   * A note on the shift-craft delay bug root cause was ANY interaction with matrix (setting contents etc) was causing triggers/events to do a recipe lookup. Meaning during this shift-click action you
   * can get up to 9x64 FULL recipe scans Solution is just to disable all those triggers but only for duration of this action
   *
   * @param player
   * @param tile
   */
  @SuppressWarnings("deprecation")
  protected void craftShift(Player player, NetworkAccess tile) {
    if (!this.isCrafting() || matrix == null || tile == null) {
      return;
    }
    recipeCurrent = null;
    Level level = player.level();
    this.findMatchingRecipeClient(level, this.matrix, this.resultInventory);
    if (recipeCurrent == null) {
      return;
    }
    this.recipeLocked = true;
    int crafted = 0;
    List<ItemStack> recipeCopy = Lists.newArrayList();
    for (int i = 0; i < matrix.getContainerSize(); i++) {
      recipeCopy.add(matrix.getItem(i).copy());
    }
    ItemStack res = recipeCurrent.assemble(matrix, level.registryAccess());
    if (res.isEmpty()) {
      StorageNetworkMod.LOGGER.error("err Recipe output is an empty stack " + recipeCurrent);
      return;
    }
    int sizePerCraft = res.getCount();
    //StorageNetwork.log("[craftShift] sizePerCraft = " + sizePerCraft + " for stack " + res);
    while (crafted + sizePerCraft <= res.getMaxStackSize()) {
      res = recipeCurrent.assemble(matrix, level.registryAccess());
      //  StorageNetwork.log("[craftShift]  crafted = " + crafted + " ; res.count() = " + res.getCount() + " MAX=" + res.getMaxStackSize());
      if (!ItemHandlerHelper.insertItemStacked(new PlayerMainInvWrapper(playerInv), res, true).isEmpty()) {
        //  StorageNetwork.log("[craftShift] cannot insert more, end");
        break;
      }
      //stop if empty
      if (recipeCurrent.matches(matrix, level) == false) {
        // StorageNetwork.log("[craftShift] recipe doesnt match i quit");
        break;
      }
      //onTake replaced with this handcoded rewrite
      //StorageNetwork.log("[craftShift] addItemStackToInventory " + res);
      if (!player.getInventory().add(res)) {
        player.drop(res, false);
      }
      NonNullList<ItemStack> remainder = recipeCurrent.getRemainingItems(this.matrix);
      for (int i = 0; i < remainder.size(); ++i) {
        ItemStack remainderCurrent = remainder.get(i);
        ItemStack slot = this.matrix.getItem(i);
        if (remainderCurrent.isEmpty()) {
          matrix.getItem(i).shrink(1);
          continue;
        }
        if (slot.getItem().getCraftingRemainingItem() != null) { //is the fix for milk and similar
          slot = new ItemStack(slot.getItem().getCraftingRemainingItem());
          matrix.setItem(i, slot);
        }
        else if (!slot.getItem().getCraftingRemainingItem(slot).isEmpty()) { //is the fix for milk and similar
          slot = slot.getItem().getCraftingRemainingItem(slot);
          matrix.setItem(i, slot);
        }
        else if (!remainderCurrent.isEmpty()) {
          if (slot.isEmpty()) {
            this.matrix.setItem(i, remainderCurrent);
          }
          else if (ItemStack.matches(slot, remainderCurrent) && ItemStack.isSameItemSameTags(slot, remainderCurrent)) {
            remainderCurrent.grow(slot.getCount());
            this.matrix.setItem(i, remainderCurrent);
          }
          else if (ItemStack.isSameItem(slot, remainderCurrent)) { //isSameIgnoreDurability
            //crafting that consumes durability
            this.matrix.setItem(i, remainderCurrent);
          }
          else {
            if (!player.getInventory().add(remainderCurrent)) {
              player.drop(remainderCurrent, false);
            }
          }
        }
        else if (!slot.isEmpty()) {
          this.matrix.removeItem(i, 1);
          slot = this.matrix.getItem(i);
        }
      } //end loop on remiainder
      //END onTake redo
      crafted += sizePerCraft;
      ItemStack stackInSlot;
      ItemStack recipeStack;
      ItemStackMatcher itemStackMatcherCurrent;
      for (int i = 0; i < matrix.getContainerSize(); i++) {
        stackInSlot = matrix.getItem(i);
        if (stackInSlot.isEmpty()) {
          recipeStack = recipeCopy.get(i);
          //////////////// booleans are meta, ore(?ignored?), nbt
          itemStackMatcherCurrent = !recipeStack.isEmpty() ? new ItemStackMatcher(recipeStack, false, false) : null;
          //false here means dont simulate
          ItemStack req = tile.request(itemStackMatcherCurrent, 1, false);
          matrix.setItem(i, req);
        }
      }
      slotsChanged(matrix);
    }
    broadcastChanges();
    this.recipeLocked = false;
    //update recipe again in case remnants left : IE hammer and such
    this.slotsChanged(this.matrix);
  }
}
