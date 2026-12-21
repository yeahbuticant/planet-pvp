package planetpvp.host;

import arc.Events;
import mindustry.game.EventType.Trigger;
import mindustry.game.SectorInfo;
import mindustry.game.Team;
import mindustry.gen.*;
import mindustry.type.Item;
import mindustry.world.blocks.heat.HeatProducer;
import mindustry.world.blocks.production.*;
import mindustry.world.blocks.storage.*;

import java.util.*;
import static mindustry.Vars.*;

/** Feed vanilla's per-second, 60-sample SectorInfo windows without enabling personal campaign saves. */
final class Production {
    private final Map<Team, SectorInfo> stats = new HashMap<>();

    SectorInfo info(Team team) { return stats.computeIfAbsent(team, ignored -> new SectorInfo()); }

    void retain(Set<Team> owners) { stats.keySet().retainAll(owners); }

    void install() {
        Events.run(Trigger.beforeGameUpdate, () -> stats.values().forEach(SectorInfo::update));
        Events.run(Trigger.afterGameUpdate, () -> {
            // MinerComp resets its timer on a successful mining cycle.
            for (var unit : Groups.unit) {
                if (unit.mineTimer != 0 || !unit.mining()) continue;
                var item = unit.getMineResult(unit.mineTile);
                if (item != null) info(unit.team).handleProduction(item, 1);
            }
        });
        // In a PvP world vanilla skips the campaign-only, default-team hooks. Wrap the
        // original building classes inside this worker before reading any map tiles.
        for (var block : content.blocks()) {
            if (block instanceof CoreBlock core) {
                core.buildType = () -> core.new CoreBuild() {
                    @Override public void handleStack(Item item, int amount, Teamc source) {
                        super.handleStack(item, amount, source);
                        if (!core.incinerateNonBuildable || item.buildable) info(team).handleCoreItem(item, amount);
                    }
                    @Override public void handleItem(Building source, Item item) {
                        super.handleItem(source, item);
                        if (!core.incinerateNonBuildable || item.buildable) info(team).handleCoreItem(item, 1);
                    }
                    @Override public int removeStack(Item item, int amount) {
                        int removed = super.removeStack(item, amount);
                        info(team).handleCoreItem(item, -removed);
                        return removed;
                    }
                    @Override public void itemTaken(Item item) {
                        super.itemTaken(item);
                        info(team).handleCoreItem(item, -1);
                    }
                };
            } else if (block instanceof StorageBlock storage) {
                storage.buildType = () -> storage.new StorageBuild() {
                    @Override public int removeStack(Item item, int amount) {
                        int removed = super.removeStack(item, amount);
                        if (linkedCore != null) info(team).handleCoreItem(item, -removed);
                        return removed;
                    }
                };
            } else if (block instanceof BurstDrill b) {
                b.buildType = () -> b.new BurstDrillBuild() {
                    @Override public void produced(Item item, int n) { info(team).handleProduction(item, n); }
                };
            } else if (block instanceof Drill b) {
                b.buildType = () -> b.new DrillBuild() {
                    @Override public void produced(Item item, int n) { info(team).handleProduction(item, n); }
                };
            } else if (block instanceof BeamDrill b) {
                b.buildType = () -> b.new BeamDrillBuild() {
                    @Override public void produced(Item item, int n) { info(team).handleProduction(item, n); }
                };
            } else if (block instanceof WallCrafter b) {
                b.buildType = () -> b.new WallCrafterBuild() {
                    @Override public void produced(Item item, int n) { info(team).handleProduction(item, n); }
                };
            } else if (block instanceof Separator b) {
                b.buildType = () -> b.new SeparatorBuild() {
                    @Override public void produced(Item item, int n) { info(team).handleProduction(item, n); }
                };
            } else if (block instanceof HeatProducer b) {
                b.buildType = () -> b.new HeatProducerBuild() {
                    @Override public void produced(Item item, int n) { info(team).handleProduction(item, n); }
                };
            } else if (block instanceof HeatCrafter b) {
                b.buildType = () -> b.new HeatCrafterBuild() {
                    @Override public void produced(Item item, int n) { info(team).handleProduction(item, n); }
                };
            } else if (block instanceof AttributeCrafter b) {
                b.buildType = () -> b.new AttributeCrafterBuild() {
                    @Override public void produced(Item item, int n) { info(team).handleProduction(item, n); }
                };
            } else if (block instanceof GenericCrafter b) {
                b.buildType = () -> b.new GenericCrafterBuild() {
                    @Override public void produced(Item item, int n) { info(team).handleProduction(item, n); }
                };
            }
        }
    }
}
