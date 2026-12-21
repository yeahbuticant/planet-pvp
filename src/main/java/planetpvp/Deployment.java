package planetpvp;

import arc.math.geom.Point2;
import arc.struct.*;
import arc.util.io.*;
import mindustry.content.Blocks;
import mindustry.ctype.UnlockableContent;
import mindustry.game.Schematic;
import mindustry.game.Schematic.Stile;
import mindustry.io.TypeIO;
import mindustry.type.*;
import mindustry.world.Block;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.power.LightBlock;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.meta.BuildVisibility;
import java.io.*;
import java.util.*;
import java.util.function.Predicate;
import static mindustry.Vars.*;

/** The source and destination workers share a paid, immutable-on-the-wire launch plan. */
public final class Deployment {
    public static final String REQUEST = "ppvp-launch";
    public static final int MAX_PAYLOAD = 20000;
    private static final int MAX_SIDE = 5 + 2 * maxLoadoutSchematicPad;

    public record Plan(Schematic schematic, ItemSeq cargo) {
        public ItemStack[] cost() {
            var items = schematic.requirements();
            items.add(cargo);
            return items.toArray();
        }

        public boolean valid(Sector target, int size, Predicate<UnlockableContent> knows) {
            if (!allowed(schematic, target, size, knows)) return false;
            if (!target.allowLaunchLoadout()) {
                var fixed = Deployment.cargo(target);
                return fixed.has(cargo) && cargo.has(fixed);
            }
            int cap = (int)(target.planet.launchCapacityMultiplier * schematic.findCore().itemCapacity);
            for (var stack : cargo)
                if (stack.amount < 0 || stack.amount > cap || !stack.item.isOnPlanet(target.planet)) return false;
            return true;
        }

        // A bounded tile stream avoids importing compressed schematic files on the server.
        public String encode() {
            var bytes = new ByteArrayOutputStream();
            var w = new Writes(new DataOutputStream(bytes));
            w.b(schematic.width);
            w.b(schematic.height);
            w.s(schematic.tiles.size);
            for (var tile : schematic.tiles) {
                w.s(tile.block.id);
                w.b(tile.x);
                w.b(tile.y);
                w.b(tile.rotation);
                TypeIO.writeObject(w, tile.config);
            }
            for (var stack : cargo) {
                w.s(stack.item.id);
                w.i(stack.amount);
            }
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        }
    }

    public static Plan decode(String text) {
        if (text.length() > MAX_PAYLOAD) throw new IllegalArgumentException();
        var bytes = new ByteArrayInputStream(Base64.getDecoder().decode(text));
        var r = new Reads(new DataInputStream(bytes));
        int width = r.ub(), height = r.ub(), count = r.us();
        if (width > MAX_SIDE || height > MAX_SIDE || count < 1 || count > width * height)
            throw new IllegalArgumentException();
        var tiles = new Seq<Stile>();
        for (int i = 0; i < count; i++) {
            Block block = content.blocks().get(r.us());
            int x = r.ub(), y = r.ub();
            byte rotation = r.b();
            tiles.add(new Stile(block, x, y, TypeIO.readObjectSafe(r), rotation));
        }
        ItemSeq cargo = new ItemSeq();
        while (bytes.available() > 0) {
            Item item = content.items().get(r.us());
            int amount = r.i();
            if (amount <= 0 || cargo.get(item) != 0) throw new IllegalArgumentException();
            cargo.set(item, amount);
        }
        return new Plan(new Schematic(tiles, new StringMap(), width, height), cargo);
    }

    public static boolean allowed(Schematic s, Sector target, int size, Predicate<UnlockableContent> knows) {
        if (s.width > MAX_SIDE || s.height > MAX_SIDE || s.tiles.count(t -> t.block instanceof CoreBlock) != 1) return false;
        CoreBlock core = s.findCore();
        if (!target.allowLaunchSchematics() && (s.tiles.size != 1 || core != target.planet.defaultCore)) return false;
        int max = core.size + 2 * maxLoadoutSchematicPad;
        if (core.size > size || s.width > max || s.height > max || s.width < core.size || s.height < core.size) return false;
        var cells = new HashSet<Integer>();
        int left = max, bottom = max, right = 0, top = 0;
        for (var t : s.tiles) {
            var b = t.block;
            if (b == Blocks.interplanetaryAccelerator || !knows.test(b) || b.requirements.length == 0 ||
                b.buildVisibility == BuildVisibility.sandboxOnly || b.privileged ||
                !b.supportsEnv(target.planet.defaultEnv) || !b.isOnPlanet(target.planet) ||
                t.x < 0 || t.x >= s.width || t.y < 0 || t.y >= s.height || t.rotation < 0 || t.rotation > 3 ||
                !validConfig(t, s, knows)) return false;
            int x = t.x - (b.size - 1) / 2, y = t.y - (b.size - 1) / 2;
            left = Math.min(left, x);
            bottom = Math.min(bottom, y);
            right = Math.max(right, x + b.size);
            top = Math.max(top, y + b.size);
            if (right - left > s.width || top - bottom > s.height) return false;
            for (int i = 0; i < b.size; i++) for (int j = 0; j < b.size; j++)
                if (!cells.add(Point2.pack(x + i, y + j))) return false;
        }
        return true;
    }

    private static boolean validConfig(Stile t, Schematic s, Predicate<UnlockableContent> knows) {
        Object value = t.config;
        if (value == null) return true;
        if (value instanceof UnlockableContent c)
            return knows.test(c) && (t.block.configurations.containsKey(c.getContentType().contentClass) ||
                t.block.configurations.containsKey(UnlockableContent.class));
        if (!t.block.configurations.containsKey(value.getClass())) return false;
        if (value instanceof Point2 p) return linked(t, p, s);
        if (value instanceof Point2[] points) {
            for (var p : points) if (!linked(t, p, s)) return false;
            return true;
        }
        // Integer power/bridge/processor links are absolute world positions, never schematic offsets.
        if (value instanceof Integer n) {
            if (t.block instanceof UnitFactory factory)
                return n == -1 || n >= 0 && n < factory.plans.size && knows.test(factory.plans.get(n).unit);
            return t.block instanceof LightBlock;
        }
        return value instanceof Boolean || value instanceof String || value instanceof byte[];
    }

    private static boolean linked(Stile from, Point2 p, Schematic s) {
        return s.tiles.contains(t -> t.x == from.x + p.x && t.y == from.y + p.y && t != from);
    }

    /** Copied bridges and power nodes can retain offsets to buildings outside the selection. */
    public static Schematic localLinks(Schematic s) {
        if (!s.tiles.contains(t -> t.block instanceof CoreBlock) ||
            !s.tiles.contains(t -> t.config instanceof Point2 || t.config instanceof Point2[])) return s;
        var tiles = new Seq<Stile>();
        for (var tile : s.tiles) {
            Object value = tile.config;
            if (value instanceof Point2 p && !linked(tile, p, s)) value = null;
            if (value instanceof Point2[] links)
                value = Arrays.stream(links).filter(p -> linked(tile, p, s)).toArray(Point2[]::new);
            tiles.add(new Stile(tile.block, tile.x, tile.y, value, tile.rotation));
        }
        var copy = new Schematic(tiles, s.tags, s.width, s.height);
        copy.file = s.file;
        return copy;
    }

    public static ItemSeq cargo(Sector sector) {
        var items = new ItemSeq();
        if (!sector.allowLaunchLoadout() && sector.preset != null) {
            for (var stack : sector.preset.generator.map.rules().loadout)
                if (stack.item.isOnPlanet(sector.planet)) items.add(stack);
        }
        return items;
    }

    public static ItemStack[] cost(Sector sector) {
        return basic(sector).cost();
    }

    public static Plan basic(Sector sector) {
        var core = sector.planet.defaultCore;
        var tiles = Seq.with(new Stile(core, 0, 0, null, (byte)0));
        return new Plan(new Schematic(tiles, new StringMap(), core.size, core.size), cargo(sector));
    }
}
