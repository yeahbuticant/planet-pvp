package planetpvp.host;

import arc.files.Fi;
import mindustry.io.SaveIO;
import planetpvp.net.Lobby;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

import static mindustry.Vars.state;

/** Read pre-0.6 saves once in a separate, non-playing JVM. Never rewrite a legacy world. */
public final class StockIndex extends HeadlessEngine {
    static void prepare(Path root, Campaign campaign) throws IOException {
        var data = campaign.read();
        var maps = new TreeSet<String>();
        for (String field : data.p.stringPropertyNames()) {
            if (!field.startsWith("base.") || data.p.containsKey("stock." + field.substring(5))) continue;
            String map = field.split("\\.")[2];
            if (!map.matches("(serpulo|erekir)-[0-9]{1,3}")) continue;
            Path dir = root.resolve("sectors").resolve(map);
            if (Files.isRegularFile(dir.resolve("world.msav")) || Files.isRegularFile(dir.resolve("world.msav-backup.msav")))
                maps.add(map);
        }
        if (maps.isEmpty()) return;
        System.out.println("Reading inventories from " + maps.size() + " saved sectors...");
        var args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", System.getProperty("java.class.path"),
            StockIndex.class.getName(), root.toString()));
        args.addAll(maps);
        var process = new ProcessBuilder(args).redirectOutput(ProcessBuilder.Redirect.INHERIT)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            if (process.waitFor() != 0) throw new IOException("Could not read sector inventories");
        } catch (InterruptedException e) {
            process.destroy();
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    public static void main(String[] args) {
        try {
            Path root = Path.of(args[0]);
            var campaign = new Campaign(root);
            var engine = new StockIndex();
            engine.initialize(root.resolve("inventory-config"));
            arc.Core.settings.put("stock-index", 1);
            arc.Core.settings.forceSave();
            for (int i = 1; i < args.length; i++) {
                String map = args[i];
                var dir = root.resolve("sectors").resolve(map);
                try (var file = FileChannel.open(dir.resolve("sector.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     var lock = file.tryLock()) {
                    if (lock == null) throw new IOException("Sector already running: " + map);
                    SaveIO.load(new Fi(dir.resolve("world.msav").toFile()));
                    Territory.prepare(campaign.read(), map, state.rules.tags.remove(Lobby.TEAM));
                    campaign.transact(d -> {
                        for (String name : d.owners(map)) {
                            if (!d.p.containsKey("stock." + name + "." + map)) {
                                Freight.indexReceipts(d, name, map);
                                SectorEconomy.publish(d, name, map);
                            }
                        }
                        return null;
                    });
                } catch (SaveIO.SaveException bad) {
                    System.err.println("Unable to index " + map + ": " + bad.getMessage());
                }
            }
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
