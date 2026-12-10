package cn.mcpl.line;

import static cn.mcpl.line.LineBlockEntity.itemMaterial;
import static cn.mcpl.line.LineBlockEntity.nodeId;

import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.LinePort;
import java.util.List;
import mekanism.api.Action;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalHandler;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

/** 把控制器的侧面绑定映射为 NeoForge 和 Mek 的物料及供电接口。 */
final class LineCapabilities {
    private final LineBlockEntity line;

    LineCapabilities(LineBlockEntity line) {
        this.line = line;
    }

    @Nullable IEnergyStorage energyPort(Direction side) {
        var port = energyBinding(side);
        if (port == null) return null;
        return new IEnergyStorage() {
            @Override public int receiveEnergy(int limit, boolean simulate) {
                return canReceive() ? line.receiveFe(limit, simulate) : 0;
            }
            @Override public int extractEnergy(int max, boolean simulate) { return 0; }
            @Override public int getEnergyStored() { return LineBlockEntity.inFe(line.battery.stored()); }
            @Override public int getMaxEnergyStored() { return LineBlockEntity.inFe(line.battery.capacity()); }
            @Override public boolean canExtract() { return false; }
            @Override public boolean canReceive() { return line.capabilitiesAvailable() && port == energyBinding(side); }
        };
    }

    @Nullable IFluidHandler fluidPort(Direction side) {
        var ports = new MaterialSide(TransmissionType.FLUID, side);
        if (ports.size() == 0) return null;
        return new IFluidHandler() {
            private GraphMaterial material(FluidStack stack) {
                return new GraphMaterial(Medium.FLUID, BuiltInRegistries.FLUID.getKey(stack.getFluid()));
            }

            @Override public int getTanks() { return ports.size(); }

            @Override public FluidStack getFluidInTank(int tank) {
                var current = ports.at(tank);
                return current == null ? FluidStack.EMPTY : new FluidStack(current.fluid(), (int) Math.min(Integer.MAX_VALUE, line.tank(current).amount()));
            }

            @Override public int getTankCapacity(int tank) {
                var current = ports.at(tank);
                return current == null ? 0 : (int) Math.min(Integer.MAX_VALUE, line.tank(current).capacity());
            }

            @Override public boolean isFluidValid(int tank, FluidStack stack) {
                return !stack.isEmpty() && stack.getComponentsPatch().isEmpty() && ports.isValid(tank, material(stack));
            }

            @Override public int fill(FluidStack stack, FluidAction action) {
                if (stack.isEmpty() || !stack.getComponentsPatch().isEmpty()) return 0;
                var material = material(stack);
                return (int) ports.insert(ports.inputFor(material), material, stack.getAmount(), action.simulate());
            }

            @Override public FluidStack drain(FluidStack stack, FluidAction action) {
                if (stack.isEmpty() || !stack.getComponentsPatch().isEmpty()) return FluidStack.EMPTY;
                return drain(material(stack), stack.getAmount(), action);
            }

            @Override public FluidStack drain(int amount, FluidAction action) {
                return drain(null, amount, action);
            }

            private FluidStack drain(@Nullable GraphMaterial material, int amount, FluidAction action) {
                for (int index = 0; index < ports.size(); index++) {
                    var current = ports.at(index);
                    if (current == null || current.input() || material != null && !line.matchesPortMaterial(current, material)) continue;
                    int taken = (int) line.extractPort(current, amount, action.simulate());
                    if (taken > 0) return new FluidStack(current.fluid(), taken);
                }
                return FluidStack.EMPTY;
            }
        };
    }

    @Nullable IChemicalHandler chemicalPort(Direction side) {
        var ports = new MaterialSide(TransmissionType.CHEMICAL, side);
        return ports.size() == 0 ? null : new ChemicalPort(ports);
    }

    /** 将同面化学品口按独立储罐公开，统一处理按罐和按物料存取。 */
    private final class ChemicalPort implements IChemicalHandler {
        private final MaterialSide ports;

        private ChemicalPort(MaterialSide ports) {
            this.ports = ports;
        }

        private GraphMaterial material(ChemicalStack stack) {
            return new GraphMaterial(Medium.CHEMICAL, MekanismAPI.CHEMICAL_REGISTRY.getKey(stack.getChemical()));
        }

        @Override public int getChemicalTanks() { return ports.size(); }

        @Override public ChemicalStack getChemicalInTank(int tank) {
            var current = ports.at(tank);
            return current == null ? ChemicalStack.EMPTY : new ChemicalStack(current.chemical(), line.tank(current).amount());
        }

        @Override public void setChemicalInTank(int tank, ChemicalStack stack) { throw new UnsupportedOperationException("Use insert or extract"); }

        @Override public long getChemicalTankCapacity(int tank) {
            var current = ports.at(tank);
            return current == null ? 0 : line.tank(current).capacity();
        }

        @Override public boolean isValid(int tank, ChemicalStack stack) {
            return !stack.isEmpty() && ports.isValid(tank, material(stack));
        }

        @Override public ChemicalStack insertChemical(int tank, ChemicalStack stack, Action action) {
            if (stack.isEmpty()) return stack;
            var material = material(stack);
            var current = ports.at(tank);
            if (current == null || current != ports.inputFor(material)) return stack;
            return insert(current, material, stack, action);
        }

        @Override public ChemicalStack insertChemical(ChemicalStack stack, Action action) {
            if (stack.isEmpty()) return stack;
            var material = material(stack);
            return insert(ports.inputFor(material), material, stack, action);
        }

        private ChemicalStack insert(@Nullable LinePort port, GraphMaterial material, ChemicalStack stack, Action action) {
            long inserted = ports.insert(port, material, stack.getAmount(), action.simulate());
            return stack.copyWithAmount(stack.getAmount() - inserted);
        }

        @Override public ChemicalStack extractChemical(int tank, long amount, Action action) {
            return extract(ports.at(tank), amount, action);
        }

        @Override public ChemicalStack extractChemical(long amount, Action action) {
            return extractMatching(null, amount, action);
        }

        @Override public ChemicalStack extractChemical(ChemicalStack stack, Action action) {
            return stack.isEmpty() ? ChemicalStack.EMPTY : extractMatching(material(stack), stack.getAmount(), action);
        }

        private ChemicalStack extractMatching(@Nullable GraphMaterial material, long amount, Action action) {
            for (int index = 0; index < ports.size(); index++) {
                var current = ports.at(index);
                if (current == null || current.input() || material != null && !line.matchesPortMaterial(current, material)) continue;
                var extracted = extract(current, amount, action);
                if (!extracted.isEmpty()) return extracted;
            }
            return ChemicalStack.EMPTY;
        }

        private ChemicalStack extract(@Nullable LinePort current, long amount, Action action) {
            if (current == null || current.input()) return ChemicalStack.EMPTY;
            long taken = line.extractPort(current, amount, action.simulate());
            return taken == 0 ? ChemicalStack.EMPTY : new ChemicalStack(current.chemical(), taken);
        }
    }

    @Nullable IItemHandler itemPort(Direction side) {
        var ports = new MaterialSide(TransmissionType.ITEM, side);
        if (ports.size() == 0) return null;
        return new IItemHandler() {
            @Override public int getSlots() { return ports.size(); }

            @Override public ItemStack getStackInSlot(int slot) {
                var port = ports.at(slot);
                if (port == null) return ItemStack.EMPTY;
                return port.item().copyWithCount((int) line.tank(port).amount());
            }
            @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                if (stack.isEmpty() || !stack.getComponentsPatch().isEmpty()) return stack;
                var port = ports.at(slot);
                var material = itemMaterial(stack);
                if (port == null || port != ports.inputFor(material)) return stack;
                int inserted = (int) ports.insert(port, material, stack.getCount(), simulate);
                return stack.copyWithCount(stack.getCount() - inserted);
            }
            @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
                var port = ports.at(slot);
                if (port == null || port.input()) return ItemStack.EMPTY;
                ItemStack result = port.item();
                int taken = (int) line.extractPort(port, Math.min(amount, result.getMaxStackSize()), simulate);
                return result.copyWithCount(taken);
            }
            @Override public int getSlotLimit(int slot) {
                var port = ports.at(slot);
                return port == null ? 0 : (int) line.tank(port).capacity();
            }
            @Override public boolean isItemValid(int slot, ItemStack stack) {
                return !stack.isEmpty() && stack.getComponentsPatch().isEmpty() && ports.isValid(slot, itemMaterial(stack));
            }
        };
    }

    /** 维护某一侧面、某一介质的端口顺序，以及候选入口的匹配规则。 */
    private final class MaterialSide {
        private final Direction side;
        private final Object layout = line.graph.portLayout;
        private final List<LinePort> bindings;

        private MaterialSide(TransmissionType medium, Direction side) {
            this.side = side;
            bindings = line.ports().stream().filter(port -> port.medium() == medium && port.isOn(line.facing(), side)).toList();
        }

        int size() { return bindings.size(); }

        @Nullable LinePort at(int index) {
            if (index < 0 || index >= size() || layout != line.graph.portLayout || !line.capabilitiesAvailable()) return null;
            var binding = bindings.get(index);
            if (!binding.isOn(line.facing(), side)) return null;
            // 自动换料会替换绑定对象，但端口 ID 和管路看到的槽位顺序保持稳定。
            return line.ports().stream().filter(port -> binding.key().equals(port.key())).findFirst().orElse(null);
        }

        @Nullable LinePort inputFor(GraphMaterial material) {
            LinePort automatic = null;
            for (int index = 0; index < size(); index++) {
                var port = at(index);
                if (port == null || !port.input()) continue;
                if (line.isAutomaticInput(nodeId(port))) {
                    automatic = port;
                } else if (line.matchesPortMaterial(port, material)) {
                    return port;
                }
            }
            return automatic;
        }

        boolean isValid(int index, GraphMaterial material) {
            var port = at(index);
            return port != null && port == inputFor(material)
                  && line.canInsertPortMaterial(port, material);
        }

        long insert(@Nullable LinePort port, GraphMaterial material, long amount, boolean simulate) {
            if (port == null) return 0;
            return line.insertPortMaterial(port, material, amount, simulate);
        }
    }

    private @Nullable LinePort energyBinding(Direction side) {
        return line.graph.energyPorts.stream().filter(port -> port.isOn(line.facing(), side)).findFirst().orElse(null);
    }
}
