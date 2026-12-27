package cn.mcpl.line;

import cn.mcpl.line.processing.GraphCapacity;
import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.graphMachine;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.menu.LineMenuTestAccess.acceptView;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.menu.LineMenuTestAccess.command;
import static cn.mcpl.line.tower.TowerTestAccess.firstTower;

import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import java.util.List;
import mekanism.api.RelativeSide;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.tile.transmitter.TileEntityMechanicalPipe;
import mekanism.common.tile.transmitter.TileEntityPressurizedTube;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证节点间物料转运、分流和连线优先级。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class LineTransportGameTests {
    private LineTransportGameTests() {}

    @GameTest(template = "internal_test")
    public static void transportSharesByPriorityAcrossMachinesAndOutlets(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var preset = LineBlueprint.builtin("fusion_fuel").graph();
        var pump = preset.nodes().get(1);
        var separator = preset.nodes().get(2);
        var nodes = List.of(pump, separator, external(4, false, pump.port(GraphDefinition.OUT).material(), "front", 235, 130));
        var links = List.of(new GraphDefinition.Link(2, 4).withPriority(-1), new GraphDefinition.Link(2, 3));
        line.replaceGraph(new GraphDefinition("Internal priority", nodes, links));
        var graph = line.graph;
        var source = graph.nodes.get(2).output();
        var consumer = graph.nodes.get(3);
        var outlet = graph.nodes.get(4).input();
        installMachine(helper, line, 2);
        installMachine(helper, line, 3);
        long needed = GraphCapacity.estimates(line.getLevel(), consumer).get(GraphDefinition.IN).batchStock();
        helper.assertTrue(needed > 0, "Expected a positive requirement for an electrolyzer batch");
        source.insert(needed + 6, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(0) == 0 && graph.moved(1) == needed + 6 && source.amount() == 0 && outlet.amount() == 0,
              "A preferred machine should accept more than one batch");

        outlet.insert(outlet.space(), false);
        source.insert(4, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(source.amount() == 0 && consumer.input().amount() == needed + 10,
              "A full outlet should leave the internal buffer available for surplus");
        consumer.input().insert(consumer.input().space(), false);
        source.insert(4, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(source.amount() == 4 && graph.moved(0) == 0 && graph.moved(1) == 0,
              "Backpressure from both destinations should keep all stock in the source");
        consumer.input().extract(consumer.input().amount(), false);
        outlet.extract(outlet.amount(), false);
        line.replaceGraph(new GraphDefinition("Equal priority", nodes, List.of(links.getFirst().withPriority(0), links.getLast())));
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.moved(0) == 2 && line.graph.moved(1) == 2, "Same-tier outlet and machine must share equally");
        line.graph.nodes.get(2).output().insert(4, false);
        line.replaceGraph(new GraphDefinition("Export priority", nodes, List.of(links.getFirst().withPriority(10), links.getLast())));
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.moved(0) == 4 && line.graph.moved(1) == 0,
              "A higher-priority outlet must be able to take precedence over an internal machine");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void sharedWaterUsesStrictPriorityAndRotatesIntermittentFeeds(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var level = helper.getLevel();
        var preset = LineBlueprint.builtin("hdpe_pellets").graph();
        var separator = preset.nodes().get(2);
        var other = new GraphDefinition.Node(4, separator.kind(), separator.ports(), separator.recipe(), "", 90, 115, separator.machine());
        var nodes = List.of(preset.nodes().getFirst(), separator, other);
        var links = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(1, 4));
        line.replaceGraph(new GraphDefinition("Water split", nodes, links));
        var first = line.graph.nodes.get(3);
        var second = line.graph.nodes.get(4);
        for (var node : List.of(first, second)) {
            var type = Type.SEPARATOR;
            helper.assertTrue(node.devices().installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed"),
                  "Could not install both water consumers");
        }
        var inlet = line.graph.nodes.get(1).output();
        helper.assertTrue(line.graph.portTank(1) == inlet && inlet.capacity() == 96_000,
              "The shared water inlet should scale with both consumers");
        for (int i = 0; i < 4; i++) {
            inlet.insert(1, false);
            line.graph.tick(line, level);
            helper.assertTrue(line.graph.moved(i % 2) == 1, "Intermittent inflow should rotate between equal priorities");
            line.graph.tick(line, level);
        }
        helper.assertTrue(first.input().amount() == 2 && second.input().amount() == 2, "The single-unit feeds were not shared evenly");
        first.input().extract(2, false);
        second.input().extract(2, false);
        long batch = GraphCapacity.estimates(line.getLevel(), second).get(GraphDefinition.IN).batchStock();
        line.replaceGraph(new GraphDefinition("Water priority", nodes, List.of(links.getFirst(), links.getLast().withPriority(10))));
        inlet = line.graph.portTank(1);
        inlet.insert(batch + 1, false);
        line.graph.tick(line, level);
        helper.assertTrue(line.graph.moved(0) == 0 && line.graph.moved(1) == batch + 1,
              "A preferred branch must fill before sharing any excess");
        second.input().insert(second.input().space(), false);
        inlet.insert(batch, false);
        line.graph.tick(line, level);
        helper.assertTrue(line.graph.moved(0) == batch && line.graph.moved(1) == 0, "A full preferred branch must release its share");
        second.input().extract(second.input().amount(), false);
        inlet.insert(batch, false);
        line.graph.tick(line, level);
        helper.assertTrue(line.graph.moved(0) == 0 && line.graph.moved(1) == batch, "The preferred branch never recovered after draining");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void transportSharesNarrowInputAmongActiveSources(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var preset = enrichmentFixture().graph();
        var nodes = new java.util.ArrayList<>(preset.nodes());
        nodes.add(new GraphDefinition.Node(4, GraphDefinition.Kind.INPUT, "", "minecraft:raw_iron", "", "front", 12, 110));
        nodes.add(new GraphDefinition.Node(5, GraphDefinition.Kind.INPUT, "", "minecraft:raw_iron", "", "top", 12, 140));
        var links = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(5, 2),
              new GraphDefinition.Link(4, 2), new GraphDefinition.Link(2, 3));
        line.replaceGraph(new GraphDefinition("Competing feeds", nodes, links));
        var graph = line.graph;
        var target = graph.nodes.get(2);
        var type = Type.ENRICHER;
        helper.assertTrue(target.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
              "Could not install the competing-input fixture");
        for (int id : new int[]{1, 4, 5}) graph.nodes.get(id).output().insert(20, false);
        target.input().insert(target.input().capacity(), false);
        long[] totals = new long[3];
        for (int tick = 0; tick < 9; tick++) {
            target.input().extract(1, false);
            graph.tick(line, helper.getLevel());
            for (int link = 0; link < totals.length; link++) totals[link] += graph.moved(link);
        }
        helper.assertTrue(java.util.Arrays.equals(totals, new long[]{3, 3, 3}), "Each active source should win three turns");
        graph.nodes.get(5).output().extract(Long.MAX_VALUE, false);
        java.util.Arrays.fill(totals, 0);
        for (int tick = 0; tick < 6; tick++) {
            target.input().extract(1, false);
            graph.tick(line, helper.getLevel());
            for (int link = 0; link < totals.length; link++) totals[link] += graph.moved(link);
        }
        helper.assertTrue(java.util.Arrays.equals(totals, new long[]{3, 0, 3}), "An empty source must not bias the remaining sources");
        line.replaceGraph(new GraphDefinition("Preferred source", nodes, List.of(links.getFirst(), links.get(1),
              links.get(2).withPriority(10), links.getLast())));
        target.input().extract(1, false);
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.moved(0) == 0 && line.graph.moved(2) == 1, "The preferred source must win the shared input slot");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void transportConservesWaterAcrossCombinedBranches(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var water = material(Medium.FLUID, "minecraft:water");
        var separator = LineBlueprint.builtin("ethene").graph().nodes().get(2);
        var nodes = List.of(external(1, true, water, "left", 10, 40), external(2, true, water, "back", 10, 90),
              separator, new GraphDefinition.Node(4, separator.kind(), separator.ports(), separator.recipe(), "", 160, 90, separator.machine()));
        var links = List.of(new GraphDefinition.Link(1, 3).withPriority(10), new GraphDefinition.Link(2, 3),
              new GraphDefinition.Link(1, 4), new GraphDefinition.Link(2, 4));
        line.replaceGraph(new GraphDefinition("Combined water branches", nodes, links));
        installMachine(helper, line, 3);
        installMachine(helper, line, 4);
        var graph = line.graph;
        var first = graph.nodes.get(1).output();
        var second = graph.nodes.get(2).output();
        var preferred = graph.nodes.get(3).input();
        var other = graph.nodes.get(4).input();
        preferred.insert(preferred.capacity() - 40, false);
        other.insert(other.capacity() - 120, false);
        first.insert(100, false);
        second.insert(60, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(0) == 40 && graph.moved(1) == 0 && graph.moved(2) == 60 && graph.moved(3) == 60
              && first.amount() == 0 && second.amount() == 0 && preferred.space() == 0 && other.space() == 0,
              "Full preferred branch did not route remaining water through both equal-priority links");

        first.insert(25, false);
        second.insert(15, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(first.amount() == 25 && second.amount() == 15 && graph.moved(2) == 0 && graph.moved(3) == 0,
              "Full outlets consumed or reported water that never moved");
        other.extract(30, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(2) == 15 && graph.moved(3) == 15 && first.amount() == 10 && second.amount() == 0 && other.space() == 0,
              "Reopened outlet did not fairly divide the available space");
        helper.succeed();
    }

    @GameTest(template = "internal_test", timeoutTicks = 180)
    public static void automaticEjectionHonorsMediaAndReservesOutletContainers(GameTestHelper helper) {
        var origin = new BlockPos(2, 1, 2);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var world = helper.getLevel();
        var item = external(1, false, material(Medium.ITEM, "minecraft:iron_ingot"), "front", 90, 48);
        var brine = material(Medium.FLUID, "mekanism:brine");
        var fluid = external(2, false, brine, "left", 90, 90);
        var chemical = external(3, false, material(Medium.CHEMICAL, "mekanism:oxygen"), "right", 90, 130);
        var tower = graphMachine(4, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine",
              material(Medium.FLUID, "minecraft:water"), brine, 40, 90);
        var template = LineBlueprint.builtin("ethene").graph().nodes().get(2);
        var separator = new GraphDefinition.Node(5, template.kind(), template.ports(), template.recipe(), "", 40, 130, template.machine());
        line.replaceGraph(new GraphDefinition("Active outlets", List.of(item, fluid, chemical, tower, separator), List.of(
              new GraphDefinition.Link(4, 2), new GraphDefinition.Link(5, GraphRecipes.SECONDARY, 3, GraphDefinition.IN))));
        installMachine(helper, line, 5);
        var towers = line.graph.nodes.get(4).towers();
        helper.assertTrue(towers.assemble(3, 1, null).equals("mcpl.ok.assembled"), "Could not assemble the outlet's source tower");
        var product = firstTower(towers).output();
        var itemSide = RelativeSide.FRONT.getDirection(line.facing());
        var fluidSide = RelativeSide.LEFT.getDirection(line.facing());
        var chemicalSide = RelativeSide.RIGHT.getDirection(line.facing());
        var itemPos = origin.relative(itemSide);
        var pipePos = origin.relative(fluidSide);
        var tubePos = origin.relative(chemicalSide);
        helper.setBlock(itemPos, Blocks.CHEST);
        helper.setBlock(pipePos, MekanismBlocks.BASIC_MECHANICAL_PIPE.get());
        helper.setBlock(tubePos, MekanismBlocks.BASIC_PRESSURIZED_TUBE.get());
        ChestBlockEntity chest = helper.getBlockEntity(itemPos);
        TileEntityMechanicalPipe pipe = helper.getBlockEntity(pipePos);
        TileEntityPressurizedTube tube = helper.getBlockEntity(tubePos);
        for (int slot = 1; slot < chest.getContainerSize(); slot++) chest.setItem(slot, new ItemStack(Items.DIRT, 64));
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 63));
        var items = line.graph.portTank(1);
        var water = line.graph.portTank(2);
        var oxygen = line.graph.portTank(3);
        items.restore(129);
        product.insert(600, false);
        oxygen.insert(1_234, false);
        // 接收端在返回实收数量前，借同一面的能力再次抽取同一份库存。
        for (var port : line.ports()) {
            var tank = line.tank(port);
            long before = tank.amount();
            long[] extra = {0};
            try {
                line.ejector.transfer(line, port, before, offered -> { throw new IllegalStateException("receiver"); });
                helper.fail("Expected receiver failure");
            } catch (IllegalStateException expected) {
                helper.assertTrue(line.extractPort(port, before, true) == before, "Receiver failure left outlet locked");
            }
            line.ejector.transfer(line, port, before, offered -> {
                extra[0] = switch (port.medium()) {
                    case ITEM -> line.itemPort(itemSide).extractItem(0, 64, false).getCount();
                    case FLUID -> line.fluidPort(fluidSide).drain(600,
                          net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE).getAmount();
                    case CHEMICAL -> line.chemicalPort(chemicalSide).extractChemical(1_234, mekanism.api.Action.EXECUTE).getAmount();
                    default -> 0;
                };
                return offered;
            });
            helper.assertTrue(extra[0] + tank.amount() == 0, "Reentrant extraction duplicated " + port.medium());
            if (tank == items) items.restore(before);
            else if (tank == water) product.insert(before, false);
            else oxygen.insert(before, false);
        }
        int waterSelection = fluid.portSelection(fluid.externalPort());
        helper.assertTrue(LineRecovery.graphContainer(line, waterSelection, 0, new ItemStack(Items.BUCKET), ignored -> {}).isEmpty(),
              "Could not install a collection bucket on the fluid outlet");
        helper.runAfterDelay(5, () -> {
            helper.assertTrue(items.amount() == 129 && water.amount() == 600 && oxygen.amount() == 1_234,
                  "A new controller ejected output with switches off");
            var player = helper.makeMockPlayer(GameType.SURVIVAL);
            var center = line.getBlockPos().getCenter();
            player.setPos(center.x, center.y, center.z);
            var menu = line.createMenu(1, player.getInventory(), player);
            player.containerMenu = menu;
            acceptView(menu, buildView(menu));
            command(menu, player, menu.request(LineMenu.TOGGLE_EJECT, 0, 0, TransmissionType.ITEM.ordinal()));
            helper.assertTrue(buildView(menu).getCompound("auto_eject").getBoolean(TransmissionType.ITEM.getTransmission()),
                  "The side-window toggle did not synchronize");
            menu.removed(player);
            LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
            helper.assertTrue(items.amount() == 128 && chest.getItem(0).getCount() == 64
                  && water.amount() == 600 && oxygen.amount() == 1_234, "Item eject lost rejected items or enabled another medium");
            chest.setItem(0, ItemStack.EMPTY);
            var ticker = line.getBlockState().getTicker(world, McplMod.LINE_ENTITY.get());
            for (int i = 0; i < 9; i++) ticker.tick(world, line.getBlockPos(), line.getBlockState(), line);
            helper.assertTrue(items.amount() == 128, "Item ejection ignored its cooldown");
            ticker.tick(world, line.getBlockPos(), line.getBlockState(), line);
            helper.assertTrue(items.amount() == 64 && chest.getItem(0).getCount() == 64,
                  "Extra controller ticks did not accelerate item ejection");
            items.restore(128);
            line.toggleEjector(TransmissionType.CHEMICAL.ordinal());
            line.toggleEjector(TransmissionType.FLUID.ordinal());
            line.togglePause();

            helper.runAfterDelay(5, () -> {
                helper.assertTrue(water.amount() == 600 && oxygen.amount() == 1_234 && items.amount() == 128,
                      "The paused controller ejected output");
                line.togglePause();
                helper.runAfterDelay(5, () -> {
                    helper.assertTrue(water.amount() == 600 && pipe.getTransmitter().getBufferWithFallback().isEmpty()
                          && oxygen.amount() == 0 && tube.getTransmitter().getBufferWithFallback().getAmount() == 1_234,
                          "A waiting bucket lost its water or the normal pressurized tube could not receive oxygen");
                    product.insert(950, false);
                    helper.setBlock(itemPos, MekanismBlocks.ULTIMATE_LOGISTICAL_TRANSPORTER.get());
                    var destination = itemPos.relative(itemSide);
                    helper.setBlock(destination, Blocks.CHEST);
                    ChestBlockEntity receiving = helper.getBlockEntity(destination);
                    helper.succeedWhen(() -> {
                        helper.assertTrue(water.amount() == 0 && pipe.getTransmitter().getBufferWithFallback().getAmount() == 550
                              && line.containerSlots.stack(new TankContainerSlots.Slot(waterSelection, 0)).is(brine.fluid().getBucket()),
                              "The normal mechanical pipe did not receive exactly the water left after filling the bucket");
                        helper.assertTrue(items.amount() == 0 && receiving.countItem(Items.IRON_INGOT) == 128,
                              "The normal logistical transporter did not deliver the active item output");
                        var copy = new BlockPos(2, 1, 4);
                        helper.setBlock(copy, McplMod.CONTROLLER.get());
                        LineBlockEntity restored = helper.getBlockEntity(copy);
                        restored.loadWithComponents(line.packed(world.registryAccess()).get(DataComponents.CUSTOM_DATA).copyTag(), world.registryAccess());
                        helper.assertTrue(!restored.frozen() && restored.ejector.save().equals(line.ejector.save()),
                              "Packing the controller lost its eject settings");
                    });
                });
            });
        });
    }
}
