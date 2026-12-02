package cn.mcpl;

import cn.mcpl.game.LineBlock;
import cn.mcpl.game.LineBlockEntity;
import cn.mcpl.game.LineDefinition;
import cn.mcpl.game.LineMenu;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredRegister;

@Mod(McplMod.MOD_ID)
public final class McplMod {
    public static final String MOD_ID = "mcpl";
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MOD_ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MOD_ID);
    private static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, MOD_ID);

    public static final String LINE_ID = "fusion_line";
    public static final String ENRICHMENT_ID = "enrichment_line";
    public static final String CONTROLLER_ID = "production_line";
    public static final net.neoforged.neoforge.registries.DeferredBlock<LineBlock> CONTROLLER = BLOCKS.register(CONTROLLER_ID,
          () -> new LineBlock(BlockBehaviour.Properties.of().strength(4, 10).noOcclusion()));
    public static final net.neoforged.neoforge.registries.DeferredItem<BlockItem> CONTROLLER_ITEM = ITEMS.register(CONTROLLER_ID,
          () -> new BlockItem(CONTROLLER.get(), new Item.Properties()));
    // Keep the old IDs so existing development worlds can still load their controllers.
    public static final net.neoforged.neoforge.registries.DeferredBlock<LineBlock> LINE = BLOCKS.register(LINE_ID,
          () -> new LineBlock(BlockBehaviour.Properties.of().strength(4, 10).noOcclusion(), LineDefinition.FUSION));
    public static final net.neoforged.neoforge.registries.DeferredItem<BlockItem> LINE_ITEM = ITEMS.register(LINE_ID, () -> new BlockItem(LINE.get(), new Item.Properties()));
    public static final net.neoforged.neoforge.registries.DeferredBlock<LineBlock> ENRICHMENT_LINE = BLOCKS.register(ENRICHMENT_ID,
          () -> new LineBlock(BlockBehaviour.Properties.of().strength(4, 10).noOcclusion(), LineDefinition.ENRICHMENT));
    public static final net.neoforged.neoforge.registries.DeferredItem<BlockItem> ENRICHMENT_ITEM = ITEMS.register(ENRICHMENT_ID,
          () -> new BlockItem(ENRICHMENT_LINE.get(), new Item.Properties()));
    public static final java.util.function.Supplier<BlockEntityType<LineBlockEntity>> LINE_ENTITY = ENTITIES.register(LINE_ID,
          () -> BlockEntityType.Builder.of(LineBlockEntity::new, CONTROLLER.get(), LINE.get(), ENRICHMENT_LINE.get()).build(null));
    public static final java.util.function.Supplier<MenuType<LineMenu>> LINE_MENU = MENUS.register(CONTROLLER_ID,
          () -> IMenuTypeExtension.create(LineMenu::openClient));

    public static boolean isController(net.minecraft.world.item.ItemStack stack) {
        return stack.is(CONTROLLER_ITEM.get()) || stack.is(LINE_ITEM.get()) || stack.is(ENRICHMENT_ITEM.get());
    }

    public McplMod(IEventBus bus) {
        BLOCKS.register(bus);
        ITEMS.register(bus);
        ENTITIES.register(bus);
        MENUS.register(bus);
        bus.addListener(this::registerCapabilities);
        bus.addListener(this::creativeTab);
        bus.addListener(cn.mcpl.game.LinePackets::register);
    }

    private void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.BLOCK,
              LINE_ENTITY.get(), LineBlockEntity::energyPort);
        event.registerBlockEntity(net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK,
              LINE_ENTITY.get(), LineBlockEntity::waterPort);
        event.registerBlockEntity(mekanism.common.capabilities.Capabilities.CHEMICAL.block(),
              LINE_ENTITY.get(), LineBlockEntity::chemicalPort);
        event.registerBlockEntity(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK,
              LINE_ENTITY.get(), LineBlockEntity::itemPort);
    }

    private void creativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            for (LineDefinition definition : LineDefinition.values()) event.accept(LineBlock.controllerItem(definition));
        }
    }
}
