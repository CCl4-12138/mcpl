package cn.mcpl;

import cn.mcpl.config.McplConfig;
import cn.mcpl.line.LineBlock;
import cn.mcpl.line.LineBlockEntity;
import cn.mcpl.line.LineDebugCommands;
import cn.mcpl.line.menu.LineMenu;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.flag.FeatureFlags;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredRegister;

/** 模组注册入口，绑定控制器、菜单、对外接口和事件。 */
@Mod(McplMod.MOD_ID)
public final class McplMod {
    public static final String MOD_ID = "mcpl";
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MOD_ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
    private static final DeferredRegister<CreativeModeTab> CREATIVE_TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MOD_ID);
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MOD_ID);
    private static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, MOD_ID);

    public static final String CONTROLLER_ID = "production_line";
    public static final net.neoforged.neoforge.registries.DeferredBlock<LineBlock> CONTROLLER = BLOCKS.register(CONTROLLER_ID,
          () -> new LineBlock(BlockBehaviour.Properties.of().strength(4, 10).noOcclusion()));
    public static final net.neoforged.neoforge.registries.DeferredItem<BlockItem> CONTROLLER_ITEM = ITEMS.register(CONTROLLER_ID,
          () -> new BlockItem(CONTROLLER.get(), new Item.Properties()));
    public static final java.util.function.Supplier<BlockEntityType<LineBlockEntity>> LINE_ENTITY = ENTITIES.register(CONTROLLER_ID,
          () -> BlockEntityType.Builder.of(LineBlockEntity::new, CONTROLLER.get()).build(null));
    public static final java.util.function.Supplier<MenuType<LineMenu>> LINE_MENU = MENUS.register(CONTROLLER_ID,
          () -> new MenuType<>(LineMenu::openClient, FeatureFlags.DEFAULT_FLAGS));

    public McplMod(IEventBus bus, ModContainer container) {
        container.registerConfig(ModConfig.Type.SERVER, McplConfig.SPEC);
        BLOCKS.register(bus);
        ITEMS.register(bus);
        CREATIVE_TABS.register("main", () -> CreativeModeTab.builder()
              .title(Component.translatable("itemGroup.mcpl.main"))
              .icon(() -> new ItemStack(CONTROLLER_ITEM.get()))
              .displayItems((parameters, output) -> output.accept(CONTROLLER_ITEM))
              .build());
        CREATIVE_TABS.register(bus);
        ENTITIES.register(bus);
        MENUS.register(bus);
        bus.addListener(this::registerCapabilities);
        bus.addListener(this::creativeTab);
        bus.addListener(LineMenu::registerPackets);
        NeoForge.EVENT_BUS.addListener(LineDebugCommands::register);
    }

    private void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.BLOCK,
              LINE_ENTITY.get(), LineBlockEntity::energyPort);
        event.registerBlockEntity(net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK,
              LINE_ENTITY.get(), LineBlockEntity::fluidPort);
        event.registerBlockEntity(mekanism.common.capabilities.Capabilities.CHEMICAL.block(),
              LINE_ENTITY.get(), LineBlockEntity::chemicalPort);
        event.registerBlockEntity(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK,
              LINE_ENTITY.get(), LineBlockEntity::itemPort);
    }

    private void creativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            event.accept(CONTROLLER_ITEM);
        }
    }
}
