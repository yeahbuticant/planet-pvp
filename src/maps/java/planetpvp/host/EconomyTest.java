package planetpvp.host;

import arc.files.Fi;
import arc.util.Time;
import mindustry.content.*;
import mindustry.game.Team;
import mindustry.io.SaveIO;
import mindustry.type.ItemSeq;

import java.nio.file.*;
import java.util.List;

import static mindustry.Vars.*;
import static mindustry.content.Items.*;
import static planetpvp.host.CampaignTest.check;

/** Run real vanilla core and production hooks, then advance the shared turn clock deterministically. */
public final class EconomyTest extends HeadlessEngine {
    public static void main(String[] args) {
        try {
            new EconomyTest().test(Files.createTempDirectory(Path.of(args[0]), "economy-"));
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    private void test(Path root) throws Exception {
        initialize(root.resolve("config"));
        var production = new Production();
        production.install();
        String base = "serpulo-15", other = "serpulo-86", parallel = "serpulo-18";
        String name = "amber";
        var team = Team.sharded;
        var d = new Campaign.Data();
        d.register(name, List.of(base, other, parallel, "erekir-10"));
        d.register("blue", List.of("serpulo-81"));
        SectorTemplate.load(other);
        Territory.prepare(d, other, null);
        var source = new SectorEconomy(other, production);
        source.open(d);
        var core = team.core();
        var drill = Blocks.mechanicalDrill.newBuilding();
        drill.team = team;
        var crafter = Blocks.graphitePress.newBuilding();
        crafter.team = team;
        core.items.set(lead, 70);
        int cap = core.storageCapacity;
        for (int i = 0; i < 60; i++) {
            drill.produced(copper, 2);
            core.handleStack(copper, 3, null);
            core.removeStack(lead, 1);
            crafter.produced(graphite, 3);
            core.handleItem(crafter, graphite);
            core.handleStack(silicon, 1, null); // no local production
            Time.time += 61;
            production.info(team).update();
        }
        var stats = production.info(team);
        check(stats.production.get(copper).mean == 2 && stats.production.get(lead).mean == -1 &&
            stats.production.get(graphite).mean == 1 && stats.production.get(silicon).mean == 0, "vanilla rolling means");
        core.items.set(copper, 10);
        core.items.set(graphite, cap - 1);
        core.items.set(silicon, 0);
        var save = new Fi(root.resolve("before.msav").toFile());
        SaveIO.save(save);
        source.unload(d);
        SectorTemplate.load(base);
        Territory.prepare(d, base, null);
        var current = new SectorEconomy(base, new Production());
        var peer = new SectorEconomy(parallel, new Production());
        current.open(d);
        peer.open(d);
        long start = (long)state.tick, turn = (long)turnDuration;
        current.advance(d, start + turn - 1);
        peer.advance(d, start + turn - 1);
        check(SectorEconomy.stock(d, name, other).get(copper) == 10, "no early turn or double time");
        current.advance(d, start + turn);
        peer.advance(d, start + turn);
        var items = SectorEconomy.stock(d, name, other);
        check(items.get(copper) == 250 && items.get(lead) == 0 && items.get(graphite) == cap &&
            items.get(silicon) == 0, "production, consumption, storage and raw cap");
        d.size("blue", other, 3);
        current.advance(d, start + 2 * turn);
        check(SectorEconomy.stock(d, name, other).get(copper) == 250 &&
            !SectorEconomy.balances(d, name, base).containsKey(other), "contested offline sector frozen");
        d.lost("blue", other);
        System.out.println("Vanilla production windows, parallel clock, capacity, depletion and frozen sectors passed");

        peer.unload(d);
        var huge = new ItemSeq();
        huge.add(copper, 10000);
        SectorEconomy.store(d, "blue", "serpulo-81", huge);
        SectorEconomy.store(d, name, "erekir-10", huge);
        var small = new ItemSeq();
        small.add(copper, 150);
        SectorEconomy.store(d, name, parallel, small);
        var tech = new Technology(Planets.serpulo);
        tech.sample(d, base);
        int before = team.core().items.get(copper);
        check(tech.pay(d, team, base, "conveyor"), "pay using two unloaded maps");
        check(team.core().items.get(copper) == before && SectorEconomy.stock(d, name, other).get(copper) == 247 &&
            SectorEconomy.stock(d, name, parallel).get(copper) == 148, "proportional spend with active map last");
        check(SectorEconomy.stock(d, name, "erekir-10").get(copper) == 10000 &&
            SectorEconomy.stock(d, "blue", "serpulo-81").get(copper) == 10000, "planet and team isolation");
        SaveIO.load(save);
        source.open(d);
        check(team.core().items.get(copper) == 247, "offline balance restored");
        source.unload(d);
        String route = name + "." + other + ".lead";
        d.p.setProperty("cargo." + route, "" + (cap + 10));
        Freight.receiveOffline(d);
        Freight.receiveOffline(d);
        check(SectorEconomy.stock(d, name, other).get(lead) == cap &&
            ("" + cap).equals(d.p.getProperty("delivered." + route)), "offline delivery ceiling");
        SaveIO.load(save);
        source.open(d);
        team.core().items.remove(lead, 20);
        new Freight(new Campaign(root), other).receive(d);
        check(team.core().items.get(lead) == cap - 10, "previously delivered items are not received twice");
        check(team.core().items.get(copper) == 247, "no replay on second load");
        System.out.println("Pooled research, planet and faction isolation, offline cargo, reload and replay passed");

        var remote = new Campaign.Data();
        remote.register(name, List.of(base, other));
        remote.p.setProperty("live." + other, "1");
        SectorEconomy.store(remote, name, other, small);
        tech.sample(remote, base);
        check(tech.pay(remote, team, base, "conveyor") && !tech.pay(remote, team, base, "conveyor") &&
            !Technology.knows(remote, name, Blocks.conveyor), "remote payment must wait for withdrawal");
        team.core().items.set(copper, 2);
        check(tech.settle(remote, other) && !tech.settle(remote, other) && team.core().items.get(copper) == 0 &&
            "2".equals(remote.p.getProperty("paid.amber.conveyor.copper")), "live shortage credited exactly once");
        remote.lost(name, other);
        check(!remote.p.containsKey("stock.amber." + other), "lost base inventory removed");
        System.out.println("Live withdrawal conflict, duplicate request and loss passed");
    }
}
