package planetpvp.host;

import arc.Events;
import arc.files.Fi;
import arc.math.Mathf;
import mindustry.content.Blocks;
import mindustry.content.Planets;
import mindustry.core.Version;
import mindustry.game.EventType.RulesLoadEvent;
import mindustry.game.Team;
import mindustry.io.SaveIO;
import mindustry.type.Sector;
import mindustry.world.Tile;
import planetpvp.host.SectorTemplate.Site;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static mindustry.Vars.*;

/** Offline sharded map export. Each shard has its own Mindustry JVM and throwaway settings. */
public final class PlanetBaker extends HeadlessEngine {
    public static void main(String[] args) throws Exception {
        Path work = Files.createDirectories(Path.of(args[0]));
        int count = Integer.parseInt(args[2]);
        if (args.length == 3) {
            if (count < 1 || count > 16) throw new IllegalArgumentException("Use 1..16 bakers");
            List<Process> workers = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                workers.add(new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Xmx1500m", "-XX:ActiveProcessorCount=3", "-Dfile.encoding=UTF-8", "-cp", System.getProperty("java.class.path"),
                    PlanetBaker.class.getName(), args[0], args[1], args[2], String.valueOf(i))
                    .redirectErrorStream(true).redirectOutput(work.resolve(i + ".log").toFile()).start());
            }
            boolean failed = false;
            for (Process process : workers) failed |= process.waitFor() != 0;
            if (failed) throw new IOException("Sector preparation failed. See " + work);
            Path output = Path.of(args[1]);
            Files.createDirectories(output.resolve("sectors"));
            TreeMap<String, String> rows = new TreeMap<>();
            for (int i = 0; i < count; i++) {
                for (String row : Files.readAllLines(work.resolve(i + ".tsv"))) {
                    String key = row.split("\t")[0];
                    if (rows.put(key, row) != null) throw new IOException("Duplicate " + key);
                }
            }
            if (rows.size() != 364) throw new IOException("Incomplete planet export: " + rows.size());
            for (String key : rows.keySet()) {
                Files.copy(work.resolve(key + ".msav"), output.resolve("sectors/" + key + ".msav"), REPLACE_EXISTING);
            }
            Files.writeString(output.resolve("sectors.tsv"),
                "sector\tpreset\twidth\theight\tredRemoved\tpurpleRemoved\tspawnsRemoved\tnorth\teast\tsouth\twest\tfilled\n"
                + String.join("\n", rows.values()) + "\n");
            System.out.println("Verified and exported " + rows.size() + " sectors to " + output);
        } else {
            try {
                new PlanetBaker().bake(work, Integer.parseInt(args[3]), count);
                System.exit(0);
            } catch (Throwable t) {
                t.printStackTrace();
                System.exit(1);
            }
        }
    }

    private void bake(Path work, int shard, int count) throws IOException {
        initialize(work.resolve("config-" + shard));
        System.out.println(Version.buildString());
        int index = 0, failures = 0;
        try (PrintWriter report = new PrintWriter(Files.newBufferedWriter(work.resolve(shard + ".tsv")))) {
            for (var planet : List.of(Planets.serpulo, Planets.erekir)) {
                for (Sector sector : planet.sectors) {
                    if (index++ % count != shard) continue;
                    String key = planet.name + "-" + sector.id;
                    try {
                        String row = export(sector, key, new Fi(work.resolve(key + ".msav").toFile()));
                        System.out.println(row);
                        report.println(row);
                        report.flush();
                    } catch (Throwable t) {
                        System.err.println("FAILED " + key);
                        t.printStackTrace();
                        failures++;
                    }
                }
            }
        }
        if (failures != 0) throw new IOException(failures + " invalid sectors");
    }

    private String export(Sector sector, String key, Fi file) {
        queue.run();
        logic.reset();
        Mathf.rand.setSeed(key.hashCode());
        world.loadSector(sector);
        Events.fire(new RulesLoadEvent(state.rules));
        logic.play();
        int red = 0, purple = 0, spawns = 0;
        Map<Integer,String> preserved = new HashMap<>();
        for (Tile t : world.tiles) {
            if (t.build == null || !t.isCenter()) continue;
            if (t.team() == Team.crux) red++;
            else if (t.team() == Team.malis) purple++;
            else {
                preserved.put(t.pos(), t.team().id + ":" + t.block().name);
                continue;
            }
            t.remove();
        }
        for (Tile t : world.tiles) {
            if (t.overlay() == Blocks.spawn) {
                t.clearOverlay();
                spawns++;
            }
        }
        SectorTemplate.suppressWaves();
        // Campaign processors normally expand the starting viewport during missions.
        // With scripts disabled, all four outer approaches must be accessible from the start.
        state.rules.limitMapArea = false;
        state.rules.tags.put(SectorTemplate.SOURCE, key);
        var sites = new ArrayList<Site>();
        int filled = 0;
        for (int side = 0; side < 4; side++) {
            Site point = select(side, sites);
            sites.add(point);
            if (state.markers.has(SectorTemplate.MARKER + side)) throw new IllegalStateException("Marker collision");
            for (int x = point.x() - 3; x <= point.x() + 3; x++) {
                for (int y = point.y() - 3; y <= point.y() + 3; y++) {
                    Tile t = world.tile(x,y);
                    if (t.block() != Blocks.air) t.remove();
                    if (t.floor().isLiquid || !t.floor().placeableOn) {
                        t.setFloor((sector.planet == Planets.erekir ? Blocks.rhyolite : Blocks.stone).asFloor());
                        filled++;
                    }
                }
            }
        }
        String text = sites.stream().map(Site::toString).collect(Collectors.joining(";"));
        state.rules.tags.put(SectorTemplate.LANDINGS, text);
        state.rules.sector = null;
        state.rules.planet = sector.planet;
        SaveIO.write(file);
        SaveIO.load(file);
        verify(sector, preserved);
        return String.join("\t", key, sector.preset == null ? "-" : sector.preset.name,
            "" + world.width(), "" + world.height(), "" + red, "" + purple, "" + spawns, text.replace(';', '\t'), "" + filled);
    }

    // Reject the dark polygon outside a generated sector.
    private Site select(int side, List<Site> chosen) {
        int w = world.width(), h = world.height();
        Site best = null;
        double score = Double.MAX_VALUE;
        for (int y = 7; y < h - 7; y += 2) {
            for (int x = 7; x < w - 7; x += 2) {
                double u = (x + .5) / w * 2 - 1, v = (y + .5) / h * 2 - 1;
                double outward = switch (side) { case 0 -> v; case 1 -> u; case 2 -> -v; default -> -u; };
                double tangent = Math.abs(side % 2 == 0 ? u : v);
                if (outward < .60 || tangent > outward - .1) continue;
                double cost = Math.abs(outward - .8) * 100 + tangent * 40;
                if (cost >= score || !clearOfCores(x, y, chosen)) continue;
                cost += footprintCost(x, y, score - cost);
                if (cost < score) {
                    score = cost;
                    best = new Site(x, y);
                }
            }
        }
        if (best == null) throw new IllegalStateException("No dry peripheral site: " + SectorTemplate.SIDES[side]);
        return best;
    }

    private boolean clearOfCores(int x, int y, List<Site> chosen) {
        for (var core : state.rules.defaultTeam.cores()) {
            if (Mathf.within(x, y, core.tile.x, core.tile.y, 18)) return false;
        }
        for (Site site : chosen) if (Mathf.within(x, y, site.x(), site.y(), 18)) return false;
        return true;
    }

    private double footprintCost(int cx, int cy, double limit) {
        double cost = 0;
        for (int x = cx - 3; x <= cx + 3; x++) {
            for (int y = cy - 3; y <= cy + 3; y++) {
                Tile t = world.tile(x, y);
                if (t == null || t.build != null || t.block().synthetic() || t.floor().allowCorePlacement
                    || !world.isInMapArea(x,y) || outsideBorder(t))
                    return Double.POSITIVE_INFINITY;
                // Keep all dry sites preferable to reclaiming even one tile of liquid.
                if (t.floor().isLiquid || !t.floor().placeableOn) cost += 1000;
                if (t.block() != Blocks.air) cost += t.solid() ? 7 : 1;
                if (t.overlay().itemDrop != null || t.floor().itemDrop != null) cost += 2;
                if (cost >= limit) return Double.POSITIVE_INFINITY;
            }
        }
        return cost;
    }

    private boolean outsideBorder(Tile t) {
        // Ignore the depth of a rock wall which will be cleared, but respect planetary darkness.
        byte original = t.data;
        try {
            if (t.isDarkened()) t.data = 0;
            return world.getDarkness(t.x, t.y) >= 3;
        } finally {
            t.data = original;
        }
    }

    private void verify(Sector sector, Map<Integer,String> preserved) {
        if (spawner.countSpawns() != 0 || state.rules.waves || state.rules.wavesSpawnAtCores
            || state.rules.defaultTeam.core() == null) throw new IllegalStateException("Invalid rules or core");
        for (Tile t : world.tiles) {
            if (t.overlay() == Blocks.spawn || t.team() == Team.crux || t.team() == Team.malis)
                throw new IllegalStateException("Enemy left at " + t);
        }
        preserved.forEach((pos, expected) -> {
            var tile = world.tile(pos);
            if (!expected.equals(tile.team().id + ":" + tile.block().name))
                throw new IllegalStateException("Unexpected change: " + expected + " at " + tile);
        });
        int side = 0;
        for (Site site : SectorTemplate.positions(state.rules.tags.get(SectorTemplate.LANDINGS))) {
            if (state.markers.has(SectorTemplate.MARKER + side++)) throw new IllegalStateException("Visible landing marker");
            for (int dx = -3; dx <= 3; dx++) for (int dy = -3; dy <= 3; dy++) {
                Tile t = world.tile(site.x() + dx, site.y() + dy);
                if (t.block() != Blocks.air || t.floor().isLiquid || t.floor().allowCorePlacement
                    || !world.isInMapArea(t.x, t.y) || world.getDarkness(t.x,t.y) >= 3)
                    throw new IllegalStateException("Obstructed peripheral site " + site);
            }
            // Exercise the same direct placement used by campaign launches on the reloaded copy only.
            var tile = world.tile(site.x(), site.y());
            tile.setBlock(sector.planet.defaultCore, state.rules.defaultTeam);
            if (tile.build == null || tile.block() != sector.planet.defaultCore || !tile.isCenter())
                throw new IllegalStateException("Landing failed at " + site);
        }
    }
}
