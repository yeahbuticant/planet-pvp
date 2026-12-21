package planetpvp.host;

import arc.files.Fi;
import mindustry.content.*;
import mindustry.game.Team;
import mindustry.io.SaveIO;
import mindustry.world.blocks.campaign.LaunchPad.LaunchPadBuild;
import planetpvp.Pads;
import planetpvp.Deployment;
import mindustry.game.Schematic;
import mindustry.game.Schematic.Stile;
import mindustry.type.ItemSeq;
import java.nio.file.*;
import java.util.*;
import static mindustry.Vars.*;

public final class CampaignTest extends HeadlessEngine {
    public static void main(String[] args) {
        try {
            if (args.length > 1) {
                var root = Path.of(args[0]);
                new CampaignTest().initialize(root.resolve("fixture"));
                if (args[1].equals("four")) {
                    SectorTemplate.load("serpulo-86");
                    var config = new Properties();
                    try (var in = Files.newBufferedReader(root.resolve("host.properties"))) { config.load(in); }
                    new Campaign(root).transact(d -> {
                        for (String name : List.of("amber", "blue", "green", "purple")) {
                            d.register(name, List.of(config.getProperty(name + ".maps").split(",")));
                            check(Territory.enter(d, name, "serpulo-86", true) == null, "four-way landing " + name);
                            Team.get(d.id(name)).core().items.set(Items.copper, 100);
                        }
                        return null;
                    });
                    for (int id = 713000; id < 713004; id++) {
                        var marker = new mindustry.game.MapObjectives.ShapeMarker();
                        marker.minimap = 1;
                        state.markers.add(id, marker);
                    }
                    SaveIO.save(new Fi(Files.createDirectories(root.resolve("sectors/serpulo-86")).resolve("world.msav").toFile()));
                    System.exit(0);
                }
                SectorTemplate.load("serpulo-81");
                new Campaign(root).transact(d -> {
                    d.p.setProperty("tech.blue.sorter", "1");
                    d.p.setProperty("tech.blue.copper", "1");
                    return null;
                });
                var core = state.rules.defaultTeam.core();
                core.items.set(Items.copper, 1250);
                core.items.set(Items.lead, 850);
                SaveIO.save(new Fi(Files.createDirectories(root.resolve("sectors/serpulo-81")).resolve("world.msav").toFile()));
            } else new CampaignTest().test(Files.createTempDirectory(Path.of(args[0]), "campaign-"));
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
    static void check(boolean ok, String description) {
        if (!ok) throw new AssertionError(description);
    }

    void test(Path dir) throws Exception {
        initialize(dir.resolve("test"));
        testSaveDeletion(Files.createDirectory(dir.resolve("match-test")));
        var db = new Campaign(dir);
        var checkData = new Campaign.Data();
        checkData.register("amber", List.of("serpulo-15", "erekir-10"));
        for (var planet : List.of(Planets.serpulo, Planets.erekir)) for (var sec : planet.sectors) {
            String map = planet.name + "-" + sec.id;
            boolean preset = sec.preset != null && sec.preset.requireUnlock;
            boolean adjacent = planet == Planets.serpulo && sec.isNear(planet.sectors.get(15));
            check(checkData.allowed("amber", map, true) == (preset || adjacent || checkData.owns("amber", map)), "launch gate " + map);
        }
        System.out.println("Campaign gate metadata matches all 364 sectors");
        testLoadouts();
        SectorTemplate.load("erekir-10");
        Territory.prepare(checkData, "erekir-10", null);
        check(Team.sharded.core().items.get(Items.beryllium) > 0, "Erekir initial supply");
        check(!Flights.reserve(checkData, Team.sharded, "erekir-10", "erekir-88", "test").isEmpty(), "insufficient launch funds");
        var costs = planetpvp.Deployment.cost(Planets.erekir.sectors.get(88));
        for (var stack : costs) Team.sharded.core().items.set(stack.item, stack.amount);
        check(Flights.reserve(checkData, Team.sharded, "erekir-10", "erekir-88", "test").isEmpty(), "reserve launch");
        check(Team.sharded.core().items.empty(), "paid exact loadout");
        check(!Flights.valid(checkData, "amber", "erekir-88", "wrong"), "wrong player");
        Flights.expire(checkData, Long.MAX_VALUE);
        new Freight(db, "erekir-10").receive(checkData);
        check(Team.sharded.core().items.has(costs), "timed out launch refunded");
        System.out.println("Erekir launch payment, authorization and refund passed");
        String source = "serpulo-81";
        String near = "serpulo-" + Planets.serpulo.sectors.get(81).near().find(s -> s.preset == null).id;
        var flight = new Campaign.Data();
        flight.register("amber", List.of(source));
        SectorTemplate.load(source);
        Territory.prepare(flight, source, null);
        var shard = Team.sharded.core();
        check(shard.block == Blocks.coreShard && Territory.best(Team.sharded) == 3, "tier-one source");
        check(!Flights.reserve(flight, Team.sharded, source, near, "test").isEmpty(), "launch still requires resources");
        shard.items.clear();
        for (var stack : Blocks.coreShard.requirements) shard.items.add(stack.item, stack.amount);
        check(Flights.reserve(flight, Team.sharded, source, near, "test").isEmpty(), "shard launch");
        check(shard.items.empty(), "shard launch charged");
        SectorTemplate.load(near);
        Territory.prepare(flight, near, null);
        check(Flights.arrive(flight, "amber", near, true, "test") == null && flight.owns("amber", near)
            && Team.sharded.core() != null, "shard arrival");
        System.out.println("Shard launch and landing passed: " + source + " -> " + near);
        String key = "serpulo-86", dest = "serpulo-15";
        var d = db.transact(data -> {
            data.register("amber", List.of(key, dest));
            data.register("blue", List.of("serpulo-81"));
            return data;
        });
        Team a = Team.sharded, b = Team.blue;
        var freight = new Freight(db, key);
        Pads.install(freight::ship, () -> {});
        SectorTemplate.load(key);
        state.rules.planet = Planets.serpulo;
        Territory.prepare(d, key, null);
        check(!d.allowed("blue", key, false) && d.allowed("blue", key, true), "preset entry");
        check(!d.frontier("blue").contains(dest), "no remote numbered launch");
        check(d.frontier("blue", "serpulo-81").contains(near), "shard can launch to a neighboring sector");
        var site = Territory.selectSite(b, Loadouts.basicShard);
        var core = a.core();
        System.out.println("Frontier starter " + core.items);
        int x = site.x(), y = site.y(), sign = x > world.width()/2 ? -1 : 1;
        var close = world.tile(x + 30*sign, y);
        var far = world.tile(x + 31*sign, y);
        var ruin = world.tile(x, y+4);
        close.setBlock(Blocks.copperWall, a);
        far.setBlock(Blocks.copperWall, a);
        ruin.setBlock(Blocks.copperWall, Team.derelict);
        check(Territory.enter(d, "blue", key, true) == null, "invasion");
        check(a.core() == core && b.core().tile == world.tile(x, y), "protected defender/new attacker core");
        check(close.build == null && far.build != null && ruin.build != null, "exact radius / ruins");
        close.setBlock(Blocks.copperWall, a);
        check(Territory.enter(d, "blue", key, true) == null && close.build != null && b.cores().size == 1, "no repeat invasion");
        System.out.println("Landing, territory, adjacency, core protection and replay passed");

        var tech = new Technology(Planets.serpulo);
        var accelerator = Blocks.interplanetaryAccelerator;
        d.p.setProperty("tech.amber." + accelerator.name, "1");
        tech.sample(d, key);
        tech.refresh(d, key, null);
        check(!Technology.knows(d, "amber", accelerator) && !tech.permits(a, accelerator)
            && !tech.pay(d, b, key, accelerator.name) && !tech.nodes.containsKey(accelerator.name), "accelerator disabled");
        var legacy = (mindustry.world.blocks.campaign.Accelerator.AcceleratorBuild)accelerator.newBuilding();
        check(!legacy.shouldConsume() && !legacy.canLaunch() && !legacy.acceptItem(null, Items.copper), "inert existing accelerator");
        check(tech.nodes.containsKey(Blocks.advancedLaunchPad.name), "freight must remain researchable");
        System.out.println("Interplanetary accelerator disabled, including previously unlocked saves");
        var factory = (mindustry.world.blocks.units.UnitFactory.UnitFactoryBuild)Blocks.groundFactory.newBuilding();
        factory.team = a;
        factory.currentPlan = 0;
        check(!factory.shouldConsume(), "locked unit plan");
        check(!tech.permits(a, Blocks.router) && !tech.permits(b, Blocks.router), "router locked");
        check(!tech.pay(d, b, key, "router"), "prerequisite denied");
        var node = tech.nodes.get("conveyor");
        System.out.println("Conveyor cost " + Arrays.toString(node.requirements));
        check(!Technology.knows(d, "blue", Blocks.conveyor), "locked conveyor");
        int cost = node.requirements[0].amount;
        core.items.set(Items.copper, cost - 1);
        check(tech.pay(d, a, key, "conveyor") && !Technology.knows(d, "amber", Blocks.conveyor), "partial");
        core.items.add(Items.copper, 10);
        check(tech.pay(d, a, key, "conveyor") && core.items.get(Items.copper) == 9, "full payment");
        tech.refresh(d, key, null);
        check(tech.permits(a, Blocks.conveyor) && !tech.permits(b, Blocks.conveyor), "team isolation");
        check(!tech.pay(d, a, key, "conveyor"), "no repeat cost");
        System.out.println("Research locks, partial payments and isolation passed");
        check(!freight.route(a, "serpulo-81") && !freight.route(a, key), "bad route blocked");
        var padTile = world.tile(x, y+10);
        padTile.setBlock(Blocks.launchPad, a);
        LaunchPadBuild pad = (LaunchPadBuild)padTile.build;
        pad.items.add(Items.copper, 100);
        pad.launchCounter = 9999;
        pad.updateTile();
        check(pad.items.total() == 100, "unrouted pad must retain cargo");
        check(freight.route(a, dest), "owned destination");
        Thread.sleep(550);
        pad.updateTile();
        check(pad.items.empty() && freight.pending(), "launch");
        freight.beforeSave();
        var snapshot = new Fi(dir.resolve("source.msav").toFile());
        SaveIO.save(snapshot);
        freight.publish();
        SaveIO.load(snapshot);
        freight.publish();
        var receiver = new Freight(db, dest);
        SectorTemplate.load(dest);
        var stock = a.core().items;
        stock.set(Items.copper, a.core().storageCapacity - 19);
        receiver.receive(db.read());
        check(stock.get(Items.copper) == a.core().storageCapacity, "capacity");
        stock.set(Items.copper, 0);
        receiver.receive(db.read());
        check(stock.get(Items.copper) == 81, "retained overflow");
        SaveIO.save(snapshot);
        SaveIO.load(snapshot);
        receiver.receive(db.read());
        check(a.core().items.get(Items.copper) == 81, "exactly once after reload");
        System.out.println("Offline delivery, overflow, source and destination reload passed");

        SectorTemplate.load("serpulo-81");
        Territory.prepare(d, "serpulo-81", null);
        check(b.core() != null && a.core() == null, "blue starter");
        b.core().tile.remove();
        check(Territory.sync(d, "serpulo-81") && d.out("blue") && d.owned("blue").isEmpty(), "home lost");
        System.out.println("Starting team assignment and elimination passed");
    }

    private static void testLoadouts() throws Exception {
        String source = "serpulo-81", dest = "serpulo-152";
        var target = Planets.serpulo.sectors.get(152);
        for (var planet : List.of(Planets.serpulo, Planets.erekir)) {
            var basic = planet == Planets.serpulo ? Loadouts.basicShard : Loadouts.basicBastion;
            for (var sector : planet.sectors) {
                var plan = new Deployment.Plan(basic, Deployment.cargo(sector));
                check(Deployment.decode(plan.encode()).valid(sector, basic.findCore().size, planetpvp.Research::initial),
                    "vanilla default " + sector.id + "/" + planet.name);
            }
        }
        check(Deployment.allowed(Loadouts.basicNucleus, target, 5, c -> true), "vanilla nucleus");
        check(!Deployment.allowed(Loadouts.basicFoundation, target, 3, c -> true), "source size cap");
        var d = new Campaign.Data();
        d.register("blue", List.of(source));
        Team team = Team.blue;
        SectorTemplate.load(source);
        Territory.prepare(d, source, null);
        var stock = team.core().items;
        stock.set(Items.copper, 1300);
        stock.set(Items.lead, 1000);
        var cargo = new ItemSeq();
        cargo.set(Items.copper, 23);
        var tile = new Stile(Blocks.conveyor, 3, 1, null, (byte)2);
        var tiles = arc.struct.Seq.with(new Stile(Blocks.coreShard, 1, 1, null, (byte)0), tile);
        var plan = new Deployment.Plan(new Schematic(tiles, new arc.struct.StringMap(), 4, 3), cargo);
        check(!Flights.reserve(d, team, source, dest, "a", plan.encode()).isEmpty(), "locked building");
        d.p.setProperty("tech.blue.conveyor", "1");
        tile.x = 2;
        check(!Flights.reserve(d, team, source, dest, "a", plan.encode()).isEmpty(), "overlapping core");
        tile.x = 3;
        cargo.set(Items.copper, Integer.MAX_VALUE);
        check(!Flights.reserve(d, team, source, dest, "a", plan.encode()).isEmpty(), "over capacity");
        check(!Flights.reserve(d, team, source, dest, "a", "bad").isEmpty(), "invalid payload");
        check(stock.get(Items.copper) == 1300 && stock.get(Items.lead) == 1000, "invalid requests free");
        cargo.set(Items.copper, 23);
        check(Flights.reserve(d, team, source, dest, "a", plan.encode()).isEmpty(), "custom launch");
        check(stock.get(Items.copper) == 276 && stock.get(Items.lead) == 200, "custom costs");
        SectorTemplate.load(dest);
        Territory.prepare(d, dest, null);
        var initial = state.rules.defaultTeam.core();
        int x = initial.tileX(), y = initial.tileY();
        check(Flights.arrive(d, "blue", dest, true, "a") == null, "custom first landing");
        check(team.core().items.get(Items.copper) == 23 && team.core().items.get(Items.lead) == 0, "manual cargo");
        var conveyor = world.build(x + 2, y);
        check(conveyor != null && conveyor.block == Blocks.conveyor && conveyor.rotation == 2 && conveyor.team == team,
            "custom rotation and ownership");
        check(!d.p.containsKey("plan.flight.blue." + dest), "paid plan consumed");
        team.core().items.clear();
        check(Flights.arrive(d, "blue", dest, true, "a") == null && team.core().items.empty(), "no repeated cargo");
        System.out.println("Vanilla loadouts, validation, manual cargo and first landing passed");

        String defended = "serpulo-86";
        d.register("amber", List.of(defended));
        for (var stack : plan.cost()) team.core().items.add(stack.item, stack.amount);
        check(Flights.reserve(d, team, dest, defended, "a", plan.encode()).isEmpty(), "invasion reserve");
        SectorTemplate.load(defended);
        Territory.prepare(d, defended, null);
        var sites = SectorTemplate.positions(state.rules.tags.get(SectorTemplate.LANDINGS));
        for (var site : sites) {
            world.tile(site.x() + 2, site.y()).setBlock(Blocks.copperWall, Team.derelict);
            world.tile(site.x() - 3, site.y()).setBlock(Blocks.copperWall, Team.sharded);
        }
        check(Territory.selectSite(team, Loadouts.basicShard) != null && Territory.selectSite(team, plan.schematic()) == null,
            "only the extra building is obstructed");
        check(Flights.arrive(d, "blue", defended, true, "a") != null && !d.owns("blue", defended), "unsafe landing blocked");
        for (var site : sites) {
            check(world.tile(site.x() + 2, site.y()).team() == Team.derelict &&
                world.tile(site.x() - 3, site.y()).team() == Team.sharded, "no premature clearing");
        }
        for (var stack : plan.cost())
            check(Integer.toString(stack.amount).equals(d.p.getProperty("cargo.blue." + dest + "." + stack.item.name)), "full refund");
        check(!d.p.containsKey("plan.flight.blue." + defended) && !d.p.containsKey("flight.blue." + defended), "closed flight");
        System.out.println("Obstructed blueprint preserves defenders and refunds buildings plus cargo");
    }

    private static void testSaveDeletion(Path root) throws Exception {
        var config = Files.writeString(root.resolve("host.properties"), "amber.code=sample-demo\namber.maps=serpulo-15\n");
        var host = Files.createFile(root.resolve("host.lock"));
        var campaign = Files.createFile(root.resolve("campaign.lock"));
        var progress = Files.writeString(root.resolve("campaign.properties"), "id.amber=1\n");
        var sector = Files.createDirectories(root.resolve("sectors/serpulo-15"));
        var worker = Files.createFile(sector.resolve("sector.lock"));
        var world = Files.writeString(sector.resolve("world.msav"), "map");
        var legacy = Files.writeString(Files.createDirectories(root.resolve("teams/amber")).resolve("research.txt"), "conveyor");
        var snapshot = MatchSave.inspect(root);
        check(snapshot != null && snapshot.sectors() == 1, "save detection");
        for (Path lock : List.of(host, campaign, worker)) {
            try (var ch = java.nio.channels.FileChannel.open(lock, StandardOpenOption.WRITE); var held = ch.lock()) {
                try {
                    snapshot.delete();
                    throw new AssertionError("Deleted a busy save");
                } catch (MatchSave.Busy expected) {
                    check(Files.exists(progress) && Files.exists(world), "locked files preserved");
                }
            }
        }
        Files.writeString(world, "newer map");
        try {
            snapshot.delete();
            throw new AssertionError("Deleted a changed save");
        } catch (MatchSave.Changed expected) {
            check(Files.exists(world) && Files.exists(progress), "changed save preserved");
        }
        MatchSave.inspect(root).delete();
        check(MatchSave.inspect(root) == null && Files.exists(config) && Files.notExists(legacy), "fresh match after reset");
        System.out.println("Host, campaign and sector locks, stale confirmation and save reset passed");
    }
}
