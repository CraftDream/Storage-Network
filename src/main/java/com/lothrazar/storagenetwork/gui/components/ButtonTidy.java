package com.lothrazar.storagenetwork.gui.components;

import com.lothrazar.storagenetwork.StorageNetworkMod;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * 16x16 button with the same cable.png background as this GUI's other buttons, showing a small
 * "funnel / collapse" icon (three shrinking bars) that represents tidying + merging stacks.
 */
public class ButtonTidy extends Button {

  private static final int SIZE = 16;
  private static final ResourceLocation TEXTURE = new ResourceLocation(StorageNetworkMod.MODID, "textures/gui/cable.png");
  private static final int LIGHT = 0xFFEDEDED;
  private static final int SHADOW = 0xFF3A3A3A;

  public ButtonTidy(int xPos, int yPos, OnPress handler, CreateNarration narration) {
    super(xPos, yPos, SIZE, SIZE, Component.empty(), handler, narration);
  }

  private int backgroundIndex() {
    if (!this.active) {
      return 0;
    }
    return this.isHoveredOrFocused() ? 2 : 1;
  }

  @Override
  public void renderWidget(GuiGraphics ms, int mouseX, int mouseY, float partial) {
    RenderSystem.setShader(GameRenderer::getPositionTexShader);
    RenderSystem.setShaderTexture(0, TEXTURE);
    RenderSystem.enableBlend();
    ms.blit(TEXTURE, getX(), getY(), 160 + SIZE * backgroundIndex(), 52, this.width, this.height);
    int x = getX();
    int y = getY();
    // funnel / collapse: three horizontal bars, each narrower than the last
    ms.fill(x + 3, y + 3, x + 13, y + 5, LIGHT);
    ms.fill(x + 3, y + 5, x + 13, y + 6, SHADOW);
    ms.fill(x + 5, y + 7, x + 11, y + 9, LIGHT);
    ms.fill(x + 5, y + 9, x + 11, y + 10, SHADOW);
    ms.fill(x + 7, y + 11, x + 9, y + 13, LIGHT);
    ms.fill(x + 7, y + 13, x + 9, y + 14, SHADOW);
  }
}
