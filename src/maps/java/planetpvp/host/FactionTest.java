package planetpvp.host;

import mindustry.game.MapObjectives.ShapeMarker;
import mindustry.game.Team;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static mindustry.Vars.*;
import static planetpvp.host.CampaignTest.check;

public final class FactionTest extends HeadlessEngine {
    public static void main(String[] args) {
        try {
            new FactionTest().test(Files.createTempDirectory(Path.of(args[0]), "factions-"));
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    private void test(Path root) throws Exception {
        initialize(root.resolve("config"));
        var data = new Campaign.Data();
        var names = List.of("amber", "blue", "green", "purple");
        var invites = new HashSet<String>();
        var maps = new HashSet<String>();
        for (int n = 2; n <= 4; n++) {
            var setup = new FactionSetup(root, data, n == 2 ? 0 : n);
            setup.commit();
            for (String name : names.subList(0, n)) {
                if (data.p.containsKey("id." + name)) continue;
                var bases = List.of(setup.settings.getProperty(name + ".maps").split(","));
                check(bases.size() == 3 && bases.stream().allMatch(maps::add), "unique starters");
                check(invites.add(setup.settings.getProperty(name + ".code")), "unique invite");
                data.register(name, bases);
            }
            if (n == 2) data.size("amber", "serpulo-25", 3);
        }
        check(!data.home("green").equals("serpulo-25"), "occupied expansion sector");
        check(new HashSet<>(names.stream().map(data::id).toList()).size() == 4, "team ids");
        try {
            new FactionSetup(root, data, 5);
            throw new AssertionError("Configured five factions");
        } catch (IOException expected) {}
        try {
            data.register("fifth", List.of("serpulo-213"));
            throw new AssertionError("Fifth name registered");
        } catch (IllegalArgumentException expected) {}
        String key = "serpulo-86";
        SectorTemplate.load(key);
        Territory.prepare(data, key, null);
        for (String name : names) {
            check(Territory.enter(data, name, key, true) == null, "landing " + name);
            check(Team.get(data.id(name)).core() != null, "missing core " + name);
        }
        check(data.owners(key).size() == 4 && !Territory.sync(data, key), "four cores coexist");
        for (int i = 0; i < 4; i++) {
            var marker = new ShapeMarker();
            marker.minimap = 1;
            state.markers.add(SectorTemplate.MARKER + i, marker);
        }
        state.markers.add(42, new ShapeMarker());
        SectorTemplate.hideLandings();
        check(state.markers.size() == 1 && state.markers.has(42) && state.markers.mapMarkers.isEmpty(),
            "preserve unrelated markers");
        System.out.println("Two to four factions, occupied starter, four-way landing, fifth rejected and legacy markers passed");

        int count = 0;
        for (var row : Files.readAllLines(Path.of("src/main/resources/ppvp/sectors.tsv")).subList(1, 365)) {
            var fields = row.split("\t");
            queue.run();
            SectorTemplate.load(fields[0]);
            check(state.rules.tags.get(SectorTemplate.LANDINGS).equals(String.join(";", Arrays.copyOfRange(fields, 7, 11))),
                "changed landing data " + fields[0]);
            for (int id = 0; id < 4; id++)
                check(!state.markers.has(SectorTemplate.MARKER + id), "visible marker " + fields[0]);
            count++;
        }
        System.out.println("Loaded " + count + " unmarked templates with original coordinates");
    }
}
