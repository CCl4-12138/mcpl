package cn.mcpl.game;

import cn.mcpl.integration.MekDevices.Type;

public final class LineFlow {
    private LineFlow() {}

    public enum Node {
        PUMP("pump", Type.PUMP, -1),
        BRINE("brine", null, 0),
        DISTILL("distill", null, 1),
        SEPARATE("separate", Type.SEPARATOR, -1),
        ROTARY("rotary", Type.ROTARY, -1),
        ACTIVATE("activate", Type.ACTIVATOR, -1),
        INFUSE("infuse", Type.INFUSER, -1),
        WATER(FusionPort.WATER),
        OXYGEN(FusionPort.OXYGEN),
        FUEL(FusionPort.FUEL),
        ENRICH("enrich", Type.ENRICHER, -1);

        private final String key;
        private final Type device;
        private final int towerStage;
        private final FusionPort port;

        Node(String key, Type device, int towerStage) {
            this(key, device, towerStage, null);
        }

        Node(FusionPort port) {
            this(port.key(), null, -1, port);
        }

        Node(String key, Type device, int towerStage, FusionPort port) {
            this.key = key;
            this.device = device;
            this.towerStage = towerStage;
            this.port = port;
        }

        public String key() { return key; }
        public Type device() { return device; }
        public int towerStage() { return towerStage; }
        public FusionPort port() { return port; }
        public boolean isPort() { return port != null; }
    }

    public enum Edge {
        WATER_PUMP("water_pump", "water"),
        PUMP_SEPARATION("pump_separation", "heavy"),
        SEPARATION_OXYGEN("separation_oxygen", "oxygen"),
        SEPARATION_INFUSION("separation_infusion", "deuterium"),
        WATER_BRINE("water_brine", "water"),
        BRINE_DISTILL("brine_distill", "brine"),
        DISTILL_ROTARY("distill_rotary", "liquid"),
        ROTARY_ACTIVATION("rotary_activation", "lithium"),
        ACTIVATION_INFUSION("activation_infusion", "tritium"),
        INFUSION_FUEL("infusion_fuel", "fuel");

        private final String key;
        private final String material;

        Edge(String key, String material) {
            this.key = key;
            this.material = material;
        }

        public String key() { return key; }
        public String material() { return material; }
    }
}
