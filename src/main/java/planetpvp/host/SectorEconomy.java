package planetpvp.host;

import mindustry.game.SectorInfo;
import mindustry.game.Team;
import mindustry.type.ItemSeq;
import planetpvp.Research;

import java.util.*;
import static mindustry.Vars.*;

/** A live sector owns its core inventory. While unloaded, the campaign owns that same balance. */
final class SectorEconomy {
    private final String key;
    private final Production production;
    private long cursor, lastTick;

    SectorEconomy(String key, Production production) {
        this.key = key;
        this.production = production;
    }

    static boolean online(Campaign.Data d, String map) { return d.p.containsKey("live." + map); }

    static boolean frozen(Campaign.Data d, String map) {
        return !online(d, map) && d.owners(map).size() > 1;
    }

    private static Set<String> frozenMaps(Campaign.Data d) {
        var seen = new HashSet<String>();
        var frozen = new HashSet<String>();
        for (String field : d.p.stringPropertyNames()) if (field.startsWith("base.")) {
            String map = field.substring(field.lastIndexOf('.') + 1);
            if (!seen.add(map) && !online(d, map)) frozen.add(map);
        }
        return frozen;
    }

    static ItemSeq stock(Campaign.Data d, String name, String map) {
        return Research.decode(d.p.getProperty("stock." + name + "." + map, ""));
    }

    static void store(Campaign.Data d, String name, String map, ItemSeq items) {
        d.p.setProperty("stock." + name + "." + map, Research.encode(items));
    }

    static void publish(Campaign.Data d, String key) {
        for (String name : d.owners(key)) publish(d, name, key);
    }

    static void publish(Campaign.Data d, String name, String key) {
        var core = Team.get(d.id(name)).core();
        if (core == null) return;
        var items = new ItemSeq();
        items.add(core.items);
        store(d, name, key, items);
        d.p.setProperty("capacity." + name + "." + key, "" + core.storageCapacity);
    }

    void open(Campaign.Data d) {
        for (String name : d.owners(key)) {
            Team team = Team.get(d.id(name));
            var core = team.core();
            if (core == null) continue;
            if (d.p.containsKey("stock." + name + "." + key)) {
                var saved = stock(d, name, key);
                for (var item : content.items())
                    core.items.set(item, Math.min(core.storageCapacity, saved.get(item)));
            }
            var stats = production.info(team);
            readRates(d, name, key, stats);
        }
        cursor = clock(d, key);
        lastTick = (long)state.tick;
        d.p.setProperty("live." + key, "1");
        publish(d, key);
    }

    private static String planet(String map) { return map.substring(0, map.indexOf('-')); }

    private static long clock(Campaign.Data d, String key) {
        return Long.parseLong(d.p.getProperty("ticks." + planet(key), "0"));
    }

    // Each playing worker advances the same planet clock. Use the furthest simulation
    // tick, never the sum of simultaneous worlds. Paused worlds have no tick delta.
    void advance(Campaign.Data d, long tick) {
        long current = clock(d, key);
        if (tick == lastTick) {
            cursor = current;
            return;
        }
        cursor += Math.max(0, tick - lastTick);
        lastTick = tick;
        if (cursor <= current) return;
        String planet = planet(key);
        d.p.setProperty("ticks." + planet, "" + cursor);
        long turns = cursor / (long)turnDuration - current / (long)turnDuration;
        if (turns == 0) return;
        var frozen = frozenMaps(d);
        for (String field : d.p.stringPropertyNames()) {
            if (!field.startsWith("rates.")) continue;
            var parts = field.split("\\.");
            String name = parts[1], map = parts[2];
            if (!planet(map).equals(planet) || !d.owns(name, map) || online(d, map) || frozen.contains(map)) continue;
            ItemSeq items = stock(d, name, map);
            int capacity = Integer.parseInt(d.p.getProperty("capacity." + name + "." + map));
            var stats = new SectorInfo();
            readRates(d, name, map, stats);
            // Universe.runTurn truncates fractional production once per turn.
            stats.production.each((item, stat) -> {
                int perTurn = (int)(stat.mean * (int)(turnDuration / 60));
                long amount = items.get(item) + perTurn * turns;
                items.set(item, (int)Math.max(0, Math.min(capacity, amount)));
            });
            store(d, name, map, items);
        }
    }

    void snapshot(Campaign.Data d) {
        publish(d, key);
        var owners = new HashSet<Team>();
        for (String name : d.owners(key)) owners.add(Team.get(d.id(name)));
        production.retain(owners);
    }

    void unload(Campaign.Data d) {
        snapshot(d);
        for (String name : d.owners(key)) {
            var stats = production.info(Team.get(d.id(name)));
            var rates = new StringJoiner(",");
            for (var item : content.items()) {
                var input = stats.production.get(item);
                var output = stats.rawProduction.get(item);
                float raw = output == null ? 0 : output.mean;
                float net = input == null ? 0 : Math.min(input.mean, raw);
                if (net != 0 || raw != 0) rates.add(item.name + "=" + net + ":" + raw);
            }
            String field = "rates." + name + "." + key;
            if (rates.length() == 0) d.p.remove(field);
            else d.p.setProperty(field, rates.toString());
        }
        d.p.remove("live." + key);
    }

    private static void readRates(Campaign.Data d, String name, String map, SectorInfo stats) {
        String value = d.p.getProperty("rates." + name + "." + map, "");
        if (value.isEmpty()) return;
        for (String entry : value.split(",")) {
            var parts = entry.split("[=:]");
            var item = content.item(parts[0]);
            if (item == null) continue;
            stats.production.get(item, SectorInfo.ExportStat::new).mean = Float.parseFloat(parts[1]);
            stats.rawProduction.get(item, SectorInfo.ExportStat::new).mean = Float.parseFloat(parts[2]);
        }
    }

    /** Only same-planet, established bases are part of this tree. Subtract outstanding
     * requests against live inventories until the owning worker has actually paid them. */
    static Map<String, ItemSeq> balances(Campaign.Data d, String name, String current) {
        var balances = new TreeMap<String, ItemSeq>();
        var frozen = frozenMaps(d);
        for (String map : d.owned(name)) {
            if (!planet(map).equals(planet(current))) continue;
            if (map.equals(current)) {
                var core = Team.get(d.id(name)).core();
                if (core == null) continue;
                var items = new ItemSeq();
                items.add(core.items);
                balances.put(map, items);
            } else if (!frozen.contains(map) && d.p.containsKey("stock." + name + "." + map)) {
                balances.put(map, stock(d, name, map));
            }
        }
        String prefix = "order." + name + ".";
        for (String field : d.p.stringPropertyNames()) if (field.startsWith(prefix)) {
            String map = field.split("\\.")[2];
            var items = balances.get(map);
            if (items != null) Research.decode(d.p.getProperty(field)).each((item, n) ->
                items.set(item, Math.max(0, items.get(item) - n)));
        }
        return balances;
    }
}
