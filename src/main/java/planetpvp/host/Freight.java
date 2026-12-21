package planetpvp.host;

import mindustry.game.Team;
import mindustry.world.blocks.campaign.LaunchPad.LaunchPadBuild;
import java.util.*;
import static mindustry.Vars.*;

/** Publish after the cleared pad is saved. The campaign commits receipts together with
 * core balances, including shipments to unloaded bases. */
final class Freight {
    private static final String BATCH = "ppvp-batch", CARGO = "ppvp-cargo", RECEIVED = "ppvp-recv-";
    private final String key;
    private final Campaign campaign;
    private final Map<String, Integer> staged = new TreeMap<>();
    private final Map<Team, Long> retry = new HashMap<>();

    Freight(Campaign campaign, String key) {
        this.campaign = campaign;
        this.key = key;
    }

    boolean route(Team team, String target) {
        retry.remove(team);
        return campaign.transact(d -> {
            String name = d.name(team.id);
            if (name == null || !d.owns(name, key) || team.core() == null ||
                !target.isEmpty() && !d.validRoute(name, key, target)) return false;
            String field = "route." + name + "." + key;
            if (target.isEmpty()) d.p.remove(field);
            else d.p.setProperty(field, target);
            return true;
        });
    }

    boolean ship(LaunchPadBuild pad) {
        long now = System.currentTimeMillis();
        if (now < retry.getOrDefault(pad.team, 0L)) return false;
        var d = campaign.read();
        String name = d.name(pad.team.id);
        String dest = d.p.getProperty("route." + name + "." + key, "");
        if (name == null || pad.team.core() == null || !d.validRoute(name, key, dest)) {
            retry.put(pad.team, now + 500);
            return false;
        }
        pad.items.each((item, amount) -> staged.merge("cargo." + name + "." + dest + "." + item.name, amount, Integer::sum));
        return true;
    }

    boolean pending() { return !staged.isEmpty(); }

    void beforeSave() {
        if (pending()) {
            var tags = state.rules.tags;
            tags.put(BATCH, "" + (Long.parseLong(tags.get(BATCH, "0")) + 1));
            StringJoiner lines = new StringJoiner(",");
            staged.forEach((k, v) -> lines.add(k + "=" + v));
            tags.put(CARGO, lines.toString());
        }
    }

    void publish() {
        var tags = state.rules.tags;
        if (!tags.containsKey(CARGO)) return;
        campaign.transact(d -> {
            String field = "sent." + key;
            if (Long.parseLong(tags.get(BATCH)) > Long.parseLong(d.p.getProperty(field, "0"))) {
                for (String pair : tags.get(CARGO).split(",")) {
                    var parts = pair.split("=");
                    long total = Long.parseLong(d.p.getProperty(parts[0], "0"));
                    d.p.setProperty(parts[0], "" + (total + Integer.parseInt(parts[1])));
                }
                d.p.setProperty(field, tags.get(BATCH));
            }
            return null;
        });
        tags.remove(CARGO);
        staged.clear();
    }

    static void indexReceipts(Campaign.Data d, String name, String map) {
        for (var item : content.items()) {
            String value = state.rules.tags.get(RECEIVED + name + "." + item.name);
            if (value != null) d.p.putIfAbsent("delivered." + name + "." + map + "." + item.name, value);
        }
    }

    static void receiveOffline(Campaign.Data d) {
        for (String field : d.p.stringPropertyNames()) {
            if (!field.startsWith("cargo.")) continue;
            String counter = "delivered." + field.substring(6);
            String count = d.p.getProperty(field);
            if (count.equals(d.p.getProperty(counter))) continue;
            var parts = field.split("\\.");
            String name = parts[1], dest = parts[2];
            if (!d.owns(name, dest) || SectorEconomy.online(d, dest) || SectorEconomy.frozen(d, dest)) continue;
            var item = content.item(parts[3]);
            int capacity = Integer.parseInt(d.p.getProperty("capacity." + name + "." + dest, "0"));
            if (capacity <= 0 || item == null) continue;
            var stock = SectorEconomy.stock(d, name, dest);
            long delivered = Long.parseLong(d.p.getProperty(counter, "0"));
            int amount = (int)Math.min(capacity - stock.get(item), Long.parseLong(count) - delivered);
            if (amount > 0) {
                stock.add(item, amount);
                SectorEconomy.store(d, name, dest, stock);
                d.p.setProperty(counter, "" + (delivered + amount));
            }
        }
    }

    void receive(Campaign.Data d) {
        for (String name : d.owners(key)) {
            var core = Team.get(d.id(name)).core();
            if (core == null) continue;
            for (var item : content.items()) {
                String count = d.p.getProperty("cargo." + name + "." + key + "." + item.name);
                if (count == null) continue;
                String field = RECEIVED + name + "." + item.name;
                String counter = "delivered." + name + "." + key + "." + item.name;
                long received = Long.parseLong(d.p.getProperty(counter, state.rules.tags.get(field, "0")));
                int room = core.storageCapacity - core.items.get(item);
                int amount = (int)Math.min(room, Long.parseLong(count) - received);
                if (amount > 0) {
                    core.items.add(item, amount);
                    received += amount;
                }
                d.p.setProperty(counter, "" + received);
                state.rules.tags.put(field, "" + received);
            }
        }
    }
}
