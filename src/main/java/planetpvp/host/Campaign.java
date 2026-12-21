package planetpvp.host;

import mindustry.graphics.g3d.PlanetGrid;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;

import static java.nio.charset.StandardCharsets.UTF_8;

/** One transaction at a time across the lobby and every independent sector JVM. */
final class Campaign {
    private final Path root;
    private static final Set<String> presets = new TreeSet<>();
    private static final PlanetGrid serpulo = PlanetGrid.create(3);

    static {
        try (var reader = new BufferedReader(new InputStreamReader(
                Campaign.class.getResourceAsStream("/ppvp/sectors.tsv"), UTF_8))) {
            reader.readLine();
            for (String line; (line = reader.readLine()) != null;) {
                var fields = line.split("\t");
                // Community maps and hidden submissions use numbered-sector launch rules.
                if (!fields[1].startsWith("sector-") && !Set.of("-", "fallenVessel", "geothermalStronghold", "cruxscape")
                    .contains(fields[1])) presets.add(fields[0]);
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    Campaign(Path root) { this.root = root; }

    synchronized <T> T transact(Function<Data, T> action) {
        try (var file = FileChannel.open(root.resolve("campaign.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = file.lock()) {
            var data = new Data();
            var path = root.resolve("campaign.properties");
            if (Files.exists(path)) try (var in = Files.newBufferedReader(path)) { data.p.load(in); }
            var before = data.p.clone();
            T result = action.apply(data);
            if (!before.equals(data.p)) {
                var tmp = root.resolve("campaign.tmp");
                try (var out = Files.newBufferedWriter(tmp)) { data.p.store(out, "Planet PvP"); }
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
            return result;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    Data read() { return transact(d -> d); }

    static final class Data {
        final Properties p = new Properties();

        void register(String name, List<String> maps) {
            long count = p.stringPropertyNames().stream().filter(k -> k.startsWith("id.")).count();
            if (count > FactionSetup.LIMIT || count == FactionSetup.LIMIT && !p.containsKey("id." + name))
                throw new IllegalArgumentException("此存档最多允许四个阵营");
            if (p.containsKey("id." + name)) return;
            int id = switch (name) {
                case "amber" -> 1;
                case "blue" -> 5;
                case "green" -> 4;
                case "purple" -> 3;
                default -> 7;
            };
            if (p.containsKey("team." + id)) id = 7;
            while (p.containsKey("team." + id)) id++;
            p.setProperty("id." + name, "" + id);
            p.setProperty("team." + id, name);
            p.setProperty("home." + name, maps.get(0));
            for (String map : maps) {
                if (!owners(map).isEmpty()) throw new IllegalArgumentException("Occupied starter " + map);
                size(name, map, 3);
            }
        }

        int id(String team) { return Integer.parseInt(p.getProperty("id." + team)); }
        String name(int id) { return p.getProperty("team." + id); }
        String home(String team) { return p.getProperty("home." + team); }
        boolean out(String team) { return p.containsKey("out." + team); }
        boolean owns(String team, String map) { return !out(team) && p.containsKey("base." + team + "." + map); }
        void size(String team, String map, int size) { p.setProperty("base." + team + "." + map, "" + size); }

        void stopWorker(String map) {
            p.remove("live." + map);
            p.stringPropertyNames().stream().filter(k -> k.startsWith("order.") && k.split("\\.")[2].equals(map))
                .forEach(p::remove);
        }

        Set<String> owners(String key) {
            Set<String> names = new TreeSet<>();
            for (Object field : p.keySet()) {
                String k = (String)field;
                if (k.startsWith("base.") && k.endsWith("." + key))
                    names.add(k.substring(5, k.length() - key.length() - 1));
            }
            return names;
        }

        void lost(String team, String key) {
            if (key.equals(home(team))) p.setProperty("out." + team, "true");
            String route = "route." + team + ".";
            for (String map : owned(team)) if (out(team) || map.equals(key)) {
                String bucket = team + "." + map;
                p.remove("stock." + bucket);
                p.remove("rates." + bucket);
                p.remove("capacity." + bucket);
                p.stringPropertyNames().stream().filter(k -> k.startsWith("order." + bucket + ".")).forEach(p::remove);
            }
            p.stringPropertyNames().stream().filter(k -> k.equals("base." + team + "." + key)
                || k.startsWith(route) && (k.equals(route + key) || key.equals(p.getProperty(k)) || out(team))
                || out(team) && k.startsWith("base." + team + ".")).forEach(p::remove);
        }

        Set<String> owned(String name) {
            var result = new TreeSet<String>();
            String prefix = "base." + name + ".";
            for (String k : p.stringPropertyNames()) if (k.startsWith(prefix)) result.add(k.substring(prefix.length()));
            return result;
        }

        // Vanilla presets count as captured for campaign gates, never as an actual PvP base.
        Set<String> frontier(String name) { return frontier(name, ""); }

        Set<String> frontier(String name, String from) {
            Set<String> result = new TreeSet<>();
            if (out(name)) return result;
            var owned = owned(name);
            for (String source : owned) {
                if ((!from.isEmpty() && !from.equals(source)) || owners(source).size() > 1) continue;
                String planet = source.split("-")[0] + "-";
                for (String preset : presets) if (preset.startsWith(planet)) result.add(preset);
                if (planet.equals("serpulo-")) {
                    for (var tile : serpulo.tiles[Integer.parseInt(source.substring(8))].tiles)
                        result.add(planet + tile.id);
                }
            }
            result.removeAll(owned);
            return result;
        }

        boolean allowed(String team, String key, boolean landing) {
            return !out(team) && (owns(team, key) || landing && frontier(team).contains(key));
        }

        boolean validRoute(String team, String source, String dest) {
            return !source.equals(dest) && owns(team, source) && owns(team, dest)
                && source.split("-")[0].equals(dest.split("-")[0]);
        }
    }
}
