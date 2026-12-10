package com.lothrazar.storagenetwork.gui.slot;

import com.lothrazar.storagenetwork.api.IGuiPrivate;
import com.lothrazar.storagenetwork.util.UtilInventory;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.item.ItemStack;

/**
 * used as the MAIN grid in the network item display
 * <p>
 * also as ghost/filter items in the cable filter slots
 */
public class ItemSlotNetwork {

  private final int x;
  private final int y;
  private int size;
  private final int guiLeft;
  private final int guiTop;
  private boolean showNumbers;
  private final IGuiPrivate parent;
  private ItemStack stack;
  private String amountCache;
  private int amountCacheSize = -1;
  private boolean amountCacheShift;

  public ItemSlotNetwork(IGuiPrivate parent, ItemStack stack, int x, int y, int size, int guiLeft, int guiTop, boolean number) {
    this.x = x;
    this.y = y;
    this.size = size;
    this.guiLeft = guiLeft;
    this.guiTop = guiTop;
    setShowNumbers(number);
    this.parent = parent;
    setStack(stack);
  }

  public boolean isMouseOverSlot(int mouseX, int mouseY) {
    return parent.isInRegion(x - guiLeft, y - guiTop, 16, 16, mouseX, mouseY);
  }

  public void drawSlot(GuiGraphics poseStack, Font font, int mx, int my) {
    drawSlot(poseStack, font, isMouseOverSlot(mx, my));
  }

  /**
   * @param hovered
   *          pre-computed by NetworkWidget (O(1) grid math) so the slot does not have to
   *          run its own hit test, and so the amount string is only formatted when the
   *          stack or the shift state actually changed.
   */
  public void drawSlot(GuiGraphics poseStack, Font font, boolean hovered) {
    if (!getStack().isEmpty()) {
      //      poseStack.pushPose();
      final float scale = 0.85F;
      boolean showCount = isShowNumbers() && size > 1;
      if (showCount) {
        PoseStack viewModelPose = RenderSystem.getModelViewStack();
        viewModelPose.pushPose();
        viewModelPose.translate(x + 3, y + 3, 0);
        viewModelPose.scale(scale, scale, scale);
        viewModelPose.translate(-1 * x, -1 * y, 0);
        RenderSystem.applyModelViewMatrix();
        poseStack.renderItemDecorations(font, stack, x, y, getAmountText());
        viewModelPose.popPose();
        RenderSystem.applyModelViewMatrix();
      }
      if (hovered) {
        int j1 = x;
        int k1 = y;
        RenderSystem.colorMask(true, true, true, false);
        poseStack.fillGradient(j1, k1, j1 + 16, k1 + 16, -2130706433, -2130706433);
        //        parent.drawGradient(poseStack, j1, k1, j1 + 16, k1 + 16, -2130706433, -2130706433);
        RenderSystem.colorMask(true, true, true, true);
      }
      poseStack.renderItem(stack, x, y);
      //      Minecraft.getInstance().getItemRenderer().renderAndDecorateItem(poseStack, getStack(), x, y);
      // Durability bar for damaged tools/weapons. Vanilla draws it inside renderItemDecorations,
      // but this widget used to call that only when a count label was needed (size > 1), so
      // damageable items (always stacked to 1) never showed their durability here.
      // An empty label keeps renderItemDecorations from drawing a second count string.
      if (!showCount && stack.isDamaged()) {
        poseStack.renderItemDecorations(font, stack, x, y, "");
      }
    }
  }

  /**
   * Amount label, cached: formatting ran for every visible slot on every frame before.
   */
  private String getAmountText() {
    boolean shift = Screen.hasShiftDown();
    if (amountCache == null || amountCacheSize != size || amountCacheShift != shift) {
      amountCache = shift ? String.valueOf(size) : UtilInventory.formatLargeNumber(size);
      amountCacheSize = size;
      amountCacheShift = shift;
    }
    return amountCache;
  }

  public void drawTooltip(GuiGraphics ms, int mx, int my) {
    if (isMouseOverSlot(mx, my) && !getStack().isEmpty()) {
      parent.renderStackTooltip(ms, getStack(),
          mx - parent.getGuiLeft(),
          my - parent.getGuiTop());
    }
  }

  public ItemStack getStack() {
    return stack;
  }

  public void setStack(ItemStack stack) {
    this.stack = stack;
  }

  public int getSize() {
    return size;
  }

  public void setSize(int size) {
    this.size = size;
  }

  private boolean isShowNumbers() {
    return showNumbers;
  }

  private void setShowNumbers(boolean showNumbers) {
    this.showNumbers = showNumbers;
  }
}
