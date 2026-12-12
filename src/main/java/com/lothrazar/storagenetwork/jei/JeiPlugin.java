package com.lothrazar.storagenetwork.jei;

import java.util.Optional;
import com.lothrazar.storagenetwork.StorageNetworkMod;
import com.lothrazar.storagenetwork.block.expand.ContainerNetworkInventoryExpanded;
import com.lothrazar.storagenetwork.block.request.ContainerNetworkCraftingTable;
import com.lothrazar.storagenetwork.gui.ISearchHandler;
import com.lothrazar.storagenetwork.gui.NetworkWidget;
import com.lothrazar.storagenetwork.item.remote.ContainerNetworkCraftingRemote;
import com.lothrazar.storagenetwork.item.remote.ContainerNetworkExpandedRemote;
import com.lothrazar.storagenetwork.registry.SsnRegistry;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.gui.handlers.IGuiProperties;
import mezz.jei.api.gui.handlers.IScreenHandler;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import com.lothrazar.storagenetwork.block.AbstractNetworkScreen;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.MenuType;

@mezz.jei.api.JeiPlugin
public class JeiPlugin implements IModPlugin {

  public static IJeiRuntime runtime = null;

  @Override
  public ResourceLocation getPluginUid() {
    return new ResourceLocation(StorageNetworkMod.MODID, "jei");
  }

  @Override
  public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
    runtime = jeiRuntime;
  }

  @Override
  public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration) {
    //    registration.addUniversalRecipeTransferHandler(null);
    // new non-universal
    //table
    registration.addRecipeTransferHandler(new RequestRecipeTransferHandler<ContainerNetworkCraftingTable>() {

      @Override
      public Class<? extends ContainerNetworkCraftingTable> getContainerClass() {
        return ContainerNetworkCraftingTable.class;
      }

      @Override
      public Optional<MenuType<ContainerNetworkCraftingTable>> getMenuType() {
        return Optional.of(SsnRegistry.Menus.REQUEST.get());
      }
    }, RecipeTypes.CRAFTING);
    //expanded
    registration.addRecipeTransferHandler(new RequestRecipeTransferHandler<ContainerNetworkInventoryExpanded>() {

      @Override
      public Class<? extends ContainerNetworkInventoryExpanded> getContainerClass() {
        return ContainerNetworkInventoryExpanded.class;
      }

      @Override
      public Optional<MenuType<ContainerNetworkInventoryExpanded>> getMenuType() {
        return Optional.of(SsnRegistry.Menus.REQUEST_EXPANDED.get());
      }
    }, RecipeTypes.CRAFTING);
    registration.addRecipeTransferHandler(new RequestRecipeTransferHandler<ContainerNetworkExpandedRemote>() {

      @Override
      public Class<? extends ContainerNetworkExpandedRemote> getContainerClass() {
        return ContainerNetworkExpandedRemote.class;
      }

      @Override
      public Optional<MenuType<ContainerNetworkExpandedRemote>> getMenuType() {
        return Optional.of(SsnRegistry.Menus.EXPANDED_REMOTE.get());
      }
    }, RecipeTypes.CRAFTING);
    //remote
    registration.addRecipeTransferHandler(new RequestRecipeTransferHandler<ContainerNetworkCraftingRemote>() {

      @Override
      public Class<? extends ContainerNetworkCraftingRemote> getContainerClass() {
        return ContainerNetworkCraftingRemote.class;
      }

      @Override
      public Optional<MenuType<ContainerNetworkCraftingRemote>> getMenuType() {
        return Optional.of(SsnRegistry.Menus.CRAFTING_REMOTE.get());
      }
    }, RecipeTypes.CRAFTING);
  }

  /**
   * Give JEI the GUI geometry of every storage-network screen directly. Without this, JEI treats a
   * screen whose menu is a RecipeBookMenu as a vanilla recipe-book screen and tries to read its
   * RecipeBookComponent (which our custom screens don't expose) → NullPointerException in
   * ScreenHelper.getBookArea. Providing IGuiProperties makes JEI use our geometry and skip that path.
   */
  @Override
  @SuppressWarnings({"unchecked", "rawtypes"})
  public void registerGuiHandlers(IGuiHandlerRegistration registration) {
    registration.addGuiScreenHandler((Class) AbstractNetworkScreen.class, (IScreenHandler) new NetworkScreenProperties());
  }

  private static final class NetworkScreenProperties implements IScreenHandler<Screen> {

    @Override
    public IGuiProperties apply(Screen screen) {
      final Class<? extends Screen> cls = screen.getClass();
      int left = 0;
      int top = 0;
      int xs = screen.width;
      int ys = screen.height;
      if (screen instanceof AbstractContainerScreen<?> c) {
        left = c.getGuiLeft();
        top = c.getGuiTop();
        xs = c.getXSize();
        ys = c.getYSize();
      }
      final int gl = left, gt = top, gx = xs, gy = ys, sw = screen.width, sh = screen.height;
      return new IGuiProperties() {

        @Override
        public Class<? extends Screen> getScreenClass() {
          return cls;
        }

        @Override
        public int getGuiLeft() {
          return gl;
        }

        @Override
        public int getGuiTop() {
          return gt;
        }

        @Override
        public int getGuiXSize() {
          return gx;
        }

        @Override
        public int getGuiYSize() {
          return gy;
        }

        @Override
        public int getScreenWidth() {
          return sw;
        }

        @Override
        public int getScreenHeight() {
          return sh;
        }
      };
    }
  }

  static {
    NetworkWidget.searchHandlers.add(new ISearchHandler() {

      @Override
      public void setSearch(String text) {
        if (runtime != null) {
          if (runtime.getIngredientFilter() != null) {
            runtime.getIngredientFilter().setFilterText(text);
          }
        }
      }

      @Override
      public String getSearch() {
        if (runtime != null) {
          if (runtime.getIngredientFilter() != null) {
            return runtime.getIngredientFilter().getFilterText();
          }
        }
        return "";
      }

      @Override
      public String getName() {
        return "JEI";
      }
    });
  }
}
