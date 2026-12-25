package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.menu.LineMenuTestAccess.applyGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;

import cn.mcpl.McplMod;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.blueprint.EquipmentChecklist;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.network.LinePackets;
import java.util.List;
import java.util.Set;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 覆盖菜单确认、实际装机进度、升级池和控制器持久化，避免把蓝图当作真实设备。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class EquipmentChecklistGameTests {
    private EquipmentChecklistGameTests() {}

    private static BalancedBlueprint target() {
        return new BalancedBlueprint(enrichmentFixture().graph(), List.of(new BalancedBlueprint.Group(2,
              Type.ENRICHER.spec(2, 0, false, false), 2)), List.of());
    }

    @GameTest(template = "internal_test")
    public static void targetRequiresFreshPreviewAndEmptyController(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        var session = buildView(menu).getLong("session");
        long rev = line.graphRevision();
        String text = target().encode();
        applyGraph(menu, player, new LinePackets.Edit(1, session, 1, rev, LineMenu.REVIEW_TARGET, text, Set.of()));
        helper.assertTrue(buildView(menu).getString("blueprint_reply").equals(text) && line.graph.nodes.isEmpty()
              && line.equipmentTarget().isEmpty() && line.graphRevision() == rev, "Preview changed the line");
        applyGraph(menu, player, new LinePackets.Edit(1, session, 2, rev, LineMenu.APPLY_TARGET, "9", Set.of()));
        helper.assertTrue(line.graph.nodes.isEmpty(), "Wrong preview token was accepted");
        applyGraph(menu, player, new LinePackets.Edit(1, session, 3, rev, LineMenu.REVIEW_TARGET, text, Set.of()));
        applyGraph(menu, player, new LinePackets.Edit(1, session, 4, rev, LineMenu.APPLY_TARGET, "3", Set.of()));
        applyGraph(menu, player, new LinePackets.Edit(1, session, 4, rev, LineMenu.APPLY_TARGET, "3", Set.of()));
        helper.assertTrue(line.graphRevision() == rev + 1 && line.equipmentTarget().equals(text) && line.graph.definition.equals(target().graph())
              && line.deviceSlotsUsed() == 0 && line.graph.nodes.get(2).input().capacity() == 0 && player.getInventory().isEmpty(),
              "Applying a target consumed items or granted capacity");
        rev = line.graphRevision();
        applyGraph(menu, player, new LinePackets.Edit(1, session, 5, rev, LineMenu.REVIEW_TARGET, text, Set.of()));
        helper.assertTrue(buildView(menu).getString("edit_result").equals("mcpl.graph.rejected"), "Nonempty controller accepted target");
        installMachine(helper, line, 2);
        line.graph.nodes.get(2).input().insert(5, false);
        applyGraph(menu, player, new LinePackets.Edit(1, session, 6, line.graphRevision(), LineMenu.COPY_TARGET, "", Set.of()));
        var copy = BalancedBlueprint.decode(buildView(menu).getString("blueprint_reply"));
        helper.assertTrue(copy.groups().getFirst().count() == 1, "Copied goal instead of actual equipment");
        var changed = buildView(menu).getCompound("graph_nodes");
        changed.getCompound("2").putString("target_machine", "CRUSHING");
        var stale = EquipmentChecklist.calculate(target(), changed).stages().getFirst();
        helper.assertTrue(stale.incompatible() && stale.installed() == 0, "Reused node ID credited the wrong machine");
        applyGraph(menu, player, new LinePackets.Edit(1, session, 7, line.graphRevision(), LineMenu.CLEAR_TARGET, "", Set.of()));
        helper.assertTrue(line.equipmentTarget().isEmpty() && !buildView(menu).contains("equipment_target")
              && line.deviceSlotsUsed() == 1 && line.graph.nodes.get(2).input().amount() == 5, "Clear changed equipment or stock");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void targetProgressUsesActualPoolAfterPacking(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        line.importTarget(target(), true);
        installMachine(helper, line, 2);
        installMachine(helper, line, 2);
        var bay = line.graph.nodes.get(2).devices();
        var speed = MekDevices.upgradeItems().get(Upgrade.SPEED);
        bay.deposit(Type.ENRICHER, Upgrade.SPEED, new ItemStack(speed, 3));
        bay.planNodeAllocation(Type.ENRICHER, 2, Upgrade.SPEED, 1);
        var registries = helper.getLevel().registryAccess();
        var saved = line.saveWithFullMetadata(registries);
        line.loadWithComponents(saved, registries);
        helper.assertTrue(line.equipmentTarget().equals(target().encode()), "Reload lost target");
        var packed = line.packed(registries);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        restored.loadWithComponents(packed.get(DataComponents.CUSTOM_DATA).copyTag(), registries);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var plan = BalancedBlueprint.decode(restored.equipmentTarget());
        var checklist = EquipmentChecklist.calculate(plan, ControllerMenuSnapshot.capture(restored, player).getCompound("graph_nodes"));
        var entry = checklist.totals().stream().filter(e -> e.item() == speed).findFirst().orElseThrow();
        helper.assertTrue(entry.required() == 4 && entry.active() == 2 && entry.spare() == 1 && entry.missing() == 1
              && checklist.stages().getFirst().matched() == 0, "Double counted spare upgrades or mismatched levels");
        bay = restored.graph.nodes.get(2).devices();
        bay.deposit(Type.ENRICHER, Upgrade.SPEED, new ItemStack(speed));
        bay.planNodeAllocation(Type.ENRICHER, 2, Upgrade.SPEED, 2);
        checklist = EquipmentChecklist.calculate(plan, ControllerMenuSnapshot.capture(restored, player).getCompound("graph_nodes"));
        helper.assertTrue(checklist.stages().getFirst().matched() == 2 && checklist.totals().stream().allMatch(e -> e.missing() == 0),
              "Manual completion did not update checklist");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void towerMaterialsRemainLocalToEachStage(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        LineTestFixtures.placeGraph(helper, pos, LineBlueprint.builtin("fusion_fuel"));
        LineBlockEntity line = helper.getBlockEntity(pos);
        var banks = line.graph.nodes.values().stream().filter(n -> n.towers() != null).toList();
        for (var bank : banks) bank.towers().assemble(3, 1, null);
        banks.getFirst().towers().attach(1, new ItemStack(Type.HEATER.item()));
        var plan = line.exportBalancedBlueprint();
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        restored.importTarget(plan, true);
        var first = restored.graph.nodes.get(banks.getFirst().definition().id()).towers();
        first.assemble(3, 2, null);
        first.attach(1, new ItemStack(Type.HEATER.item()));
        var view = ControllerMenuSnapshot.capture(restored, helper.makeMockPlayer(GameType.SURVIVAL));
        var list = EquipmentChecklist.calculate(plan, view.getCompound("graph_nodes"));
        var blocks = cn.mcpl.machine.TowerAssembly.parts(3, 1).getFirst();
        var entry = list.totals().stream().filter(e -> e.item() == blocks.item()).findFirst().orElseThrow();
        helper.assertTrue(entry.active() == entry.required() && entry.missing() == blocks.count()
              && list.stages().stream().mapToInt(EquipmentChecklist.Stage::matched).sum() == 1, "Surplus tower hid missing materials elsewhere");
        helper.succeed();
    }
}
