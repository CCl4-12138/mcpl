package cn.mcpl.game;

import cn.mcpl.McplMod;
import com.mojang.serialization.MapCodec;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

public final class LineBlock extends BaseEntityBlock {
    public static final MapCodec<LineBlock> CODEC = simpleCodec(LineBlock::new);
    static final String DEFINITION_TAG = "mcpl_definition";
    private final LineDefinition initialDefinition;

    public LineBlock(Properties properties) { this(properties, LineDefinition.EMPTY); }

    public LineBlock(Properties properties, LineDefinition initialDefinition) {
        super(properties);
        this.initialDefinition = initialDefinition;
    }

    LineDefinition initialDefinition() { return initialDefinition; }

    public static ItemStack controllerItem(LineDefinition definition) {
        ItemStack stack = new ItemStack(McplMod.CONTROLLER_ITEM.get());
        if (definition != LineDefinition.EMPTY) {
            CompoundTag tag = new CompoundTag();
            tag.putString(DEFINITION_TAG, definition.id());
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            stack.set(DataComponents.ITEM_NAME, Component.translatable("mcpl.item.configured", definition.title()));
        }
        return stack;
    }

    @Override protected MapCodec<LineBlock> codec() { return CODEC; }
    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.MODEL; }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<net.minecraft.world.level.block.Block, BlockState> builder) {
        builder.add(BlockStateProperties.HORIZONTAL_FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new LineBlockEntity(pos, state); }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        return level.isClientSide ? null : createTickerHelper(type, McplMod.LINE_ENTITY.get(), LineBlockEntity::tick);
    }

    @Override
    protected List<ItemStack> getDrops(BlockState state, LootParams.Builder builder) {
        BlockEntity entity = builder.getOptionalParameter(LootContextParams.BLOCK_ENTITY);
        return List.of(entity instanceof LineBlockEntity line ? line.brokenDrop(builder.getLevel().registryAccess())
              : controllerItem(initialDefinition));
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moving) {
        if (!level.isClientSide && !moving && !state.is(replacement.getBlock()) && level.getBlockEntity(pos) instanceof LineBlockEntity line) {
            line.releaseOnBreak();
        }
        super.onRemove(state, level, pos, replacement, moving);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        var data = stack.get(DataComponents.CUSTOM_DATA);
        if (!level.isClientSide && data != null && level.getBlockEntity(pos) instanceof LineBlockEntity line) {
            line.loadWithComponents(data.copyTag(), level.registryAccess());
            line.setChanged();
        }
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer server && level.getBlockEntity(pos) instanceof LineBlockEntity line) {
            server.openMenu(line, buffer -> buffer.writeUtf(line.definition().id()));
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
