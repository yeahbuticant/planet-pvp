package planetpvp.ui;

import arc.Core;
import arc.struct.*;
import arc.util.Reflect;
import mindustry.game.*;
import mindustry.type.Sector;
import mindustry.ui.dialogs.LaunchLoadoutDialog;
import mindustry.world.blocks.storage.CoreBlock;
import planetpvp.*;
import planetpvp.net.Lobby;
import java.util.function.Consumer;
import static mindustry.Vars.*;

/** Adapt vanilla's single-player launch dialog to the current faction and source map. */
final class LaunchDialog {
    static void show(Sector target, Consumer<String> send) {
        var team = player.team();
        if (team.core() == null) return;
        var origin = target.planet.sectors.get(Integer.parseInt(state.rules.tags.get(Lobby.SECTOR).split("-")[1]));
        var from = new Sector(origin.planet, origin.tile);
        from.preset = origin.preset;
        from.info.items.add(team.core().items);

        var cache = schematics.getLoadouts();
        var original = new ObjectMap<>(cache);
        try {
            // The normal cache is filtered by personal campaign progress when the game starts.
            // The dialog reads it synchronously, then keeps references to the selected schematics.
            cache.clear();
            CoreBlock best = (CoreBlock)target.planet.defaultCore;
            if (target.allowLaunchSchematics()) {
                for (var core : team.cores()) if (core.block.size > best.size) best = (CoreBlock)core.block;
            }
            for (var block : content.blocks()) {
                if (block instanceof CoreBlock core) {
                    var basic = schematics.getDefaultLoadout(core);
                    if (basic != null) add(basic, target, best.size);
                }
            }
            if (target.allowLaunchSchematics()) {
                int max = schematics.getMaxLaunchSize(best);
                for (var s : schematics.all()) {
                    if (s.width <= max && s.height <= max) add(s, target, best.size);
                }
            }
            if (cache.isEmpty()) {
                ui.showInfo("没有符合当前阵营科技和区块条件的核心蓝图");
                return;
            }
            CoreBlock selected = (CoreBlock)target.planet.defaultCore;
            for (var block : cache.keys()) if (block.size > selected.size) selected = block;
            open(selected, from, target, send);
        } finally {
            cache.clear();
            cache.putAll(original);
        }
    }

    private static void add(Schematic s, Sector target, int size) {
        if (Deployment.allowed(Deployment.localLinks(s), target, size, c -> Research.initial(c) || state.rules.researched.contains(c)))
            schematics.getLoadouts(s.findCore()).addUnique(s);
    }

    private static void open(CoreBlock core, Sector from, Sector target, Consumer<String> send) {
        var dialog = new LaunchLoadoutDialog();
        // Universe stores these preferences globally, even when opening and cancelling the dialog.
        String prefix = "ppvp-" + target.planet.name + "-";
        String[] keys = {"maxresources", "launch-resources-seq", "lastloadout-" + core.name};
        var previous = new Object[keys.length];
        Object last = Reflect.get(Universe.class, universe, "lastLoadout");
        Object resources = Reflect.get(Universe.class, universe, "lastLaunchResources");
        for (int i = 0; i < keys.length; i++) {
            previous[i] = Core.settings.get(keys[i], null);
            restore(keys[i], Core.settings.get(prefix + keys[i], null));
        }
        Runnable cleanup = () -> {
            for (int i = 0; i < keys.length; i++) {
                if (target.allowLaunchLoadout() || i != 1)
                    restore(prefix + keys[i], Core.settings.get(keys[i], null));
                restore(keys[i], previous[i]);
            }
            Reflect.set(Universe.class, universe, "lastLoadout", last);
            Reflect.set(Universe.class, universe, "lastLaunchResources", resources);
        };
        dialog.hidden(cleanup);
        try {
            dialog.show(core, from, target, () -> {
                var plan = new Deployment.Plan(Deployment.localLinks(universe.getLastLoadout()), universe.getLaunchResources());
                String payload = plan.encode();
                if (payload.length() > Deployment.MAX_PAYLOAD) Core.app.post(() -> ui.showInfo("蓝图配置过大，请简化后再发射"));
                else send.accept(payload);
            });
            dialog.buttons.getCells().peek().get().name = "ppvp-confirm";
        } catch (RuntimeException failure) {
            cleanup.run();
            throw failure;
        }
    }

    private static void restore(String key, Object value) {
        if (value == null) Core.settings.remove(key);
        else Core.settings.put(key, value);
    }
}
