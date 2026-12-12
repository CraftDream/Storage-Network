package com.lothrazar.storagenetwork.block;

import java.util.List;
import com.lothrazar.storagenetwork.StorageNetworkMod;
import com.lothrazar.storagenetwork.api.IGuiNetwork;
import com.lothrazar.storagenetwork.gui.ContainerNetwork;
import com.lothrazar.storagenetwork.gui.NetworkScreenSize;
import com.lothrazar.storagenetwork.gui.TileableTexture;
import com.lothrazar.storagenetwork.gui.components.TextboxInteger;
import com.lothrazar.storagenetwork.jei.JeiHooks;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ImageButton;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeUpdateListener;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.item.ItemStack;

public abstract class AbstractNetworkScreen<T extends AbstractContainerMenu> extends AbstractContainerScreen<T> implements IGuiNetwork, RecipeUpdateListener {

  private static final ResourceLocation RECIPE_BUTTON_LOCATION = new ResourceLocation("textures/gui/recipe_button.png");
  protected RecipeBookComponent recipeBookComponent;
  private boolean widthTooNarrow;

  public AbstractNetworkScreen(T container, Inventory inv, Component name) {
    super(container, inv, name);
  }

  /**
   * Only the classic-sized crafting terminals get the vanilla recipe book. The inventory/storage
   * remotes do not craft, and the "expanded" screens draw their background procedurally so they
   * are handled separately.
   */
  private boolean supportsRecipeBook() {
    // Only the classic-sized crafting terminals get the vanilla recipe book. (JEI compatibility is
    // handled by the JEI screen-properties handler in JeiPlugin, so a RecipeBookMenu screen no longer
    // makes JEI crash trying to read a recipe book component it can't find.)
    return this.menu instanceof ContainerNetwork cn
        && cn.isCrafting()
        && getNetwork().getSize() != NetworkScreenSize.EXPANDED;
  }

  @Override
  public void init() {
    super.init();
    if (!supportsRecipeBook()) {
      this.recipeBookComponent = null;
      return;
    }
    this.widthTooNarrow = this.width < 379;
    this.recipeBookComponent = new RecipeBookComponent();
    // Bottom-align the book with the panel: the component lays the book out vertically at
    // (height - 166) / 2, so inflating the height we pass by (imageHeight - 166) shifts the whole
    // book (background + search box + tabs + hit boxes) down by (imageHeight - 166) / 2, putting
    // its bottom edge flush with the panel bottom.
    int bookHeight = this.height + (this.imageHeight - RecipeBookComponent.IMAGE_HEIGHT);
    this.recipeBookComponent.init(this.width, bookHeight, this.minecraft, this.widthTooNarrow, (RecipeBookMenu<?>) this.menu);
    this.leftPos = this.recipeBookComponent.updateScreenPosition(this.width, this.imageWidth);
    ImageButton button = new ImageButton(this.leftPos + 9, this.topPos + 127, 20, 18, 0, 0, 19, RECIPE_BUTTON_LOCATION,
        (btn) -> {
          int oldLeft = this.leftPos;
          this.recipeBookComponent.toggleVisibility();
          this.leftPos = this.recipeBookComponent.updateScreenPosition(this.width, this.imageWidth);
          int delta = this.leftPos - oldLeft;
          if (delta != 0) {
            getNetwork().shiftWidgets(delta);
          }
          ((ImageButton) btn).setPosition(this.leftPos + 9, this.topPos + 127);
        });
    this.addRenderableWidget(button);
    this.addWidget(this.recipeBookComponent);
    this.setInitialFocus(this.recipeBookComponent);
  }

  @Override
  public void setStacks(List<ItemStack> stacks) {
    getNetwork().setStacks(stacks);
  }

  @Override
  public void drawGradient(GuiGraphics ms, int x, int y, int x2, int y2, int u, int v) {
    ms.fillGradient(x, y, x2, y2, u, v);
  }

  @Override
  public boolean charTyped(char typedChar, int keyCode) {
    if (getNetwork().charTyped(typedChar, keyCode)) {
      return true;
    }
    return super.charTyped(typedChar, keyCode);
  }

  @Override
  public boolean keyPressed(int keyCode, int scanCode, int b) {
    InputConstants.Key mouseKey = InputConstants.getKey(keyCode, scanCode);
    if (keyCode == TextboxInteger.KEY_ESC) {
      minecraft.player.closeContainer();
      return true; // Forge MC-146650: Needs to return true when the key is handled.
    }
    if (getNetwork().searchBar.isFocused()) {
      if (keyCode == TextboxInteger.KEY_BACKSPACE) { // BACKSPACE
        getNetwork().syncTextToJei();
      }
      getNetwork().searchBar.keyPressed(keyCode, scanCode, b);
      return true;
    }
    else if (!getNetwork().stackUnderMouse.isEmpty()) {
      try {
        JeiHooks.testJeiKeybind(mouseKey, getNetwork().stackUnderMouse);
      }
      catch (Throwable e) {
        StorageNetworkMod.LOGGER.error("Error thrown from JEI API ", e);
      }
    }
    //Regardless of above branch, also check this
    if (minecraft.options.keyInventory.isActiveAndMatches(mouseKey)) {
      minecraft.player.closeContainer();
      return true; // Forge MC-146650: Needs to return true when the key is handled.
    }
    return super.keyPressed(keyCode, scanCode, b);
  }

  // used by ItemSlotNetwork and NetworkWidget
  @Override
  public boolean isInRegion(int x, int y, int width, int height, double mouseX, double mouseY) {
    return super.isHovering(x, y, width, height, mouseX, mouseY);
  }

  public boolean isScrollable(double x, double y) {
    return isHovering(getNetwork().xNetwork, getNetwork().yNetwork,
        this.width, getNetwork().scrollHeight,
        x, y);
  }

  @Override
  public boolean mouseScrolled(double x, double y, double mouseButton) {
    super.mouseScrolled(x, y, mouseButton);
    //<0 going down
    // >0 going up
    if (isScrollable(x, y) && mouseButton != 0) {
      getNetwork().mouseScrolled(mouseButton);
    }
    return true;
  }

  @Override
  public boolean mouseClicked(double mouseX, double mouseY, int mouseButton) {
    if (recipeBookComponent != null && recipeBookComponent.mouseClicked(mouseX, mouseY, mouseButton)) {
      this.setFocused(recipeBookComponent);
      return true;
    }
    if (widthTooNarrow && recipeBookComponent != null && recipeBookComponent.isVisible()) {
      return true;
    }
    if (getNetwork().mouseClickedScrollbar(mouseX, mouseY, mouseButton)) {
      return true;
    }
    super.mouseClicked(mouseX, mouseY, mouseButton);
    getNetwork().mouseClicked(mouseX, mouseY, mouseButton);
    return true;
  }

  @Override
  public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
    if (getNetwork().mouseDragged(mouseX, mouseY, button)) {
      return true;
    }
    return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
  }

  @Override
  public boolean mouseReleased(double mouseX, double mouseY, int button) {
    getNetwork().mouseReleased();
    return super.mouseReleased(mouseX, mouseY, button);
  }

  @Override
  protected boolean hasClickedOutside(double mouseX, double mouseY, int guiLeft, int guiTop, int mouseButton) {
    if (recipeBookComponent != null && recipeBookComponent.hasClickedOutside(mouseX, mouseY, this.leftPos, this.topPos, this.imageWidth, this.imageHeight, mouseButton)) {
      return true;
    }
    return super.hasClickedOutside(mouseX, mouseY, guiLeft, guiTop, mouseButton);
  }

  @Override
  protected boolean isHovering(int x, int y, int width, int height, double mouseX, double mouseY) {
    return !(widthTooNarrow && recipeBookComponent != null && recipeBookComponent.isVisible())
        && super.isHovering(x, y, width, height, mouseX, mouseY);
  }

  @Override
  public void containerTick() {
    super.containerTick();
    if (recipeBookComponent != null) {
      recipeBookComponent.tick();
    }
  }

  @Override
  public void recipesUpdated() {
    if (recipeBookComponent != null) {
      recipeBookComponent.recipesUpdated();
    }
  }

  @Override
  public RecipeBookComponent getRecipeBookComponent() {
    return recipeBookComponent;
  }

  @Deprecated
  protected void blitSegment(GuiGraphics ms, TileableTexture tt, int xpos, int ypos) {
    ms.blit(tt.texture(), xpos, ypos, 0, 0, tt.width(), tt.height());
  }

  @Override
  public void render(GuiGraphics ms, int mouseX, int mouseY, float partialTicks) {
    this.renderBackground(ms);
    if (recipeBookComponent != null && recipeBookComponent.isVisible() && this.widthTooNarrow) {
      this.renderBg(ms, partialTicks, mouseX, mouseY);
      recipeBookComponent.render(ms, mouseX, mouseY, partialTicks);
    }
    else {
      super.render(ms, mouseX, mouseY, partialTicks);
      if (recipeBookComponent != null) {
        recipeBookComponent.render(ms, mouseX, mouseY, partialTicks);
        recipeBookComponent.renderGhostRecipe(ms, this.leftPos, this.topPos, true, partialTicks);
      }
    }
    this.renderTooltip(ms, mouseX, mouseY);
    if (recipeBookComponent != null) {
      recipeBookComponent.renderTooltip(ms, this.leftPos, this.topPos, mouseX, mouseY);
    }
    getNetwork().searchBar.render(ms, mouseX, mouseY, partialTicks);
    getNetwork().render();
  }

  @Override
  public void renderStackTooltip(GuiGraphics ms, ItemStack stack, int mousex, int mousey) {
    ms.renderTooltip(font, stack, mousex, mousey);
  }

  @Override
  public void renderLabels(GuiGraphics ms, int mouseX, int mouseY) {
    getNetwork().drawGuiContainerForegroundLayer(ms, mouseX, mouseY, font);
  }
}
