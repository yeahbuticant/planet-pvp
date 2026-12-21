package planetpvp.host;

import planetpvp.net.Lobby;
import planetpvp.net.GameLink;
import planetpvp.net.UdpTransport;

import java.io.*;
import java.net.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Dedicated supervisor. This JVM never creates a player or runs a game world. */
public final class PlanetHost implements AutoCloseable {
    private static final String HELP = "codes | status | players | kick <sector> <id> | save | close <sector> | stop";
    private record Faction(String name, String code, List<String> sectors) {}
    private final List<Faction> factions = new ArrayList<>();
    private final Map<String, SectorProcess> running = new HashMap<>();
    private final Set<GameLink> links = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor requests = new ThreadPoolExecutor(0, 24, 30, TimeUnit.SECONDS,
        new SynchronousQueue<>());
    private final Path root;
    private final ServerSocket lobby;
    private UdpTransport udp;
    private final int capacity;
    private final Campaign campaign;
    private boolean stopping;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length == 0 ? "planet-data" : args[0]).toAbsolutePath().normalize();
        Files.createDirectories(root);
        try (var file = FileChannel.open(root.resolve("host.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = file.tryLock()) {
            if (lock == null) throw new IOException("This host directory is already in use.");
            int requested = args.length > 1 ? Integer.parseInt(args[1]) : 0;
            try (PlanetHost host = new PlanetHost(root, requested)) {
                Runtime.getRuntime().addShutdownHook(new Thread(host::close));
                host.run();
            }
        }
    }

    private PlanetHost(Path root, int requested) throws IOException {
        this.root = root;
        campaign = new Campaign(root);
        var match = campaign.read();
        var setup = new FactionSetup(root, match, requested);
        Properties p = setup.settings;
        int port = Integer.parseInt(p.getProperty("port"));
        capacity = Integer.parseInt(p.getProperty("capacity"));
        if (capacity < 1 || capacity > 64 || port < 1024 || port > 65535)
            throw new IOException("Invalid port or capacity");
        Set<String> owned = new HashSet<>(), codes = new HashSet<>();
        for (String key : p.stringPropertyNames()) {
            if (!key.endsWith(".maps")) continue;
            String team = key.substring(0, key.length() - 5);
            String code = p.getProperty(team + ".code", "");
            if (!team.matches("[a-zA-Z0-9_-]{1,32}") || !code.matches("[a-zA-Z0-9_-]{8,64}") || !codes.add(code))
                throw new IOException("Invalid faction or duplicate invite: " + team);
            var maps = Arrays.stream(p.getProperty(key).split(",")).map(String::trim).toList();
            if (maps.isEmpty()) throw new IOException("Empty faction: " + team);
            for (String map : maps) {
                if (!map.matches("(serpulo|erekir)-(0|[1-9][0-9]{0,2})") || !owned.add(map)
                    || PlanetHost.class.getResource(SectorTemplate.resource(map)) == null)
                    throw new IOException("Invalid or duplicate sector: " + map);
            }
            factions.add(new Faction(team, code, maps));
        }
        if (factions.isEmpty()) throw new IOException("No factions defined.");
        factions.sort(Comparator.comparing(Faction::name));
        for (Faction f : factions) match.register(f.name, f.sectors);
        lobby = new ServerSocket(port, 50, Boolean.getBoolean("ppvp.loopback") ? InetAddress.getLoopbackAddress() : null);
        try {
            setup.commit();
            campaign.transact(data -> {
                for (Faction f : factions) data.register(f.name, f.sectors);
                data.p.stringPropertyNames().stream().filter(k -> k.startsWith("live.") || k.startsWith("order."))
                    .forEach(data.p::remove);
                return null;
            });
            StockIndex.prepare(root, campaign);
        } catch (IOException | RuntimeException e) {
            lobby.close();
            throw e;
        }
    }

    private void run() throws IOException {
        try {
            udp = UdpTransport.listen((InetSocketAddress)lobby.getLocalSocketAddress());
        } catch (SocketException e) {
            System.err.println("UDP unavailable, using TCP only: " + e.getMessage());
        }
        System.out.println("Planet PvP | " + (udp == null ? "TCP " : "TCP+UDP ") + lobby.getLocalPort() + " | " + root);
        System.out.println("Admin: " + HELP);
        codes();
        Thread listener = new Thread(() -> {
            while (!lobby.isClosed()) {
                try {
                    Socket socket = lobby.accept();
                    try { requests.execute(() -> serve(socket)); }
                    catch (RejectedExecutionException full) { socket.close(); }
                } catch (IOException e) {
                    if (!lobby.isClosed()) System.err.println(e);
                }
            }
        }, "planet-lobby");
        listener.setDaemon(true);
        listener.start();
        BufferedReader console = new BufferedReader(new InputStreamReader(System.in, UTF_8));
        for (String command; (command = console.readLine()) != null;) {
            command = command.trim();
            if (command.equals("stop")) return;
            synchronized (this) {
                if (command.equals("codes")) codes();
                else if (command.equals("status")) {
                    System.out.println("Active sectors: " + running.size() + " | TCP " + lobby.getLocalPort());
                    running.values().forEach(s -> System.out.println(s.key + " players=" + s.players));
                    System.out.println(udp == null ? "UDP disabled" : udp.status());
                } else if (command.equals("players")) running.values().forEach(s -> s.send("players"));
                else if (command.matches("kick [a-z]+-[0-9]+ [0-9]{1,9}")) {
                    String[] args = command.split(" ");
                    var sector = running.get(args[1]);
                    if (sector != null) sector.send("kick " + args[2]);
                } else if (command.equals("save")) running.values().forEach(s -> s.send("save"));
                else if (command.startsWith("close ")) {
                    var sector = running.get(command.substring(6));
                    if (sector != null) sector.stop();
                } else System.out.println(HELP);
            }
        }
    }

    private void codes() {
        var data = campaign.read();
        factions.forEach(f -> System.out.println(f.name + " " + f.code + " " + data.owned(f.name)));
    }

    private void serve(Socket socket) {
        Socket game = null;
        boolean transferred = false;
        try {
            socket.setSoTimeout(5000);
            var in = new DataInputStream(socket.getInputStream());
            var out = new DataOutputStream(socket.getOutputStream());
            int protocol = in.readInt();
            if (protocol != Lobby.MAGIC && protocol != Lobby.TCP_ONLY) return;
            String code = in.readUTF(), sector = in.readUTF(), uuid = in.readUTF(), from = in.readUTF();
            Faction team = factions.stream().filter(f -> f.code.equals(code)).findFirst().orElse(null);
            boolean landing = sector.startsWith("+");
            if (landing) sector = sector.substring(1);
            var data = campaign.read();
            if (team != null && data.out(team.name)) {
                out.writeUTF("起始区块核心已全部失守，阵营已出局");
                return;
            }
            if (team == null || !sector.isEmpty() && !data.allowed(team.name, sector, landing)) {
                out.writeUTF("邀请码无效或区块不属于该阵营");
                return;
            }
            if (landing && !Flights.valid(data, team.name, sector, uuid)) {
                out.writeUTF("核心发射许可无效或已过期");
                return;
            }
            if (!sector.isEmpty()) {
                if (!uuid.matches("[A-Za-z0-9+/]{11}=")) {
                    out.writeUTF("无效的玩家 ID");
                    return;
                }
                try {
                    SectorProcess process = obtain(sector);
                    game = process.admit(uuid, team.name, landing);
                } catch (Exception e) {
                    System.err.println("Unable to open " + sector + ": " + e);
                    out.writeUTF("区块启动失败、正在关闭或主机已满，请稍后重试");
                    return;
                }
            }
            out.writeUTF("");
            out.writeUTF(team.name);
            var owned = data.owned(team.name);
            Set<String> frontier = from.isEmpty() ? Set.of() : data.frontier(team.name, from);
            out.writeUTF(String.join(",", owned));
            out.writeUTF(String.join(",", frontier));
            out.writeUTF(java.util.stream.Stream.concat(owned.stream(), frontier.stream())
                .filter(k -> data.owners(k).stream().anyMatch(t -> !t.equals(team.name)))
                .collect(Collectors.joining(",")));
            out.writeUTF(data.home(team.name));
            out.writeBoolean(game != null);
            out.flush();
            if (game != null) {
                startLink(socket, game, protocol == Lobby.MAGIC ? out : null);
                transferred = true;
            }
        } catch (IOException e) {
            if (!lobby.isClosed()) System.err.println("Lobby: " + e);
        } finally {
            if (!transferred) {
                try { socket.close(); } catch (IOException ignored) {}
                if (game != null) try { game.close(); } catch (IOException ignored) {}
            }
        }
    }

    // Long-lived sessions must not occupy the short lobby request pool.
    private synchronized void startLink(Socket socket, Socket game, DataOutputStream reply) throws IOException {
        if (stopping) throw new IOException("Stopping");
        var link = GameLink.host(socket, game);
        try {
            if (reply != null) {
                link.offerUdp(udp, reply);
                reply.flush();
            }
        } catch (IOException e) {
            link.close();
            throw e;
        }
        links.add(link);
        Thread thread = new Thread(() -> {
            try { link.run(); }
            finally { links.remove(link); }
        }, "planet-link-host");
        thread.setDaemon(true);
        thread.start();
    }

    private synchronized SectorProcess obtain(String sector) throws IOException {
        if (stopping) throw new IOException("Stopping");
        if (running.containsKey(sector)) return running.get(sector);
        if (running.size() >= capacity) throw new IOException("Sector limit reached");
        var process = new SectorProcess(root, sector);
        running.put(sector, process);
        process.process.onExit().thenAccept(p -> {
            synchronized (this) {
                if (!stopping && running.remove(sector, process) && p.exitValue() != 0)
                    campaign.transact(d -> { d.stopWorker(sector); return null; });
            }
            System.out.println("Unloaded " + sector + ", exit=" + p.exitValue());
        });
        return process;
    }

    @Override
    public synchronized void close() {
        if (stopping) return;
        stopping = true;
        try { lobby.close(); } catch (IOException ignored) {}
        requests.shutdownNow();
        links.forEach(GameLink::close);
        if (udp != null) udp.close();
        running.values().forEach(SectorProcess::stop);
        for (var sector : running.values()) {
            try {
                if (!sector.process.waitFor(30, TimeUnit.SECONDS)) System.err.println("Still saving: " + sector.key);
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }
}
