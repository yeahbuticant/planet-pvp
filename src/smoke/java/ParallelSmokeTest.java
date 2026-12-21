import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

public final class ParallelSmokeTest {
    public static void main(String[] args) throws Exception {
        boolean opposing = Boolean.getBoolean("opposing");
        Path root = Files.createTempDirectory(Path.of(args[0]), "parallel-");
        String jar = args[1], game = args[2];
        int port = Integer.getInteger("testPort", 16780);
        // Always hold the old sector ports. Optionally force TCP-only fallback.
        List<Closeable> reserved = new ArrayList<>();
        try {
            for (int i = port; i <= Math.min(65535, port + 3); i++) {
                var endpoint = new InetSocketAddress("127.0.0.1", i);
                if (i != port || Boolean.getBoolean("tcpOnly")) reserved.add(new DatagramSocket(endpoint));
                if (i != port) reserved.add(new ServerSocket(i, 1, endpoint.getAddress()));
            }
            test(root, jar, game, port, opposing);
        } finally {
            for (var socket : reserved) socket.close();
        }
    }

    private static void test(Path root, String jar, String game, int port, boolean opposing) throws Exception {
        boolean four = Boolean.getBoolean("four");
        var names = four ? List.of("Alice", "Bob", "Cara", "Dan") : List.of("Alice", "Bob");
        if (four) opposing = false;
        if (opposing) Files.createFile(root.resolve("opposing"));
        Files.writeString(root.resolve("port"), Integer.toString(port));
        Files.writeString(root.resolve("host.properties"), """
            port=%d
            capacity=3
            amber.code=test-amber
            amber.maps=serpulo-15,serpulo-86
            blue.code=test-blue
            blue.maps=serpulo-81
            """.formatted(port));
        if (four) {
            Files.createFile(root.resolve("four"));
            Files.writeString(root.resolve("host.properties"), """
                green.code=test-green
                green.maps=serpulo-25
                purple.code=test-purple
                purple.maps=serpulo-195
                """, StandardOpenOption.APPEND);
        }
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<Process> clients = new ArrayList<>();
        System.out.println("Test log directory: " + root);
        if (opposing || four) {
            var fixture = start(root, "fixture", java, "-cp", System.getProperty("fixtureClasspath"),
                "planetpvp.host.CampaignTest", root.toString(), four ? "four" : "fixture");
            if (!fixture.waitFor(20, TimeUnit.SECONDS) || fixture.exitValue() != 0) throw new AssertionError("Source save");
        }
        var oldWorld = root.resolve("sectors/serpulo-81/world.msav");
        byte[] beforeIndex = opposing ? Files.readAllBytes(oldWorld) : null;
        Process host = start(root, "host", java, "-Dfile.encoding=UTF-8", "-Dppvp.loopback=true", "-cp", jar + File.pathSeparator + game,
            "planetpvp.host.PlanetHost", root.toString());
        try {
            long deadline = System.currentTimeMillis() + 80000;
            while (!Files.readString(root.resolve("host.log")).contains("Admin:")) {
                if (!host.isAlive() || System.currentTimeMillis() > deadline) throw new AssertionError("Host start");
                Thread.sleep(100);
            }
            reject(port, "test-amber", "serpulo-81");
            reject(port, "test-blue", "+serpulo-86");
            reject(port, "invalid", "");
            if (Files.exists(root.resolve("sectors/serpulo-86/worker.log")) || Files.exists(root.resolve("sectors/serpulo-81/worker.log")))
                throw new AssertionError("Empty lobby started a sector worker");
            if (opposing) {
                var index = new Properties();
                try (var reader = Files.newBufferedReader(root.resolve("campaign.properties"))) { index.load(reader); }
                if (!Arrays.equals(beforeIndex, Files.readAllBytes(oldWorld)) ||
                    !"copper=1250,lead=850".equals(index.getProperty("stock.blue.serpulo-81")) ||
                    index.containsKey("live.serpulo-81")) throw new AssertionError("Legacy inventory migration");
            }
            for (String name : names) {
                Path profile = Files.createDirectories(root.resolve(name).resolve("mods"));
                Files.copy(Path.of(jar), profile.resolve("planet-pvp.jar"));
                clients.add(start(root, name, java, "-Xmx1024m", "-Dnodiscord=true", "-Dfile.encoding=UTF-8",
                    "-Dmindustry.data.dir=" + profile.getParent(), "-cp", System.getProperty("java.class.path"),
                    "SectorClientTest", name, root.toString()));
            }
            boolean inspected = false;
            while (clients.stream().anyMatch(Process::isAlive)) {
                if (System.currentTimeMillis() > deadline || !host.isAlive()
                    || clients.stream().anyMatch(c -> !c.isAlive() && c.exitValue() != 0)) throw new AssertionError("Client failed");
                if (!inspected && Files.exists(root.resolve("met"))) {
                    host.outputWriter().write("status\nplayers\nsave\n");
                    host.outputWriter().flush();
                    inspected = true;
                }
                Thread.sleep(300);
            }
            for (var client : clients) if (client.exitValue() != 0) throw new AssertionError("Client exit");
            if (!four && !Files.exists(root.resolve("revisited"))) throw new AssertionError("No return trip");
            String log = Files.readString(root.resolve("host.log"));
            if (opposing && !Files.readString(root.resolve("campaign.properties")).contains("base.blue.serpulo-86="))
                throw new AssertionError("Missing contested ownership");
            if (!names.stream().allMatch(n -> log.contains(" " + n)) || !log.contains("players=" + names.size()))
                throw new AssertionError("Administrator player list");
            if (Boolean.getBoolean("tcpOnly") ? !log.contains("UDP disabled")
                : !log.matches("(?s).*UDP active=" + names.size() + " rx=[1-9][0-9]* tx=[1-9][0-9]*.*"))
                throw new AssertionError("Unexpected UDP status or missing game datagrams");
            for (int i = 0; i < 100; i++) {
                if (Files.readAllLines(root.resolve("host.log")).stream().filter(s -> s.startsWith("Unloaded ") && s.endsWith("exit=0")).count() == (four ? 1 : opposing ? 2 : 3)) {
                    var data = new Properties();
                    try (var reader = Files.newBufferedReader(root.resolve("campaign.properties"))) { data.load(reader); }
                    if (data.stringPropertyNames().stream().anyMatch(k -> k.startsWith("order.") || k.startsWith("live.")))
                        throw new AssertionError("Outstanding research or stuck map");
                    if (four) {
                        System.out.println("Four clients in one sector, hidden old markers and research isolation passed");
                        return;
                    }
                    if (!opposing && (!"copper=100".equals(data.getProperty("stock.amber.serpulo-15")) ||
                        !"copper=95".equals(data.getProperty("stock.amber.serpulo-86"))))
                        throw new AssertionError("Cross-sector payment after unload");
                    System.out.println(opposing ? "Opposing clients, research and landing passed" :
                        "Parallel sectors, admission, switching, idle unload and restore passed");
                    return;
                }
                Thread.sleep(100);
            }
            throw new AssertionError("Idle unload timed out");
        } finally {
            for (var client : clients) if (client.isAlive()) client.destroy();
            if (host.isAlive()) {
                host.outputWriter().write("stop\n");
                host.outputWriter().flush();
                if (!host.waitFor(15, TimeUnit.SECONDS)) host.destroy();
            }
            System.out.println(Files.readString(root.resolve("host.log")));
        }
    }

    private static Process start(Path root, String name, String... command) throws IOException {
        return new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true)
            .redirectOutput(root.resolve(name + ".log").toFile()).start();
    }

    private static void reject(int port, String code, String sector) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            var out = new DataOutputStream(socket.getOutputStream());
            out.writeInt(0x50565004);
            out.writeUTF(code);
            out.writeUTF(sector);
            out.writeUTF("AAAAAAAAAAA=");
            out.writeUTF("");
            if (new DataInputStream(socket.getInputStream()).readUTF().isEmpty()) throw new AssertionError("Unauthorized");
        }
    }
}
