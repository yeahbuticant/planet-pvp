package planetpvp.host;

import arc.struct.IntSeq;
import mindustry.content.*;
import mindustry.game.Schematic;
import mindustry.game.Schematics;
import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.gen.*;
import planetpvp.Deployment;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import java.util.*;
import static mindustry.Vars.*;

/** Invoked on the sector's game thread only, after the network handshake. */
final class Territory {
    static final int RADIUS = 30;
    private static final String INITIALIZED = "ppvp-settled";

    static void prepare(Campaign.Data data, String key, String legacyTeam) {
        if (state.rules.tags.containsKey(INITIALIZED)) return;
        String owner = legacyTeam != null ? legacyTeam : data.owners(key).stream().findFirst().orElse(null);
        if (owner != null) {
            Team team = Team.get(data.id(owner));
            settle(team);
            if (legacyTeam == null && team.core() != null && team.core().items.empty()) supply(team);
        }
    }

    private static void settle(Team team) {
        Team previous = state.rules.defaultTeam;
        if (team != previous) {
            var positions = new IntSeq();
            for (var tile : world.tiles)
                if (tile.build != null && tile.isCenter() && tile.team() == previous) positions.add(tile.pos());
            Call.setTeams(positions.toArray(), team);
            Groups.unit.each(u -> { if (u.team == previous) u.team(team); });
        }
        state.rules.tags.put(INITIALIZED, "true");
    }

    static String enter(Campaign.Data data, String name, String key, boolean landing) {
        return enter(data, name, key, landing, null);
    }

    static String enter(Campaign.Data data, String name, String key, boolean landing, Deployment.Plan plan) {
        if (!data.allowed(name, key, landing)) return "阵营已出局或失去登陆条件";
        Team team = Team.get(data.id(name));
        boolean initialized = state.rules.tags.containsKey(INITIALIZED);
        if (initialized && data.owns(name, key)) {
            if (team.core() == null) return "该区块的己方核心已失守";
            data.size(name, key, best(team));
            return null;
        }
        var target = state.rules.planet.sectors.get(Integer.parseInt(key.split("-")[1]));
        if (plan == null) plan = Deployment.basic(target);
        if (!initialized) {
            var original = state.rules.defaultTeam.core();
            if (original == null) return "区块没有初始核心";
            int x = original.tileX(), y = original.tileY();
            if (target.allowLaunchSchematics() && !fits(plan.schematic(), team, x, y, original))
                return "初始降落点无法安全放下整张蓝图，物资已退回";
            settle(team);
            if (target.allowLaunchSchematics()) place(team, plan.schematic(), x, y);
        } else {
            var site = selectSite(team, plan.schematic());
            if (site == null) return "外围降落点无法安全放下整张蓝图，物资已退回";
            clearAndLand(team, site, plan.schematic());
        }
        if (team.core() == null) return "该区块的己方核心已失守";
        if (target.preset != null && target.preset.addStartingItems) supply(team);
        else for (var stack : plan.cargo())
            Call.setItem(team.core(), stack.item, Math.min(team.core().storageCapacity, stack.amount));
        data.size(name, key, best(team));
        return null;
    }

    static int best(Team team) {
        int size = 0;
        for (var core : team.cores()) size = Math.max(size, core.block.size);
        return size;
    }

    static SectorTemplate.Site selectSite(Team team, Schematic schematic) {
        String text = state.rules.tags.get(SectorTemplate.LANDINGS);
        if (text == null) return null;
        var block = schematic.findCore();
        SectorTemplate.Site best = null;
        double farthest = -1;
        for (var site : SectorTemplate.positions(text)) {
            float x = site.x() * tilesize + block.offset, y = site.y() * tilesize + block.offset;
            double nearest = Double.MAX_VALUE;
            for (var other : state.teams.getActive()) for (var core : other.cores)
                nearest = Math.min(nearest, core.dst(x, y) / tilesize - core.block.size / 2f);
            if (nearest <= RADIUS || nearest <= farthest) continue;
            if (fits(schematic, team, site.x(), site.y(), null)) {
                best = site;
                farthest = nearest;
            }
        }
        return best;
    }

    private static boolean fits(Schematic schematic, Team team, int x, int y, CoreBuild original) {
        var anchor = schematic.tiles.find(t -> t.block instanceof CoreBlock);
        for (var t : schematic.tiles) {
            int start = -(t.block.size - 1) / 2;
            for (int i = start; i < start + t.block.size; i++) for (int j = start; j < start + t.block.size; j++) {
                var tile = world.tile(x + t.x - anchor.x + i, y + t.y - anchor.y + j);
                if (tile == null || tile.floor().isLiquid || world.getDarkness(tile.x, tile.y) >= 3) return false;
                if (tile.build != null && tile.build != original && (original != null || tile.team() == team ||
                    tile.team() == Team.derelict || tile.build instanceof CoreBuild)) return false;
            }
        }
        return true;
    }

    private static void clearAndLand(Team team, SectorTemplate.Site site, Schematic schematic) {
        var block = schematic.findCore();
        float x = site.x() * tilesize + block.offset, y = site.y() * tilesize + block.offset;
        var remove = new ArrayList<Building>();
        for (var tile : world.tiles) {
            var b = tile.build;
            if (b != null && tile.isCenter() && b.team != team && b.team != Team.derelict
                && !(b instanceof CoreBuild) && b.dst(x, y) <= RADIUS * tilesize) remove.add(b);
        }
        for (var build : remove) build.tile.removeNet();
        place(team, schematic, site.x(), site.y());
    }

    private static void place(Team team, Schematic schematic, int x, int y) {
        // Vanilla places tiles locally. Queue the matching reliable tile packets before
        // placeLoadout broadcasts configuration changes to already connected clients.
        if (net.server()) {
            var anchor = schematic.tiles.find(t -> t.block instanceof CoreBlock);
            for (var t : schematic.tiles.copy().sort(t -> -t.block.schematicPriority)) {
                var packet = new SetTileCallPacket();
                packet.tile = world.tile(x + t.x - anchor.x, y + t.y - anchor.y);
                packet.team = team;
                packet.block = t.block;
                packet.rotation = t.rotation;
                net.send(packet, true);
            }
        }
        Schematics.placeLoadout(schematic, x, y, team);
    }

    private static void supply(Team team) {
        var core = team.core();
        for (var stack : state.rules.loadout)
            if (stack.item.isOnPlanet(state.rules.planet))
                Call.setItem(core, stack.item, Math.min(core.storageCapacity, stack.amount));
        if (core.items.empty()) Call.setItem(core, state.rules.planet == Planets.erekir ? Items.beryllium : Items.copper, 100);
    }

    static boolean sync(Campaign.Data data, String key) {
        if (!state.rules.tags.containsKey(INITIALIZED)) return false;
        boolean changed = false;
        for (String name : data.owners(key)) {
            Team team = Team.get(data.id(name));
            if (team.core() == null) {
                data.lost(name, key);
                changed = true;
            } else data.size(name, key, best(team));
        }
        for (var active : state.teams.getActive().copy()) {
            String name = data.name(active.team.id);
            if (name != null && data.out(name) && active.team.core() != null) {
                active.destroyToDerelict();
                changed = true;
            }
        }
        return changed;
    }
}
