package planetpvp.host;

import planetpvp.net.Lobby;
import java.io.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Expand a host configuration only when requested. Existing invites and holdings are retained. */
final class FactionSetup {
    static final int LIMIT = 4;
    private static final List<String> names = List.of("amber", "blue", "green", "purple");
    private static final List<List<String>> starters = List.of(
        List.of("serpulo-15", "serpulo-86", "erekir-10"),
        List.of("serpulo-81", "serpulo-18", "erekir-88"),
        List.of("serpulo-25", "serpulo-130", "erekir-14"),
        List.of("serpulo-195", "serpulo-83", "erekir-19")
    );
    final Properties settings = new Properties();
    private final Path config;
    private final String original;
    private final StringBuilder extra = new StringBuilder();

    FactionSetup(Path root, Campaign.Data data, int requested) throws IOException {
        config = root.resolve("host.properties");
        boolean fresh = Files.notExists(config);
        original = fresh ? "" : Files.readString(config, UTF_8);
        if (fresh) extra.append("port=").append(Lobby.PORT).append("\ncapacity=8\n");
        settings.load(new StringReader(original));
        Set<String> taken = new HashSet<>();
        int count = 0;
        for (String field : settings.stringPropertyNames()) if (field.endsWith(".maps")) {
            count++;
            for (String key : settings.getProperty(field).split(",")) taken.add(key.trim());
        }
        if (requested == 0) requested = fresh ? 2 : count;
        if (requested > LIMIT || count > LIMIT) throw new IOException("每局最多允许四个阵营");
        if (requested < count) throw new IOException("已有 " + count + " 个阵营，请沿用配置或增加阵营");
        if (requested > count) {
            if (!original.isEmpty() && !original.endsWith("\n")) extra.append('\n');
            var random = new SecureRandom();
            for (int slot = count; slot < requested; slot++) {
                String name = names.get(slot);
                if (settings.containsKey(name + ".maps")) {
                    name = names.stream().filter(n -> !settings.containsKey(n + ".maps")).findFirst().orElseThrow();
                }
                var maps = new StringJoiner(",");
                for (String preferred : starters.get(slot)) {
                    String map = available(root, data, taken, preferred);
                    taken.add(map);
                    maps.add(map);
                }
                byte[] bytes = new byte[8];
                random.nextBytes(bytes);
                String code = HexFormat.of().formatHex(bytes);
                settings.setProperty(name + ".maps", maps.toString());
                extra.append(name).append(".code=").append(code).append('\n');
                extra.append(name).append(".maps=").append(maps).append('\n');
            }
        }
        settings.load(new StringReader(extra.toString()));
    }

    private static String available(Path root, Campaign.Data data, Set<String> taken, String preferred) throws IOException {
        String planet = preferred.substring(0, preferred.indexOf('-') + 1);
        int total = planet.equals("serpulo-") ? 272 : 92;
        int start = Integer.parseInt(preferred.substring(planet.length()));
        for (int i = 0; i < total; i++) {
            String key = planet + ((start + i) % total);
            if (taken.contains(key) || !data.owners(key).isEmpty() || Files.exists(root.resolve("sectors").resolve(key))) continue;
            if (SectorTemplate.class.getResource(SectorTemplate.resource(key)) != null) return key;
        }
        throw new IOException("没有足够的空闲起始区块，请在 host.properties 中指定阵营起点");
    }

    void commit() throws IOException {
        if (extra.isEmpty()) return;
        var tmp = Files.createTempFile(config.getParent(), "host-", ".tmp");
        try {
            Files.writeString(tmp, original + extra, UTF_8);
            Files.move(tmp, config, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
