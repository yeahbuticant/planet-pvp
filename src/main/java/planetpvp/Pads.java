package planetpvp;

import mindustry.content.Blocks;
import mindustry.world.blocks.campaign.Accelerator;
import mindustry.gen.Building;
import mindustry.type.Item;
import mindustry.world.blocks.campaign.LaunchPad;
import mindustry.world.blocks.campaign.LaunchPad.LaunchPadBuild;
import arc.scene.ui.layout.Table;
import mindustry.gen.Player;
import planetpvp.net.Lobby;
import java.util.function.Predicate;
import static mindustry.Vars.*;

/** Reuse both vanilla buildings, power, oil, launch counter and launch effects. */
public final class Pads {
    public static void install(Predicate<LaunchPadBuild> ship, Runnable chooseRoute) {
        // Keep legacy buildings and their inventories intact, but inert in a PvP world.
        Accelerator accelerator = (Accelerator)Blocks.interplanetaryAccelerator;
        var vanilla = accelerator.buildType;
        accelerator.buildType = () -> {
            if (!headless && (state == null || !state.rules.tags.containsKey(Lobby.SECTOR))) return vanilla.get();
            return accelerator.new AcceleratorBuild() {
                @Override public boolean canLaunch() { return false; }
                @Override public boolean shouldConsume() { return false; }
                @Override public boolean acceptItem(Building source, Item item) { return false; }
                @Override public boolean shouldShowConfigure(Player p) { return false; }
                @Override public void updateTile() {}
            };
        };
        for (var block : new mindustry.world.Block[]{Blocks.launchPad, Blocks.advancedLaunchPad}) {
            LaunchPad pad = (LaunchPad)block;
            var original = pad.buildType;
            pad.buildType = () -> {
                if (state == null || !headless && !state.rules.tags.containsKey(Lobby.SECTOR)) return original.get();
                return pad.new LaunchPadBuild() {
                    @Override public void updateTile() {
                        if (items.total() >= pad.itemCapacity && launchCounter + edelta() >= pad.launchTime) {
                            if (net.client()) {
                                if (team == player.team() && state.rules.tags.get(Research.ROUTE, "").isEmpty()) return;
                            } else if (!ship.test(this)) return;
                        }
                        super.updateTile();
                    }

                    @Override public boolean shouldShowConfigure(Player p) { return p.team() == team; }

                    @Override public void buildConfiguration(Table table) {
                        table.button("@ppvp.route", () -> {
                            deselect();
                            chooseRoute.run();
                        }).size(200f, 50f);
                    }
                };
            };
        }
    }
}
