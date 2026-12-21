package planetpvp.host;

import arc.struct.Seq;
import mindustry.io.SaveIO;

import java.io.*;
import java.util.zip.InflaterInputStream;

import static mindustry.Vars.*;

/** Baked worlds have four empty core footprints in north, east, south, west order. */
public final class SectorTemplate {
    public static final String LANDINGS = "ppvp-landings";
    public static final String SOURCE = "ppvp-source";
    public static final int MARKER = 713000;
    public static final String[] SIDES = {"N", "E", "S", "W"};

    public record Site(int x, int y) {
        public String toString() { return x + "," + y; }
    }

    public static Site[] positions(String text) {
        String[] fields = text.split(";");
        if (fields.length != 4) throw new IllegalArgumentException("Expected four landing sites");
        Site[] sites = new Site[4];
        for (int i = 0; i < sites.length; i++) {
            String[] xy = fields[i].split(",");
            sites[i] = new Site(Integer.parseInt(xy[0]), Integer.parseInt(xy[1]));
        }
        return sites;
    }

    public static String resource(String key) { return "/ppvp/sectors/" + key + ".msav"; }

    // Old worlds stored four visible diamonds alongside their private landing coordinates.
    static void hideLandings() {
        if (!state.rules.tags.containsKey(LANDINGS)) return;
        for (int i = 0; i < SIDES.length; i++) state.markers.remove(MARKER + i);
    }

    static void load(String key) throws IOException {
        try (InputStream data = SectorTemplate.class.getResourceAsStream(resource(key))) {
            if (data == null) throw new IOException("Missing packaged sector " + key);
            SaveIO.load(new InflaterInputStream(data), world.context);
        }
        if (!key.equals(state.rules.tags.get(SOURCE))) throw new IOException("Wrong sector template: " + key);
        positions(state.rules.tags.get(LANDINGS));
    }

    static void suppressWaves() {
        state.rules.waves = false;
        state.rules.waveSending = false;
        state.rules.wavesSpawnAtCores = false;
        state.rules.attackMode = false;
        state.rules.canGameOver = false;
        state.rules.disableWorldProcessors = true;
        // SaveIO.readRules restores the vanilla list when loading an empty list.
        state.rules.spawns = new Seq<>();
    }
}
