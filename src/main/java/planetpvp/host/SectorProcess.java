package planetpvp.host;

import java.io.*;
import java.net.*;
import planetpvp.net.GameLink;
import java.nio.file.*;
import java.util.concurrent.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The pipe carries control messages only. The game log stays in the sector folder. */
final class SectorProcess {
    final String key;
    final Process process;
    volatile int players;
    private final PrintWriter commands;
    private final CompletableFuture<Integer> ready = new CompletableFuture<>();
    private final BlockingQueue<String> replies = new LinkedBlockingQueue<>();
    private volatile boolean closing;

    SectorProcess(Path root, String key) throws IOException {
        this.key = key;
        Path folder = Files.createDirectories(root.resolve("sectors").resolve(key));
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        process = new ProcessBuilder(java, "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp",
            System.getProperty("java.class.path"), SectorWorker.class.getName(),
            folder.toString())
            .redirectError(ProcessBuilder.Redirect.appendTo(folder.resolve("worker.log").toFile())).start();
        commands = new PrintWriter(process.getOutputStream(), true, UTF_8);
        Thread monitor = new Thread(this::read, "monitor-" + key);
        monitor.setDaemon(true);
        monitor.start();
    }

    private void read() {
        try (var reader = process.inputReader(UTF_8)) {
            for (String line; (line = reader.readLine()) != null;) {
                if (line.startsWith("ready ")) ready.complete(Integer.parseInt(line.substring(6)));
                else if (line.equals("allowed")) replies.offer(line);
                else {
                    if (line.startsWith("players ")) players = Integer.parseInt(line.substring(8));
                    System.out.println("[" + key + "] " + line);
                }
            }
        } catch (IOException e) {
            System.err.println(key + ": " + e);
        } finally {
            closing = true;
            ready.completeExceptionally(new IOException("Worker failed, see " + key + "/worker.log"));
            replies.offer("closed");
        }
    }

    Socket admit(String uuid, String faction, boolean landing) throws Exception {
        int port;
        try {
            port = ready.get(35, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            stop();
            throw timeout;
        }
        Socket game = new Socket();
        try {
            // Arc counts distinct UUIDs per address. Keep players behind one relay independent.
            int id = uuid.hashCode();
            byte[] alias = {127, (byte)(id >>> 16), (byte)(id >>> 8), (byte)id};
            game.bind(new InetSocketAddress(InetAddress.getByAddress(alias), 0));
            game.connect(GameLink.local(port), 3000);
            synchronized (this) {
                if (closing || !process.isAlive()) throw new IOException("Closing");
                String endpoint = game.getLocalAddress().getHostAddress() + ":" + game.getLocalPort();
                send("allow " + endpoint + " " + uuid + " " + faction + " " + landing);
                if (!"allowed".equals(replies.poll(4, TimeUnit.SECONDS))) {
                    stop();
                    throw new IOException("No admission confirmation");
                }
            }
            return game;
        } catch (Exception e) {
            game.close();
            throw e;
        }
    }

    void send(String command) {
        commands.println(command);
    }

    void stop() {
        closing = true;
        send("stop");
    }
}
