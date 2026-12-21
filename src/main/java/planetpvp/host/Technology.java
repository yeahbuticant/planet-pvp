package planetpvp.host;

import mindustry.content.*;
import mindustry.content.TechTree.TechNode;
import mindustry.ctype.UnlockableContent;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.net.Administration.ActionType;
import mindustry.type.*;
import mindustry.world.Block;
import mindustry.world.blocks.units.*;
import planetpvp.Research;
import planetpvp.net.Lobby;

import java.util.*;
import static mindustry.Vars.*;

final class Technology {
    final Map<String, TechNode> nodes = new LinkedHashMap<>();
    private final Map<Team, Rules> views = new HashMap<>();
    private final Map<Team, String> versions = new HashMap<>();
    private final Map<Team, String> inventories = new HashMap<>();

    Technology(Planet planet) {
        planet.techTree.each(n -> {
            if (n.content != Blocks.interplanetaryAccelerator) nodes.put(n.content.name, n);
        });
        netServer.admins.addActionFilter(a -> {
            if (a.player == null) return true;
            Team t = a.player.team();
            if (a.type == ActionType.placeBlock && a.block != null) return permits(t, a.block);
            if (a.type == ActionType.configure && a.tile != null && a.tile.block() instanceof UnitFactory f) {
                if (a.config instanceof UnitType type) return permits(t, type);
                if (a.config instanceof Integer i && i >= 0 && i < f.plans.size) return permits(t, f.plans.get(i).unit);
            }
            return true;
        });
        // This JVM hosts only one PvP sector. Stop production before a locked plan consumes
        // materials, including plans loaded from saves or configured through logic.
        for (Block block : content.blocks()) {
            if (block instanceof UnitFactory factory) {
                factory.buildType = () -> factory.new UnitFactoryBuild() {
                    @Override public boolean shouldConsume() {
                        return super.shouldConsume() && currentPlan >= 0 && currentPlan < factory.plans.size && permits(team, unit());
                    }
                };
            } else if (block instanceof Reconstructor reconstructor) {
                reconstructor.buildType = () -> reconstructor.new ReconstructorBuild() {
                    @Override public boolean hasUpgrade(UnitType type) {
                        return super.hasUpgrade(type) && permits(team, upgrade(type));
                    }
                };
            } else if (block instanceof UnitAssembler assembler) {
                assembler.buildType = () -> assembler.new UnitAssemblerBuild() {
                    @Override public boolean shouldConsume() {
                        return permits(team, unit()) && super.shouldConsume();
                    }
                };
            }
        }
    }

    boolean permits(Team team, UnlockableContent c) {
        var rules = views.get(team);
        if (rules == null || c == Blocks.interplanetaryAccelerator) return false;
        if (c instanceof Block b) return !rules.isBanned(b);
        return !(c instanceof UnitType u) || !rules.isBanned(u);
    }

    static boolean knows(Campaign.Data d, String name, UnlockableContent c) {
        return c != Blocks.interplanetaryAccelerator &&
            (Research.initial(c) || d.p.containsKey("tech." + name + "." + c.name));
    }

    private static void changed(Campaign.Data d, String name) {
        String k = "revision." + name;
        d.p.setProperty(k, "" + (Long.parseLong(d.p.getProperty(k, "0")) + 1));
    }

    private static void discover(Campaign.Data d, String name, UnlockableContent c) {
        if (!knows(d, name, c)) {
            d.p.setProperty("tech." + name + "." + c.name, "1");
            changed(d, name);
        }
    }

    void sample(Campaign.Data d, String key) {
        for (var b : Groups.build) {
            String name = d.name(b.team.id);
            if (name == null || !d.owns(name, key)) continue;
            if (b.items != null) b.items.each((i, n) -> { if (n > 0) discover(d, name, i); });
            if (b.liquids != null) b.liquids.each((l, n) -> { if (n > 0) discover(d, name, l); });
        }
        for (String name : d.owners(key)) {
            var core = Team.get(d.id(name)).core();
            if (core != null) core.items.each((i, n) -> { if (n > 0) discover(d, name, i); });
        }
    }

    private static String payment(String name, TechNode node, Item item) {
        return "paid." + name + "." + node.content.name + "." + item.name;
    }

    private static int remaining(Campaign.Data d, String name, TechNode node, ItemStack req) {
        return req.amount - Integer.parseInt(d.p.getProperty(payment(name, node, req.item), "0"));
    }

    // Only already withdrawn material is credited. Orders are not research progress.
    private static void credit(Campaign.Data d, String name, TechNode node, ItemSeq used) {
        boolean complete = true;
        for (var req : node.requirements) {
            int left = remaining(d, name, node, req) - used.get(req.item);
            if (used.has(req.item)) d.p.setProperty(payment(name, node, req.item), "" + (req.amount - left));
            if (left > 0) complete = false;
        }
        if (complete) {
            discover(d, name, node.content);
            for (var req : node.requirements) d.p.remove(payment(name, node, req.item));
        } else if (used.total > 0) changed(d, name);
    }

    boolean pay(Campaign.Data d, Team team, String key, String target) {
        var node = nodes.get(target);
        String name = d.name(team.id);
        var core = team.core();
        if (name == null || !d.owns(name, key) || core == null || node == null ||
            knows(d, name, node.content) || Research.missing(node, c -> knows(d, name, c)) != null) return false;
        for (String field : d.p.stringPropertyNames())
            if (field.startsWith("order." + name + ".") && field.endsWith("." + target)) return false;

        var sources = SectorEconomy.balances(d, name, key);
        var local = sources.remove(key);
        var used = new ItemSeq();
        var orders = new TreeMap<String, ItemSeq>();
        for (var req : node.requirements) {
            Item item = req.item;
            int left = remaining(d, name, node, req);
            long total = 0;
            for (var balance : sources.values()) total += balance.get(item);
            // Vanilla ResearchDialog takes a proportional share from other bases first.
            double share = (double)Math.min(left, total + local.get(item)) / Math.max(1L, total);
            for (var source : sources.entrySet()) {
                if (left <= 0) break;
                String map = source.getKey();
                var balance = source.getValue();
                int available = balance.get(item);
                int take = Math.min(left, Math.min(available, (int)Math.ceil(share * available)));
                if (take <= 0) continue;
                if (SectorEconomy.online(d, map)) {
                    orders.computeIfAbsent(map, ignored -> new ItemSeq()).add(item, take);
                } else {
                    balance.remove(item, take);
                    SectorEconomy.store(d, name, map, balance);
                    used.add(item, take);
                }
                left -= take;
            }
            int take = Math.min(left, local.get(item));
            if (take > 0) {
                core.items.remove(item, take);
                used.add(item, take);
            }
        }
        orders.forEach((map, bill) -> d.p.setProperty("order." + name + "." + map + "." + target, Research.encode(bill)));
        credit(d, name, node, used);
        SectorEconomy.publish(d, key);
        return used.total > 0 || !orders.isEmpty() || node.requirements.length == 0;
    }

    /** Executed on the source map's game thread under the campaign lock. Building and
     * launch costs can change inventory since the last snapshot. Never overdraw it. */
    boolean settle(Campaign.Data d, String key) {
        boolean paid = false;
        for (String name : d.owners(key)) {
            var core = Team.get(d.id(name)).core();
            String prefix = "order." + name + "." + key + ".";
            for (String field : d.p.stringPropertyNames()) if (field.startsWith(prefix)) {
                var bill = Research.decode((String)d.p.remove(field));
                var node = nodes.get(field.substring(prefix.length()));
                if (core == null || node == null || knows(d, name, node.content)) continue;
                var used = new ItemSeq();
                for (var req : node.requirements) {
                    int take = Math.min(bill.get(req.item), Math.min(core.items.get(req.item), remaining(d, name, node, req)));
                    if (take <= 0) continue;
                    core.items.remove(req.item, take);
                    used.add(req.item, take);
                    paid = true;
                }
                credit(d, name, node, used);
            }
        }
        return paid;
    }

    void refresh(Campaign.Data d, String key, Player joined) {
        for (String name : d.owners(key)) {
            Team team = Team.get(d.id(name));
            String route = d.p.getProperty("route." + name + "." + key, "");
            String rev = d.p.getProperty("revision." + name, "0") + "/" + route;
            boolean changed = !rev.equals(versions.get(team));
            if (changed) {
                Rules view = state.rules.copy();
                view.tags.put(Lobby.TEAM, name);
                view.tags.put(Research.ROUTE, route);
                view.hideBannedBlocks = true;
                view.researched.clear();
                for (var preset : content.sectors()) view.researched.add(preset);
                for (var n : TechTree.all) {
                    var c = n.content;
                    if (c == Blocks.interplanetaryAccelerator) continue;
                    if (knows(d, name, c)) view.researched.add(c);
                    else {
                        if (c instanceof Block b) view.bannedBlocks.add(b);
                        if (c instanceof UnitType u) view.bannedUnits.add(u);
                        for (var stack : n.requirements) {
                            String paid = d.p.getProperty("paid." + name + "." + c.name + "." + stack.item.name);
                            if (paid != null) view.tags.put(Research.PAID + c.name + "." + stack.item.name, paid);
                        }
                    }
                }
                if (!knows(d, name, Blocks.advancedLaunchPad)) view.bannedBlocks.add(Blocks.launchPad);
                versions.put(team, rev);
                views.put(team, view);
            }
            var total = new ItemSeq();
            SectorEconomy.balances(d, name, key).values().forEach(total::add);
            String stock = Research.encode(total);
            boolean updated = !stock.equals(inventories.put(team, stock));
            for (var p : Groups.player) if (p.team() == team) {
                if (changed || p == joined) Call.setRules(p.con, views.get(team));
                if (updated || p == joined) Call.clientPacketReliable(p.con, Research.STOCK, stock);
            }
        }
    }
}
