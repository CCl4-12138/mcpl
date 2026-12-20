package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.LineTestFixtures.withDeviceLimits;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.tower.TowerTestAccess.putTower;

import cn.mcpl.line.tower.TowerTestAccess.TowerFixture;
import cn.mcpl.McplMod;
import cn.mcpl.config.McplConfig;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.network.LinePackets;
import mekanism.api.RelativeSide;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证生产诊断、功耗统计和菜单同步的负载。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class LineDiagnosticsGameTests {
    private LineDiagnosticsGameTests() {}

    /** 乙烯缺氢时跨到氧气支路，不能把正常供水或下一批需求判为故障。 */
    @GameTest(template = "internal_test")
    public static void traceEtheneOutlet(GameTestHelper helper) {
        var graph = LineBlueprint.builtin("ethene").graph();
        var states = new net.minecraft.nbt.CompoundTag();
        var blocked = new net.minecraft.nbt.CompoundTag();
        blocked.putBoolean("blocked", true);
        for (int id : new int[]{3, 5, 6, 8}) {
            var state = new net.minecraft.nbt.CompoundTag();
            var ports = new net.minecraft.nbt.CompoundTag();
            ports.put(id == 3 ? "secondary" : "second_input", blocked);
            state.put("ports", ports);
            state.putString("reason", switch (id) {
                case 3 -> "output";
                case 5 -> "input";
                case 8 -> "extraction";
                default -> "";
            });
            states.put(Integer.toString(id), state);
        }
        var trace = cn.mcpl.graph.OutletTrace.find(graph, states, 6);
        helper.assertTrue(trace.links().size() == 3 && trace.stops().equals(java.util.Set.of(3, 5, 8)), "Trace oxygen");
        // 缺水优先显示为主原因时，氧气满仓仍会阻止电解。
        states.getCompound("3").putString("reason", "input");
        states.getCompound("3").getCompound("ports").put("input", blocked);
        var water = new net.minecraft.nbt.CompoundTag();
        water.putString("reason", "input");
        states.put("1", water);
        var combined = cn.mcpl.graph.OutletTrace.find(graph, states, 6);
        helper.assertTrue(combined.stops().equals(java.util.Set.of(1, 3, 5, 8)) && combined.links().size() == 4,
              "Missing water hid the full oxygen outlet");
        states.getCompound("5").putString("reason", "running");
        helper.assertTrue(cn.mcpl.graph.OutletTrace.find(graph, states, 6).stops().isEmpty(), "Ignore next batch");
        states.getCompound("6").putString("reason", "extraction");
        helper.assertTrue(cn.mcpl.graph.OutletTrace.find(graph, states, 6).links().isEmpty(), "Full outlet stops trace");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void profileFullGraphAndMenu(GameTestHelper helper) {
        withDeviceLimits(64, McplConfig.HARD_CONTROLLER_DEVICE_LIMIT, () -> profileMaximumGraph(helper));
    }

    private static void profileMaximumGraph(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var template = enrichmentFixture().graph();
        var inlet = template.nodes().get(0);
        var machine = template.nodes().get(1);
        var outlet = template.nodes().get(2);
        var nodes = new java.util.ArrayList<GraphDefinition.Node>();
        var links = new java.util.ArrayList<GraphDefinition.Link>();
        for (int port = 0; port < 3; port++) {
            nodes.add(new GraphDefinition.Node(port + 1, inlet.kind(), inlet.ports(), "", RelativeSide.values()[port].getSerializedName(), 8, 40 + port * 32));
            nodes.add(new GraphDefinition.Node(port + 4, outlet.kind(), outlet.ports(), "", RelativeSide.values()[port + 3].getSerializedName(), 248, 40 + port * 32));
        }
        for (int id = 7; id <= GraphDefinition.MAX_NODES; id++) {
            nodes.add(new GraphDefinition.Node(id, machine.kind(), machine.ports(), machine.recipe(), "",
                  60 + (id - 7) % 3 * 62, 36 + (id - 7) / 3 * 29, machine.machine()));
            int priority = (id - 7) % 5 - 2;
            links.add(new GraphDefinition.Link(1 + id % 3, id).withPriority(priority));
            links.add(new GraphDefinition.Link(id, 4 + id % 3));
            if (id < 19) links.add(new GraphDefinition.Link(1 + (id + 1) % 3, id).withPriority(-priority));
        }
        helper.assertTrue(nodes.size() == GraphDefinition.MAX_NODES && links.size() == GraphDefinition.MAX_LINKS, "Fixture does not reach graph limits");
        line.replaceGraph(new GraphDefinition("Full graph profile", nodes, links));
        var type = Type.ENRICHER;
        for (int id = 7; id <= GraphDefinition.MAX_NODES; id++) {
            int nodesLeft = GraphDefinition.MAX_NODES - id + 1;
            int count = Math.ceilDiv(line.deviceSlotsRemaining(), nodesLeft);
            helper.assertTrue(line.graph.nodes.get(id).devices().installShared(new ItemStack(type.item(4), count), count, type)
                  .equals("mcpl.ok.installed"), "Could not install full factory fleet");
        }
        helper.assertTrue(line.deviceCount() == McplConfig.HARD_CONTROLLER_DEVICE_LIMIT, "Fixture does not reach the hard device limit");
        var world = helper.getLevel();
        var player = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var menu = LineTestFixtures.openMenu(line, player);
        var workTimes = new long[200];
        var menuTimes = new long[40];
        int viewBytes = 0;
        int maxDelta = 0;
        long sumDelta = 0;
        var previous = new CompoundTag();
        long products = 0;
        var bytes = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), world.registryAccess());
        try {
            for (int tick = -40; tick < workTimes.length; tick++) {
                for (int port = 1; port <= 3; port++) line.graph.nodes.get(port).output().insert(512, false);
                for (int port = 4; port <= 6; port++) products += line.graph.nodes.get(port).input().extract(512, false);
                line.battery.add(line.battery.capacity(), false);
                long start = System.nanoTime();
                line.graph.tick(line, world, tick + 40L);
                if (tick < 0) continue;
                workTimes[tick] = System.nanoTime() - start;
                if (tick % 5 == 0) {
                    start = System.nanoTime();
                    var view = buildView(menu);
                    bytes.clear();
                    var update = LinePackets.View.update(1, previous, view);
                    LinePackets.View.CODEC.encode(bytes, update);
                    menuTimes[tick / 5] = System.nanoTime() - start;
                    if (update.delta()) {
                        maxDelta = Math.max(maxDelta, bytes.readableBytes());
                        sumDelta += bytes.readableBytes();
                    }
                    helper.assertTrue(LinePackets.View.CODEC.decode(bytes).resolve(previous).equals(view), "Menu payload did not round-trip");
                    previous = view;
                    bytes.clear();
                    LinePackets.View.CODEC.encode(bytes, new LinePackets.View(1, false, view));
                    viewBytes = Math.max(viewBytes, bytes.readableBytes());
                }
            }
            helper.assertTrue(maxDelta > 0 && maxDelta < viewBytes, "Active menu still sends the complete graph for small updates");
            var packed = line.packed(world.registryAccess());
            bytes.clear();
            ItemStack.STREAM_CODEC.encode(bytes, packed);
            int packedBytes = bytes.readableBytes();
            var unpacked = ItemStack.STREAM_CODEC.decode(bytes);
            helper.assertTrue(products > 0, "The full fixture did not produce output");
            helper.assertTrue(line.graph.nodes.values().stream().filter(node -> node.devices() != null)
                  .anyMatch(node -> node.devices().groups().stream().anyMatch(group -> group.batch() != null)),
                  "The full fixture has no in-progress batch at pack time");
            var packedData = packed.get(DataComponents.CUSTOM_DATA);
            var unpackedData = unpacked.get(DataComponents.CUSTOM_DATA);
            helper.assertTrue(unpacked.is(McplMod.CONTROLLER_ITEM.get()) && unpacked.getCount() == 1
                  && unpackedData != null && unpackedData.copyTag().equals(packedData.copyTag()),
                  "Packed controller state did not round-trip through the inventory stream codec");
            var restoredPos = new BlockPos(3, 1, 1);
            helper.setBlock(restoredPos, McplMod.CONTROLLER.get());
            LineBlockEntity restored = helper.getBlockEntity(restoredPos);
            restored.loadWithComponents(unpackedData.copyTag(), world.registryAccess());
            helper.assertTrue(!restored.frozen() && restored.deviceCount() == McplConfig.HARD_CONTROLLER_DEVICE_LIMIT
                  && restored.graph.save().equals(line.graph.save()), "The maximum-size controller could not be restored");
            java.util.Arrays.sort(workTimes);
            java.util.Arrays.sort(menuTimes);
            com.mojang.logging.LogUtils.getLogger().info(
                  "MCPL full graph profile: outputs={}, tick_p95_us={}, view_p95_us={}, max_view_bytes={}, max_delta_bytes={}, mean_delta_bytes={}, packed_bytes={}",
                  products, workTimes[189] / 1_000, menuTimes[37] / 1_000, viewBytes, maxDelta, sumDelta / (menuTimes.length - 1), packedBytes);
            if (Boolean.parseBoolean(System.getenv("MCPL_PROFILE_ACCELERATION"))) profileAcceleration(line);
        } finally {
            bytes.release();
        }
        helper.succeed();
    }

    // 仅按需压测，避免常规回归长时间占用服务端线程。模拟时间道具反复调用真实 ticker，
    // 每次调用前补料、供电和抽走产物，计时只包含控制器自身。
    private static void profileAcceleration(LineBlockEntity line) {
        var world = line.getLevel();
        var state = line.getBlockState();
        var ticker = state.getTicker(world, McplMod.LINE_ENTITY.get());
        for (int factor : new int[]{1, 8, 32, 64, 256}) {
            var times = new long[100];
            long products = 0;
            for (int sample = -20; sample < times.length; sample++) {
                for (int step = 0; step < factor; step++) {
                    for (int port = 1; port <= 3; port++) line.graph.nodes.get(port).output().insert(512, false);
                    for (int port = 4; port <= 6; port++) products += line.graph.nodes.get(port).input().extract(512, false);
                    line.battery.add(line.battery.capacity(), false);
                    long start = System.nanoTime();
                    ticker.tick(world, line.getBlockPos(), state, line);
                    if (sample >= 0) times[sample] += System.nanoTime() - start;
                }
            }
            java.util.Arrays.sort(times);
            com.mojang.logging.LogUtils.getLogger().info("MCPL acceleration x{}: median_us={}, p95_us={}, products_with_warmup={}",
                  factor, times[49] / 1_000, times[94] / 1_000, products);
        }
    }

    @GameTest(template = "internal_test")
    public static void flowDiagnosticsSeparateProductionDemandTransferAndExtraction(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = line.graph;
        var node = graph.nodes.get(2);
        var spec = Type.ENRICHER.spec(0, 0, false, false).withTier(1);
        helper.assertTrue(node.devices().installShared(new ItemStack(Type.ENRICHER.item(1)), 1, Type.ENRICHER)
              .equals("mcpl.ok.installed"), "Could not install diagnostic fixture");
        long now = 0;
        graph.tick(line, helper.getLevel(), now++);
        var view = line.graph.diagnostics(line);
        var machine = view.getCompound("2");
        long inputRate = Math.round(300.0 * 3 / MekDevices.itemProcessingPeriod(spec));
        long outputRate = Math.round(300.0 * 4 / MekDevices.itemProcessingPeriod(spec));
        helper.assertTrue(machine.getString("reason").equals("input")
              && Math.abs(view.getCompound("1").getCompound("ports").getCompound("output").getDouble("demand_raw")
                  - 9.0 / MekDevices.itemProcessingPeriod(spec)) < 1e-9
              && machine.getCompound("ports").getCompound("input").getLong("nominal") == inputRate
              && machine.getCompound("ports").getCompound("output").getLong("nominal") == outputRate
              && view.getCompound("1").getCompound("ports").getCompound("output").getLong("demand") == inputRate,
              "Nominal production and consumption must remain visible when upstream stock is missing");

        var input = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(input.insertItem(0, new ItemStack(Items.RAW_IRON, 6), false).isEmpty(), "Could not feed the direct inlet");
        graph.tick(line, helper.getLevel(), now++);
        helper.assertTrue(graph.moved(0) == 6 && graph.average(0) > 0
              && line.graph.diagnostics(line).getCompound("2").getString("reason").equals("power"),
              "Actual input transport and insufficient power were not recorded");

        var outlet = graph.portTank(3);
        outlet.insert(outlet.capacity(), false);
        view = line.graph.diagnostics(line);
        helper.assertTrue(view.getCompound("3").getString("reason").equals("extraction")
              && view.getCompound("3").getLong("extracted") == 0, "A full outlet should ask for external extraction");
        var handler = line.itemPort(RelativeSide.RIGHT.getDirection(line.facing()));
        handler.extractItem(0, 8, true);
        graph.tick(line, helper.getLevel(), now++);
        helper.assertTrue(graph.extractionRate(3) == 0, "Simulated extraction affected diagnostics");
        helper.assertTrue(handler.extractItem(0, 8, false).getCount() == 8, "Could not execute outlet extraction");
        graph.tick(line, helper.getLevel(), now++);
        helper.assertTrue(graph.extractionRate(3) == 200 && graph.moved(1) == 8 && graph.average(1) == 200,
              "Eight items across four sampled ticks must average two on both the direct link and outlet");
        helper.assertTrue(handler.extractItem(0, 4, false).getCount() == 4, "Could not repeat extraction");
        graph.tick(line, helper.getLevel(), now - 1);
        helper.assertTrue(graph.extractionRate(3) == 300 && graph.average(1) == 300,
              "Extra ticks must add transfers without advancing the rolling window");
        for (int interval : new int[]{1, 19, 20, 100}) {
            for (int tick = 0; tick < 210; tick++) {
                if (tick % interval == 0) graph.recordExtraction(3, 1);
                graph.tick(line, helper.getLevel(), now++);
                if (tick >= 100) {
                    long expected = tick / interval - (tick - 100) / interval;
                    helper.assertTrue(graph.extractionRate(3) == expected, "Incorrect rolling flow for interval " + interval);
                }
            }
        }
        for (int tick = 0; tick < 100; tick++) graph.tick(line, helper.getLevel(), now++);
        helper.assertTrue(graph.extractionRate(3) == 0 && !graph.hadOutput(), "Expired samples kept the outlet active");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void firstTickPowerAndAcceleratedWindow(GameTestHelper helper) {
        var sample = new net.minecraft.nbt.CompoundTag();
        var clock = new net.minecraft.nbt.CompoundTag();
        clock.putLong("work_clock", 3200);
        sample.putLong("nominal", 1);
        helper.assertTrue(cn.mcpl.client.RateDisplay.forecast(sample, "nominal", clock) == 0.32, "Old snapshot fallback");
        sample.putDouble("nominal_raw", 1.0 / 200);
        helper.assertTrue(cn.mcpl.client.RateDisplay.forecast(sample, "nominal", clock) == 0.16, "Rounded before scaling");
        sample.putDouble("nominal_raw", 1.0 / 250);
        helper.assertTrue(cn.mcpl.client.RateDisplay.estimate(cn.mcpl.client.RateDisplay.forecast(sample, "nominal", clock), false)
              .equals("0.13"), "Lost slow production");
        clock.putLong("work_clock", 1650);
        sample.putDouble("demand_raw", 100);
        helper.assertTrue(cn.mcpl.client.RateDisplay.forecast(sample, "demand", clock) == 1650, "Average clock ignored");
        var flow = new cn.mcpl.line.diagnostics.FlowWindow();
        for (int i = 0; i < 32; i++) flow.sample(1, 0);
        helper.assertTrue(flow.rate() == 3200, "Missing first accelerated tick");
        flow.sample(0, 1);
        helper.assertTrue(flow.rate() == 1600, "Accelerated samples crossed tick boundary");
        for (int i = 2; i < 100; i++) flow.sample(0, 1);
        helper.assertTrue(flow.rate() == 32, "First sample expired early");
        flow.sample(1, 1);
        helper.assertTrue(flow.rate() == 1, "Old sample did not expire");
        flow.sample(0, 500);
        helper.assertTrue(flow.rate() == 0, "Pause retained stale flow");

        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var node = line.graph.nodes.get(2);
        node.devices().installShared(new ItemStack(Type.ENRICHER.item(), 2), 2, Type.ENRICHER);
        node.input().insert(6, false);
        long cost = MekDevices.stepCost(Type.ENRICHER, node.devices().groups().iterator().next().spec());
        // 本批已占用全部输入和输出预留，仍需报告只有一条通道拿到电。
        line.battery.spend(line.battery.stored());
        line.battery.add(cost, false);
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(node.input().amount() == 0 && node.output().reserved() == 8 && line.battery.stored() == 0
              && line.graph.diagnostics(line).getCompound("2").getString("reason").equals("power_limited"),
              "Partial first tick lost its power warning or reservation");
        for (int repeat = 1; repeat < 32; repeat++) line.graph.tick(line, helper.getLevel());
        helper.assertTrue(java.util.Arrays.equals(line.graph.diagnostics(line).getCompound("2").getIntArray("limits"),
              new int[]{1, 0, 0, 1}), "Accelerated unpowered batch double-counted or blamed next input");
        line.togglePause();
        line.graph.tick(line, helper.getLevel(), helper.getLevel().getGameTime() + 100);
        helper.assertTrue(java.util.Arrays.equals(line.graph.diagnostics(line).getCompound("2").getIntArray("limits"),
              new int[4]), "Paused ticks did not expire the historical power limit");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void activeBatchSeparatesPowerAndNextInput(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = line.graph;
        var node = graph.nodes.get(2);
        helper.assertTrue(node.devices().installShared(new ItemStack(Type.ENRICHER.item(), 2), 2, Type.ENRICHER)
              .equals("mcpl.ok.installed"), "Missing item fixture");
        node.input().insert(6, false);
        line.battery.add(line.battery.capacity(), false);
        graph.tick(line, helper.getLevel());
        var state = line.graph.diagnostics(line).getCompound("2");
        helper.assertTrue(state.getString("reason").equals("running") && state.getString("next").equals("input"),
              "Input reservation hid a running batch");
        // 同一在制批次仅改变备料量，提示的出现与消失都应只发差量，且能清掉上一帧的提示。
        var menu = LineTestFixtures.openMenu(line, helper.makeMockPlayer(GameType.SURVIVAL));
        var missing = buildView(menu);
        // 本批仍在运行，下一批同时受输入和输出限制。留给本批的空间不能被测试数据占用。
        long filled = node.output().insert(node.output().space(), false);
        var both = buildView(menu);
        var delta = LinePackets.View.update(1, missing, both);
        helper.assertTrue(both.getCompound("graph_nodes").getCompound("2").getString("next").equals("both")
              && delta.delta() && delta.resolve(missing).equals(both), "Combined next-batch warning broke incremental updates");
        node.output().extract(filled, false);
        node.input().insert(3, false);
        var supplied = buildView(menu);
        node.input().extract(3, false);
        var clear = LinePackets.View.update(1, missing, supplied);
        var restore = LinePackets.View.update(1, supplied, missing);
        helper.assertTrue(supplied.getCompound("graph_nodes").getCompound("2").getString("next").isEmpty()
              && clear.delta() && restore.delta() && clear.resolve(missing).equals(supplied)
              && restore.resolve(supplied).equals(missing), "Next-batch hints forced a full menu snapshot");
        line.battery.spend(line.battery.stored());
        graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.diagnostics(line).getCompound("2").getString("reason").equals("power"),
              "Unpowered batch reported missing input");
        line.battery.add(node.devices().groups().iterator().next().batch().stepCost(), false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.diagnostics(line).getCompound("2").getString("reason").equals("power_limited"),
              "One paid step across two lanes should report partial operation");
        line.togglePause();
        graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.diagnostics(line).getCompound("2").getString("reason").equals("paused"),
              "Paused batch reported progress");
        line.togglePause();
        line.battery.add(line.battery.capacity(), false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.diagnostics(line).getCompound("2").getString("reason").equals("running"),
              "Restoring power did not resume the batch");
        var batch = node.devices().groups().iterator().next().batch();
        node.input().insert(3, false);
        long extra = node.output().insert(node.output().space(), false);
        graph.tick(line, helper.getLevel());
        state = line.graph.diagnostics(line).getCompound("2");
        helper.assertTrue(state.getString("reason").equals("running") && state.getString("next").equals("output"),
              "Reserved output space blocked the current batch");
        node.input().extract(3, false);
        node.output().extract(extra, false);
        for (int i = 0; i <= batch.period(); i++) graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.diagnostics(line).getCompound("2").getString("reason").equals("input"),
              "Finished batch stayed active");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void acceleratedHeaterKeepsEarlyPayments(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        line.importBlueprint(LineBlueprint.builtin("fusion_fuel"));
        var towers = line.graph.nodes.get(5).towers();
        var tower = new TowerFixture(1, 3, 1_000, 10_000, 10_000);
        putTower(towers, tower);
        towers.attach(1, new ItemStack(Type.HEATER.item()));
        towers.power(1, 100);
        line.battery.spend(line.battery.stored());
        line.battery.add(1_000, false);
        for (int i = 0; i < 32; i++) line.graph.tick(line, helper.getLevel(), 42);
        var reading = towers.snapshot().getCompound(0);
        helper.assertTrue(reading.getLong("requested_tick") == 3_200 && reading.getLong("paid_tick") == 1_000
              && line.graph.energyUsed(5) == 1_000 && tower.supplied() == 0, "Last unpaid run masked earlier payments");
        line.togglePause();
        helper.assertTrue(towers.snapshot().getCompound(0).getLong("paid_tick") == 0, "Paused heater still shows power");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void instantaneousPowerReportsActualDebitsPerNode(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var recipe = enrichmentFixture().graph();
        var evaporation = LineBlueprint.builtin("fusion_fuel").graph().nodes().stream()
              .filter(node -> node.id() == 5).findFirst().orElseThrow();
        var nodes = new java.util.ArrayList<>(recipe.nodes());
        nodes.add(evaporation);
        line.replaceGraph(new GraphDefinition("Power metering", nodes, recipe.links()));
        var graph = line.graph;
        var enrichment = graph.nodes.get(2);
        var model = Type.ENRICHER;
        helper.assertTrue(enrichment.devices().installShared(new ItemStack(model.item()), 1, model).equals("mcpl.ok.installed")
              && enrichment.devices().installShared(new ItemStack(model.item(1)), 1, model).equals("mcpl.ok.installed"),
              "Could not install both enrichment groups");
        enrichment.input().insert(12, false);
        long machineUsage = enrichment.devices().groups().stream()
              .mapToLong(group -> group.channels() * MekDevices.stepCost(model, group.spec())).sum();
        var towers = graph.nodes.get(5).towers();
        var first = new TowerFixture(1, 3, 1_000, 10_000, 10_000);
        var second = new TowerFixture(2, 3, 1_000, 10_000, 10_000);
        putTower(towers, first);
        putTower(towers, second);
        first.setTemperature(3000);
        first.input().insert(10_000, false);
        helper.assertTrue(towers.attach(first.id(), new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && towers.attach(second.id(), new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && towers.power(first.id(), 1_000).equals("mcpl.ok.power") && towers.power(second.id(), 2_000).equals("mcpl.ok.power"),
              "Could not set up both tower heaters");

        var menu = LineTestFixtures.openMenu(line, helper.makeMockPlayer(GameType.SURVIVAL));
        var previous = buildView(menu);
        line.battery.add(1_000_000, false);
        long before = line.battery.stored();
        graph.tick(line, helper.getLevel());
        var view = buildView(menu);
        var meters = view.getCompound("graph_nodes");
        var sampled = view.getCompound("graph_diagnostics").getCompound("2").getCompound("ports");
        helper.assertTrue(sampled.getCompound(GraphDefinition.IN).getLong("actual") == (12 - enrichment.input().amount()) * 100
              && sampled.getCompound(GraphDefinition.OUT).getLong("actual") == 0,
              "Starting a batch must meter consumption separately from finished output");
        long heaterUsage = first.supplied() + second.supplied();
        helper.assertTrue(heaterUsage == 3_000 && meters.getCompound("5").getLong("energy_used") == heaterUsage
              && meters.getCompound("2").getLong("energy_used") == machineUsage
              && view.getLong("energy_used") == machineUsage + heaterUsage && view.getLong("energy_used") == before - line.battery.stored(),
              "The displayed total must equal actual battery debits grouped by node");
        helper.assertTrue(LinePackets.View.update(1, previous, view).resolve(previous).equals(view),
              "The menu update must synchronize both power readings");

        for (int i = 1; i < 32; i++) graph.tick(line, helper.getLevel());
        var accelerated = buildView(menu);
        var towerView = towers.snapshot().getCompound(0);
        helper.assertTrue(towerView.getLong("paid_tick") == 32_000 && towerView.getLong("requested_tick") == 32_000
              && first.supplied() == 1_000, "Heater meter changed the single-run heat input");
        long produced = first.output().amount();
        helper.assertTrue(produced > 0 && towers.snapshot().getCompound(0).getLong("produced") == produced
              && accelerated.getLong("work_clock") == 3200, "Tower output or clock lost accelerated runs");
        var readings = accelerated.getCompound("graph_nodes");
        helper.assertTrue(accelerated.getInt("time_multiplier") == 32
              && accelerated.getLong("energy_used") == before - line.battery.stored()
              && readings.getCompound("2").getLong("energy_used") == machineUsage * 32
              && readings.getCompound("5").getLong("energy_used") == heaterUsage * 32,
              "Accelerated readings must sum machine and heater debits across the world tick");
        line.togglePause();
        var paused = buildView(menu);
        helper.assertTrue(paused.getLong("energy_used") == 0 && paused.getCompound("graph_nodes").getCompound("2").getLong("energy_used") == 0,
              "Pausing must immediately clear the displayed draw");
        graph.tick(line, helper.getLevel());
        line.togglePause();
        line.battery.spend(line.battery.stored());
        graph.tick(line, helper.getLevel(), helper.getLevel().getGameTime() + 1);
        helper.assertTrue(towers.snapshot().getCompound(0).getLong("produced") == first.output().amount() - produced,
              "Tower production carried over to the next world tick");
        helper.assertTrue(towers.snapshot().getCompound(0).getLong("paid_tick") == 0, "Stale heater payment");
        helper.assertTrue(graph.totalEnergyUsed() == 0 && graph.energyUsed(2) == 0 && graph.energyUsed(5) == 0,
              "Power requests with an empty battery must produce a zero reading");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void flowDiagnosticsIdentifyTheBlockedByproductAndMissingSunlight(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = line.graph;
        var separator = graph.nodes.get(3);
        var activator = graph.nodes.get(8);
        helper.assertTrue(separator.devices().installShared(new ItemStack(Type.SEPARATOR.item()), 1, Type.SEPARATOR)
              .equals("mcpl.ok.installed") && activator.devices().installShared(new ItemStack(Type.ACTIVATOR.item()), 1, Type.ACTIVATOR)
              .equals("mcpl.ok.installed"), "Could not install diagnostic machines");

        var oxygen = separator.tanks().get(GraphRecipes.SECONDARY);
        var outlet = graph.nodes.get(4).input();
        oxygen.insert(oxygen.capacity(), false);
        outlet.insert(outlet.capacity(), false);
        separator.input().insert(100, false);
        activator.input().insert(100, false);
        var world = helper.getLevel();
        long time = world.getDayTime();
        try {
            world.setDayTime(18000);
            world.updateSkyBrightness();
            graph.tick(line, world);
            var view = line.graph.diagnostics(line);
            var state = view.getCompound("3").getCompound("ports");
            separator.input().extract(separator.input().amount(), false);
            line.battery.spend(line.battery.stored());
            graph.tick(line, world);
            var blocked = graph.diagnostics(line).getCompound("3");
            helper.assertTrue(blocked.getCompound("ports").getCompound(GraphDefinition.IN).getBoolean("blocked")
                  && blocked.getCompound("ports").getCompound(GraphRecipes.SECONDARY).getBoolean("blocked")
                  && blocked.getBoolean("also_power"), "Missing concurrent feed, space or power warning");
            line.battery.add(line.battery.capacity(), false);
            helper.assertTrue(!graph.diagnostics(line).getCompound("3").getBoolean("also_power"), "Stale power warning after refill");
            line.togglePause();
            var paused = graph.diagnostics(line).getCompound("3");
            helper.assertTrue(!paused.getBoolean("also_power") && !paused.getCompound("ports").getCompound(GraphDefinition.IN).getBoolean("blocked"),
                  "Paused machine retained stale limitations");
            line.togglePause();
            helper.assertTrue(state.getCompound(GraphRecipes.SECONDARY).getBoolean("blocked")
                  && !state.getCompound(GraphDefinition.OUT).getBoolean("blocked"),
                  "The oxygen byproduct was not distinguished from the main product");
            helper.assertTrue(view.getCompound("8").getString("reason").equals("sun")
                  && view.getCompound("8").getCompound("ports").getCompound("output").getLong("nominal") == 0,
                  "Night should explain the inactive solar node and zero current output capacity");
        } finally {
            world.setDayTime(time);
            world.updateSkyBrightness();
        }
        helper.succeed();
    }
}
