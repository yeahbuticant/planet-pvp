package mindustry.net;

import arc.util.Threads;
import mindustry.Vars;
import planetpvp.net.GameLink;

import java.io.IOException;
import java.net.*;
import java.nio.channels.ClosedSelectorException;

/** Worker JVM only. ArcNetProvider's server is package-private and its default bind is wildcard. */
public final class LocalSectorProvider extends ArcNetProvider {
    private int port;

    public int localPort() { return port; }

    @Override public void hostServer(int ignored) throws IOException {
        connections.clear();
        for (int attempt = 0; ; attempt++) {
            try (var probe = new ServerSocket()) {
                probe.bind(GameLink.local(0));
                port = probe.getLocalPort();
            }
            var endpoint = GameLink.local(port);
            // Arc skips its separate LAN discovery socket when the ports coincide.
            server.setMulticast(Vars.multicastGroup, port);
            try {
                server.bind(endpoint, endpoint);
                break;
            } catch (BindException busy) {
                if (attempt >= 9) throw busy;
            }
        }
        serverThread = new Thread(() -> {
            try {
                server.run();
            } catch (ClosedSelectorException ignoredClose) {
                // Normal shutdown.
            } catch (Throwable failure) {
                Threads.throwAppException(failure);
            }
        }, "Sector Net Server");
        serverThread.setDaemon(true);
        serverThread.start();
    }
}
