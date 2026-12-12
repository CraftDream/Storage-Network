package com.lothrazar.storagenetwork.gui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import com.google.common.base.Joiner;
import com.google.common.collect.Lists;
import com.lothrazar.storagenetwork.StorageNetworkMod;
import com.lothrazar.storagenetwork.api.EnumSearchPrefix;
import com.lothrazar.storagenetwork.api.EnumSortType;
import com.lothrazar.storagenetwork.api.IGuiNetwork;
import com.lothrazar.storagenetwork.gui.components.ButtonRequest;
import com.lothrazar.storagenetwork.gui.components.ButtonRequest.TextureEnum;
import com.lothrazar.storagenetwork.gui.slot.ItemSlotNetwork;
import com.lothrazar.storagenetwork.network.ClearRecipeMessage;
import com.lothrazar.storagenetwork.network.InsertMessage;
import com.lothrazar.storagenetwork.network.RequestMessage;
import com.lothrazar.storagenetwork.registry.PacketRegistry;
import com.lothrazar.storagenetwork.util.SsnConsts;
import com.lothrazar.storagenetwork.util.UtilTileEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraftforge.fml.ModList;

public class NetworkWidget {

  public static List<ISearchHandler> searchHandlers = new ArrayList<>();
  protected static final Button.CreateNarration DEFAULT_NARRATION = (supplier) -> {
    return supplier.get();
  };
  public ItemStack stackUnderMouse = ItemStack.EMPTY;
  public List<ItemStack> stacks;
  public EditBox searchBar;
  public ButtonRequest directionBtn;
  public ButtonRequest sortBtn;
  public ButtonRequest jeiBtn;
  public ButtonRequest focusBtn;
  public ButtonRequest clearGridBtn;
  public com.lothrazar.storagenetwork.gui.components.ButtonTidy tidyBtn;
  private List<ItemSlotNetwork> slots;
  private final IGuiNetwork gui;
  private long lastClick;
  //
  private int page = 1;
  private int maxPage = 1;
  private int lines = 4;
  private int columns = 9;
  public int scrollHeight = 152;
  public int scrollWidth = 182;//panel width incl. the 6px scrollbar gutter
  //
  public int xNetwork = 8;
  public int yNetwork = 10;
  private final NetworkScreenSize size;
  // ---- view cache: the visible page is rebuilt only when something actually changed,
  // instead of re-filtering + re-sorting + re-allocating every frame (the old behaviour
  // made FPS collapse on networks with thousands of item types).
  private boolean stacksDirty = true;
  private String appliedSearch = "";
  private int appliedPage = -1;
  private EnumSortType appliedSort = null;
  private boolean appliedDownwards = false;
  private final List<ItemStack> filteredBuffer = Lists.newArrayList();
  private int hoveredSlot = -1;
  private long lastListRequest = 0L;

  public NetworkWidget(IGuiNetwork gui, NetworkScreenSize size) {
    this.gui = gui;
    stacks = Lists.newArrayList();
    slots = Lists.newArrayList();
    this.size = size;
    setScreenSize();
    PacketRegistry.INSTANCE.sendToServer(new RequestMessage());
    lastClick = System.currentTimeMillis();
  }

  private void setScreenSize() {
    int buffer = 0;
    setLines(size.lines());
    setColumns(size.columns());
    switch (size) {
      case NORMAL:
        buffer = 59;
      break;
      case LARGE:
      break;
      case EXPANDED:
        buffer = -10;
        this.xNetwork = 10; // head.height();
        this.scrollWidth = W + 12 * 18 + 6; //imageWidth incl. the 6px scrollbar gutter
      break;
    }
    scrollHeight = (SsnConsts.SQ + 1) * this.getLines() + buffer;
  }

  public void init(Font font) {
    this.stacksDirty = true;
    int x = gui.getGuiLeft() + 81;
    int y = gui.getGuiTop();
    switch (this.size) {
      case NORMAL -> {
        y += 96; //
      }
      case LARGE -> {
        y += 160; //
      }
      case EXPANDED -> {
        x += 80;
        y += 256 + 140;
      }
    }
    searchBar = new EditBox(font,
        x, y,
        85, font.lineHeight, null);
    searchBar.setMaxLength(30);
    searchBar.setBordered(false);
    searchBar.setVisible(true);
    searchBar.setTextColor(16777215);
    //    searchBar.setFocus(StorageNetwork.CONFIG.enableAutoSearchFocus());
    if (ModList.get().isLoaded("jei")) {
      initJei();
    }
    x = gui.getGuiLeft() + 6;
    y = this.searchBar.getY() - 4;
    if (this.size == NetworkScreenSize.EXPANDED) {
      x += 155;
      y += 16;
    }
    directionBtn = new ButtonRequest(
        x, y, "", (p) -> {
          gui.setDownwards(!gui.getDownwards());
          gui.syncDataToServer();
        }, DEFAULT_NARRATION);
    directionBtn.setHeight(16);
    x += 16;
    sortBtn = new ButtonRequest(x, y, "", (p) -> {
      gui.setSort(gui.getSort().next());
      gui.syncDataToServer();
    }, DEFAULT_NARRATION);
    sortBtn.setHeight(16);
    x += 16;
    if (ModList.get().isLoaded("jei")) {
      jeiBtn = new ButtonRequest(x, y, "", (p) -> {
        gui.setJeiSearchSynced(!gui.isJeiSearchSynced());
        gui.syncDataToServer();
      }, DEFAULT_NARRATION);
      jeiBtn.setHeight(16);
      x += 16;
    }
    // Tidy button: fourth in the row, immediately right of the direction/sort/(jei) buttons.
    tidyBtn = new com.lothrazar.storagenetwork.gui.components.ButtonTidy(x, y,
        (p) -> PacketRegistry.INSTANCE.sendToServer(new com.lothrazar.storagenetwork.network.TidyMessage()),
        DEFAULT_NARRATION);
    x += 16;
    x = searchBar.getX() + searchBar.getWidth() + 2;
    y = searchBar.getY() - 2;
    focusBtn = new ButtonRequest(
        x, y, "", (p) -> {
          gui.setAutoFocus(!gui.getAutoFocus());
          gui.syncDataToServer();
        }, DEFAULT_NARRATION);
    focusBtn.setHeight(11);
    focusBtn.setWidth(6);
    if (this.getSize() != NetworkScreenSize.LARGE) {
      if (this.getSize() == NetworkScreenSize.EXPANDED) {
        //omg this is a bit of a mess i should refactor this
        x = searchBar.getX() - 99;
        y = searchBar.getY() - 2;
      }
      else {
        // NORMAL crafting: the 3x3 grid now sits at x34..88 (craftOffset), so the old spot (x62) would
        // overlap the grid slots. Put it in the empty area to the right of the output slot instead.
        x = gui.getGuiLeft() + 150;
        y = gui.getGuiTop() + 128;
      }
      clearGridBtn = new ButtonRequest(
          x, y, "", (p) -> {
            PacketRegistry.INSTANCE.sendToServer(new ClearRecipeMessage());
            PacketRegistry.INSTANCE.sendToServer(new RequestMessage(0, ItemStack.EMPTY, false, false));
          }, DEFAULT_NARRATION);
      clearGridBtn.setHeight(7);
      clearGridBtn.setWidth(7);
      this.clearGridBtn.setTextureId(TextureEnum.CRAFTCLEAR);
    }
  }

  public List<ItemStack> getStacks() {
    return stacks;
  }

  public void setStacks(List<ItemStack> stacks) {
    this.stacks = stacks;
    this.stacksDirty = true;
  }

  public NetworkScreenSize getSize() {
    return size;
  }

  /**
   * Shift every interactive widget horizontally by dx. Used when the vanilla recipe book opens /
   * closes: the whole GUI moves left or right, and these fixed-position widgets have to follow.
   */
  public void shiftWidgets(int dx) {
    if (dx == 0) {
      return;
    }
    moveX(searchBar, dx);
    moveX(directionBtn, dx);
    moveX(sortBtn, dx);
    moveX(jeiBtn, dx);
    moveX(focusBtn, dx);
    moveX(clearGridBtn, dx);
    moveX(tidyBtn, dx);
  }

  private static void moveX(net.minecraft.client.gui.components.AbstractWidget widget, int dx) {
    if (widget != null) {
      widget.setX(widget.getX() + dx);
    }
  }

  /**
   * Rebuilds the visible page only when the data or the view settings changed.
   * Called from renderBg() so it runs once per frame: the check itself is a couple of
   * string/enum comparisons, the expensive part is skipped.
   */
  public void applySearchTextToSlots() {
    if (!viewNeedsRebuild()) {
      return;
    }
    rebuildView();
  }

  private boolean viewNeedsRebuild() {
    String text = searchBar == null ? "" : searchBar.getValue();
    return stacksDirty
        || page != appliedPage
        || !text.equals(appliedSearch)
        || gui.getSort() != appliedSort
        || gui.getDownwards() != appliedDownwards;
  }

  private void rebuildView() {
    appliedSearch = searchBar == null ? "" : searchBar.getValue();
    appliedSort = gui.getSort();
    appliedDownwards = gui.getDownwards();
    stacksDirty = false;
    List<ItemStack> stacksToDisplay = filteredBuffer;
    stacksToDisplay.clear();
    if (appliedSearch.isEmpty()) {
      stacksToDisplay.addAll(stacks);
    }
    else {
      String needle = appliedSearch.toLowerCase(Locale.ENGLISH);
      for (ItemStack stack : stacks) {
        if (doesStackMatchSearch(stack, needle)) {
          stacksToDisplay.add(stack);
        }
      }
    }
    this.sortStackWrappers(stacksToDisplay);
    this.applyScrollPaging(stacksToDisplay);
    appliedPage = page;
    this.rebuildItemSlots(stacksToDisplay);
  }

  public void clearSearch() {
    if (searchBar == null) {
      return;
    }
    searchBar.setValue("");
    if (ModList.get().isLoaded("jei") && gui.isJeiSearchSynced()) {
      searchHandlers.forEach((handler) -> handler.setSearch(""));
    }
  }

  /**
   * @param needle already lower-cased search text (including the leading prefix char)
   */
  private boolean doesStackMatchSearch(ItemStack stack, String needle) {
    if (needle.startsWith(EnumSearchPrefix.MOD.getPrefix())) { //  search modname
      String name = UtilTileEntity.getModNameForItem(stack.getItem());
      return name.contains(needle.substring(1));
    }
    else if (needle.startsWith(EnumSearchPrefix.TOOLTIP.getPrefix())) { // search tooltips
      String tooltipString;
      Minecraft mc = Minecraft.getInstance();
      List<Component> tooltip = stack.getTooltipLines(mc.player, TooltipFlag.Default.NORMAL);
      List<String> unformattedTooltip = tooltip.stream().map(Component::getString).collect(Collectors.toList());
      tooltipString = Joiner.on(' ').join(unformattedTooltip).toLowerCase(Locale.ENGLISH).trim();
      return tooltipString.contains(needle.substring(1));
    }
    else if (needle.startsWith(EnumSearchPrefix.TAG.getPrefix())) { // search tags
      List<String> joiner = new ArrayList<>();
      for (ResourceLocation oreId : stack.getTags().map((tagKey) -> tagKey.location()).toList()) {
        String oreName = oreId.toString();
        joiner.add(oreName);
      }
      String dictFinal = Joiner.on(' ').join(joiner).toLowerCase(Locale.ENGLISH).trim();
      return dictFinal.contains(needle.substring(1));
    }
    else {
      return stack.getHoverName().getString().toLowerCase(Locale.ENGLISH).contains(needle);
    }
  }

  public boolean canClick() {
    return System.currentTimeMillis() > lastClick + 100L;
  }

  public int getLines() {
    return lines;
  }

  int getColumns() {
    return columns;
  }

  void setColumns(int c) {
    this.columns = c;
  }

  public void setLines(int v) {
    lines = v;
  }

  public void applyScrollPaging(List<ItemStack> stacksToDisplay) {
    totalRows = (stacksToDisplay.size() + getColumns() - 1) / getColumns();
    maxPage = stacksToDisplay.size() / (getColumns());
    if (stacksToDisplay.size() % (getColumns()) != 0) {
      maxPage++;
    }
    maxPage -= (getLines() - 1);
    if (maxPage < 1) {
      maxPage = 1;
    }
    if (page < 1) {
      page = 1;
    }
    if (page > maxPage) {
      page = maxPage;
    }
  }

  public void mouseScrolled(double mouseButton) {
    // < 0 going down
    // > 0 going up
    if (mouseButton > 0 && page > 1) {
      page--;
    }
    if (mouseButton < 0 && page < maxPage) {
      page++;
    }
  }

  // ---------------------------------------------------------------------------------------
  // Vertical scrollbar, rendered with the exact same maths and colours as vanilla
  // AbstractSelectionList (creative inventory / recipe book), so it matches the vanilla style:
  // black 6px groove, grey thumb with a light face inset by one pixel, thumb length
  // clamp(viewH^2 / contentH, 32, viewH - 8) and no hover recolour.
  // ---------------------------------------------------------------------------------------
  private static final int SCROLLBAR_W = 6;
  private static final int SCROLLBAR_MIN_THUMB = 32;
  private boolean draggingScrollbar = false;
  private int totalRows = 0;

  private boolean canScroll() {
    return maxPage > 1 && totalRows > getLines();
  }

  private int scrollbarX() {
    // sits in the 6px gutter added to the right of the item area, with the frame border intact
    if (size == NetworkScreenSize.EXPANDED) {
      // expanded art is a 256px left half plus a right half; its gutter is at local x = 206
      return gui.getGuiLeft() + W + 206;
    }
    return gui.getGuiLeft() + xNetwork + getColumns() * SsnConsts.SQ - 1;
  }

  private int scrollbarY() {
    // top of the item container's inner area: the flat panels have 3px of padding above the
    // first slot row (row 0 sits at yNetwork=10, the inner area starts at 7); expanded has none
    if (size == NetworkScreenSize.EXPANDED) {
      return gui.getGuiTop() + yNetwork;
    }
    return gui.getGuiTop() + 7;
  }

  private int scrollbarH() {
    // height of the item container's inner area (matches the panel art, not just the slot rows)
    switch (size) {
      case NORMAL:
        return 84; // rows 10..82 plus the 3px/9px inner padding of request.png
      case LARGE:
        return 148; // 8 rows plus 3px/1px inner padding of inventory.png
      default:
        return getLines() * SsnConsts.SQ; // EXPANDED: 21 rows, no extra padding
    }
  }

  private int contentHeight() {
    // add the same padding the viewport has, so maxScroll stays (maxPage-1)*SQ and the thumb
    // reaches both ends exactly
    return Math.max(getLines(), totalRows) * SsnConsts.SQ + (scrollbarH() - getLines() * SsnConsts.SQ);
  }

  private int thumbHeight() {
    int viewH = scrollbarH();
    int t = (int) ((float) (viewH * viewH) / (float) contentHeight());
    return Mth.clamp(t, SCROLLBAR_MIN_THUMB, viewH - 8);
  }

  private int thumbY() {
    int viewH = scrollbarH();
    int thumb = thumbHeight();
    int maxScroll = contentHeight() - viewH;
    if (maxScroll <= 0) {
      return scrollbarY();
    }
    int scrollAmount = (page - 1) * SsnConsts.SQ;
    int ty = scrollAmount * (viewH - thumb) / maxScroll + scrollbarY();
    return Math.max(ty, scrollbarY());
  }

  public void renderScrollbar(GuiGraphics ms, int mouseX, int mouseY) {
    if (!canScroll()) {
      return;
    }
    int x = scrollbarX();
    int y = scrollbarY();
    int viewH = scrollbarH();
    int thumb = thumbHeight();
    int ty = thumbY();
    // the three fills AbstractSelectionList::render uses: groove, thumb, light face
    ms.fill(x, y, x + SCROLLBAR_W, y + viewH, 0xFF000000);
    ms.fill(x, ty, x + SCROLLBAR_W, ty + thumb, 0xFF808080);
    ms.fill(x, ty, x + SCROLLBAR_W - 1, ty + thumb - 1, 0xFFC0C0C0);
  }

  public boolean mouseClickedScrollbar(double mouseX, double mouseY, int button) {
    if (button != UtilTileEntity.MOUSE_BTN_LEFT || !canScroll()) {
      return false;
    }
    int x = scrollbarX();
    int y = scrollbarY();
    int viewH = scrollbarH();
    if (mouseX < x - 1 || mouseX >= x + SCROLLBAR_W + 1 || mouseY < y || mouseY >= y + viewH) {
      return false;
    }
    draggingScrollbar = true;
    setPageFromMouse(mouseY);
    return true;
  }

  public boolean mouseDragged(double mouseX, double mouseY, int button) {
    if (!draggingScrollbar) {
      return false;
    }
    setPageFromMouse(mouseY);
    return true;
  }

  public void mouseReleased() {
    draggingScrollbar = false;
  }

  private void setPageFromMouse(double mouseY) {
    int viewH = scrollbarH();
    int thumb = thumbHeight();
    int maxScroll = contentHeight() - viewH;
    int travel = viewH - thumb;
    if (maxScroll <= 0 || travel <= 0) {
      page = 1;
      return;
    }
    // invert vanilla's thumbY -> scrollAmount mapping
    double scrollAmount = (mouseY - scrollbarY() - thumb / 2.0) * maxScroll / travel;
    int p = 1 + (int) Math.round(scrollAmount / SsnConsts.SQ);
    page = Mth.clamp(p, 1, maxPage);
  }

  public void rebuildItemSlots(List<ItemStack> stacksToDisplay) {
    slots = Lists.newArrayList();
    int index = (page - 1) * (getColumns());
    for (int row = 0; row < getLines(); row++) {
      for (int col = 0; col < getColumns(); col++) {
        if (index >= stacksToDisplay.size()) {
          break;
        }
        int in = index;
        slots.add(new ItemSlotNetwork(gui, stacksToDisplay.get(in),
            gui.getGuiLeft() + xNetwork + col * SsnConsts.SQ,
            gui.getGuiTop() + yNetwork + row * SsnConsts.SQ,
            stacksToDisplay.get(in).getCount(),
            gui.getGuiLeft(), gui.getGuiTop(), true));
        index++;
      }
    }
  }

  public boolean inSearchBar(double mouseX, double mouseY) {
    return gui.isInRegion(
        searchBar.getX() - gui.getGuiLeft(), searchBar.getY() - gui.getGuiTop(), // x, y
        searchBar.getWidth(), searchBar.getHeight(), // width, height
        mouseX, mouseY);
  }

  private void initJei() {
    try {
      if (gui != null && searchBar != null && gui.isJeiSearchSynced()) {
        Optional<String> searchResult = searchHandlers.stream().map(ISearchHandler::getSearch).findFirst();
        searchResult.ifPresent(s -> searchBar.setValue(s));
      }
    }
    catch (Exception e) {
      StorageNetworkMod.LOGGER.error("Search bar error ", e);
    }
  }

  public void syncTextToJei() {
    if (ModList.get().isLoaded("jei") && gui.isJeiSearchSynced()) {
      searchHandlers.forEach((handler) -> handler.setSearch(searchBar.getValue()));
    }
  }

  public void drawGuiContainerForegroundLayer(GuiGraphics ms, int mouseX, int mouseY, Font font) {
    if (hoveredSlot >= 0 && hoveredSlot < slots.size()) {
      slots.get(hoveredSlot).drawTooltip(ms, mouseX, mouseY);
      return; // slots and btns do not overlap
    }
    // 
    MutableComponent tooltip = null;
    if (directionBtn != null && directionBtn.isMouseOver(mouseX, mouseY)) {
      tooltip = Component.translatable("gui.storagenetwork.sort");
    }
    else if (sortBtn != null && sortBtn.isMouseOver(mouseX, mouseY)) {
      tooltip = Component.translatable("gui.storagenetwork.req.tooltip_" + gui.getSort().name().toLowerCase());
    }
    else if (clearGridBtn != null && clearGridBtn.isMouseOver(mouseX, mouseY)) {
      tooltip = Component.translatable("gui.storagenetwork.req.tooltip_cleargrid");
    }
    else if (focusBtn != null && focusBtn.isMouseOver(mouseX, mouseY)) {
      tooltip = Component.translatable("gui.storagenetwork.autofocus.tooltip." + gui.getAutoFocus());
    }
    else if (ModList.get().isLoaded("jei") && jeiBtn != null && jeiBtn.isMouseOver(mouseX, mouseY)) {
      tooltip = Component.translatable(gui.isJeiSearchSynced() ? "gui.storagenetwork.fil.tooltip_jei_on" : "gui.storagenetwork.fil.tooltip_jei_off");
    }
    else if (this.inSearchBar(mouseX, mouseY)) {
      //tooltip = new TranslationTextComponent("gui.storagenetwork.fil.tooltip_clear");
      if (!Screen.hasShiftDown()) {
        tooltip = Component.translatable("gui.storagenetwork.shift");
      }
      else {
        List<Component> lis = Lists.newArrayList();
        lis.add(Component.translatable("gui.storagenetwork.fil.tooltip_mod")); //@
        lis.add(Component.translatable("gui.storagenetwork.fil.tooltip_tooltip")); //#
        lis.add(Component.translatable("gui.storagenetwork.fil.tooltip_tags")); //$
        lis.add(Component.translatable("gui.storagenetwork.fil.tooltip_clear")); //clear
        ms.renderTooltip(font, lis, Optional.empty(), mouseX - gui.getGuiLeft(), mouseY - gui.getGuiTop());
        return; // all done, we have our tts rendered
      }
    }
    //do we have a tooltip
    if (tooltip != null) {
      ms.renderTooltip(font, Lists.newArrayList(tooltip), Optional.empty(), mouseX - gui.getGuiLeft(), mouseY - gui.getGuiTop());
    }
  }

  /**
   * O(1) mouse -> slot lookup. The old code ran a full region test on every slot twice per
   * frame (once for the tooltip pass, once for the render pass); on the expanded screen that
   * was 1000+ hit tests per frame.
   */
  private int getSlotAt(double mouseX, double mouseY) {
    if (slots.isEmpty()) {
      return -1;
    }
    double relX = mouseX - (gui.getGuiLeft() + xNetwork);
    double relY = mouseY - (gui.getGuiTop() + yNetwork);
    if (relX < 0 || relY < 0) {
      return -1;
    }
    int col = (int) (relX / SsnConsts.SQ);
    int row = (int) (relY / SsnConsts.SQ);
    if (col >= getColumns() || row >= getLines()) {
      return -1;
    }
    // slots are 16x16 inside an 18x18 cell, keep the original dead gap behaviour
    if (relX - col * SsnConsts.SQ >= 16 || relY - row * SsnConsts.SQ >= 16) {
      return -1;
    }
    int index = row * getColumns() + col;
    return index < slots.size() ? index : -1;
  }

  public void renderItemSlots(GuiGraphics ms, int mouseX, int mouseY, Font font) {
    stackUnderMouse = ItemStack.EMPTY;
    hoveredSlot = getSlotAt(mouseX, mouseY);
    for (int i = 0; i < slots.size(); i++) {
      ItemSlotNetwork slot = slots.get(i);
      boolean hovered = i == hoveredSlot;
      slot.drawSlot(ms, font, hovered);
      if (hovered) {
        stackUnderMouse = slot.getStack();
      }
    }
  }

  public boolean charTyped(char typedChar, int keyCode) {
    if (searchBar.isFocused() && searchBar.charTyped(typedChar, keyCode)) {
      requestNetworkRefresh();
      syncTextToJei();
      return true;
    }
    return false;
  }

  /**
   * Ask the server for a fresh stack list, throttled: every keystroke used to fire a full
   * list packet (one ItemStack NBT blob per item type), which is what made typing in the
   * search bar stutter on big networks. Local filtering already happens instantly.
   */
  private void requestNetworkRefresh() {
    long now = System.currentTimeMillis();
    if (now - lastListRequest < 500L) {
      return;
    }
    lastListRequest = now;
    PacketRegistry.INSTANCE.sendToServer(new RequestMessage(0, ItemStack.EMPTY, false, false));
  }

  public void mouseClicked(double mouseX, double mouseY, int mouseButton) {
    searchBar.setFocused(false);
    if (inSearchBar(mouseX, mouseY)) {
      searchBar.setFocused(true);
      if (mouseButton == UtilTileEntity.MOUSE_BTN_RIGHT) {
        clearSearch();
        return;
      }
    }
    LocalPlayer player = Minecraft.getInstance().player;
    if (player == null || !this.canClick()) {
      return;
    }
    ItemStack stackCarriedByMouse = player.containerMenu.getCarried();
    if (!stackUnderMouse.isEmpty()
        && (mouseButton == UtilTileEntity.MOUSE_BTN_LEFT || mouseButton == UtilTileEntity.MOUSE_BTN_RIGHT)
        && stackCarriedByMouse.isEmpty()) {
      // Request an item (from the network) if we are in the upper section of the GUI 
      PacketRegistry.INSTANCE.sendToServer(new RequestMessage(mouseButton, this.stackUnderMouse.copy(), Screen.hasShiftDown(),
          Screen.hasAltDown() || Screen.hasControlDown()));
      this.lastClick = System.currentTimeMillis();
    }
    else if ((mouseButton == UtilTileEntity.MOUSE_BTN_LEFT || mouseButton == UtilTileEntity.MOUSE_BTN_RIGHT)
        && !stackCarriedByMouse.isEmpty() && inField((int) mouseX, (int) mouseY)) {
      // Insert the item held by the mouse into the network (left = whole stack, right = one).
      // Middle / other buttons must NOT insert (they used to wipe the carried stack).
      PacketRegistry.INSTANCE.sendToServer(new InsertMessage(0, mouseButton));
      this.lastClick = System.currentTimeMillis();
    }
  }

  private boolean inField(int mouseX, int mouseY) {
    int fieldHeight = 0;
    switch (size) {
      case NORMAL:
        fieldHeight = 90;
      break;
      case LARGE:
        fieldHeight = 172;
      break;
      case EXPANDED:
        fieldHeight = 390;
      break;
    }
    boolean inField = mouseX > (gui.getGuiLeft() + 7) && mouseX < (gui.getGuiLeft() + this.scrollWidth - 7)
        && mouseY > (gui.getGuiTop() + 7) && mouseY < (gui.getGuiTop() + fieldHeight);
    return inField;
  }

  public void sortStackWrappers(List<ItemStack> stacksToDisplay) {
    final int mul = gui.getDownwards() ? -1 : 1;
    final EnumSortType sortType = gui.getSort();
    if (sortType == EnumSortType.AMOUNT) {
      // counts are already on the stack, no key table needed
      Collections.sort(stacksToDisplay, (a, b) -> Integer.compare(b.getCount(), a.getCount()) * mul);
      return;
    }
    // getHoverName().getString() / mod lookup used to run inside the comparator, i.e.
    // O(n log n) component->string conversions per rebuild. Build the key table once instead.
    final Map<ItemStack, String> keys = new IdentityHashMap<>(Math.max(16, stacksToDisplay.size() * 2));
    for (ItemStack stack : stacksToDisplay) {
      keys.put(stack, sortType == EnumSortType.NAME
          ? stack.getHoverName().getString()
          : UtilTileEntity.getModNameForItem(stack.getItem()));
    }
    Collections.sort(stacksToDisplay, new Comparator<ItemStack>() {

      @Override
      public int compare(ItemStack a, ItemStack b) {
        return keys.get(a).compareToIgnoreCase(keys.get(b)) * mul;
      }
    });
  }

  public void render() {
    switch (gui.getSort()) {
      case AMOUNT:
        sortBtn.setTextureId(TextureEnum.SORT_AMT);
      break;
      case MOD:
        sortBtn.setTextureId(TextureEnum.SORT_MOD);
      break;
      case NAME:
        sortBtn.setTextureId(TextureEnum.SORT_NAME);
      break;
    }
    if (this.clearGridBtn != null) {}
    focusBtn.setTextureId(gui.getAutoFocus() ? TextureEnum.RED : TextureEnum.GREY);
    directionBtn.setTextureId(gui.getDownwards() ? TextureEnum.SORT_DOWN : TextureEnum.SORT_UP);
    if (jeiBtn != null && ModList.get().isLoaded("jei")) {
      jeiBtn.setTextureId(gui.isJeiSearchSynced() ? TextureEnum.JEI_GREEN : TextureEnum.JEI_RED);
    }
  }

  protected static final int W = 256;
  //i know they could all be in the same png file and i pull out sprites from it, but split images is easier to work with
  public static final TileableTexture head = new TileableTexture(new ResourceLocation(StorageNetworkMod.MODID, "textures/gui/expandable_head.png"), W, 10);
  public static final TileableTexture head_right = new TileableTexture(new ResourceLocation(StorageNetworkMod.MODID, "textures/gui/expandable_head_right.png"), W, 10);
  public static final TileableTexture row = new TileableTexture(new ResourceLocation(StorageNetworkMod.MODID, "textures/gui/expandable_row.png"), W, SsnConsts.SQ);
  public static final TileableTexture row_right = new TileableTexture(new ResourceLocation(StorageNetworkMod.MODID, "textures/gui/expandable_row_right.png"), W, SsnConsts.SQ);
  public static final TileableTexture crafting = new TileableTexture(new ResourceLocation(StorageNetworkMod.MODID, "textures/gui/expandable_crafting.png"), W, 66);
  public static final TileableTexture crafting_right = new TileableTexture(new ResourceLocation(StorageNetworkMod.MODID, "textures/gui/expandable_crafting_right.png"), W, 66);
  public static final TileableTexture player = new TileableTexture(new ResourceLocation(StorageNetworkMod.MODID, "textures/gui/expandable_player.png"), 176, 84);

  protected void blitSegment(GuiGraphics ms, TileableTexture tt, int xpos, int ypos) {
    ms.blit(tt.texture(), xpos, ypos, 0, 0, tt.width(), tt.height());
  }

  public void renderBgExpanded(GuiGraphics ms, float partialTicks, int mouseX, int mouseY, int xCenter, int yCenter) {
    //render the top
    int xpos = xCenter;
    int ypos = yCenter;
    blitSegment(ms, head, xpos, ypos);
    blitSegment(ms, head_right, xpos + W, ypos);
    ypos += head.height();
    //render the rows
    for (int line = 0; line < this.getLines(); line++) {
      blitSegment(ms, row, xpos, ypos);
      blitSegment(ms, row_right, xpos + W, ypos);
      ypos += row.height();
    }
    blitSegment(ms, crafting, xpos, ypos);
    blitSegment(ms, crafting_right, xpos + W, ypos);
    ypos += crafting.height() - 4;
    blitSegment(ms, player, xpos, ypos);
  }
}
