package planetpvp.net;

import java.io.*;
import java.net.*;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** A loopback relay that can interrupt UDP without touching the live TCP session. */
public final class TransportTest {
    private static volatile boolean blocked = true;
    private static volatile int gamePackets;

    public static void main(String[] args) throws Exception {
        var local = GameLink.local(0).getAddress();
        try (ServerSocket entrance = new ServerSocket(0, 1, local);
             DatagramSocket relay = new DatagramSocket(entrance.getLocalSocketAddress());
             ServerSocket sector = new ServerSocket(0, 1, local);
             DatagramSocket worker = new DatagramSocket(sector.getLocalSocketAddress());
             Socket outside = new Socket(local, entrance.getLocalPort());
             Socket accepted = entrance.accept();
             Socket internal = new Socket(local, sector.getLocalPort());
             Socket game = sector.accept();
             UdpTransport hub = UdpTransport.listen(GameLink.local(0));
             GameLink host = GameLink.host(accepted, internal)) {
            GameLink.daemon("test-relay", () -> relay(relay, hub.address()));
            host.offerUdp(hub, new DataOutputStream(accepted.getOutputStream()));
            GameLink.daemon("test-host", host::run);
            try (GameLink client = GameLink.client(outside, new DataInputStream(outside.getInputStream()));
                 Socket player = new Socket(local, client.localPort());
                 DatagramSocket desktop = new DatagramSocket(GameLink.local(0))) {
                desktop.connect(GameLink.local(client.localPort()));
                desktop.setSoTimeout(2000);
                worker.setSoTimeout(2000);
                game.setSoTimeout(2000);
                exchange(desktop, worker, 800, false);
                blocked = false;
                await(() -> hub.status().contains("active=1"));
                exchange(desktop, worker, 800, true);
                exchange(desktop, worker, 1800, false);
                blocked = true;
                await(() -> hub.status().contains("active=0"));
                Thread.sleep(200);
                exchange(desktop, worker, 800, false);
                player.getOutputStream().write(42);
                if (game.getInputStream().read() != 42) throw new AssertionError("TCP interrupted");
                blocked = false;
                await(() -> hub.status().contains("active=1"));
                exchange(desktop, worker, 800, true);
                if (!hub.status().equals("UDP active=1 rx=2 tx=2")) throw new AssertionError(hub.status());
            }
            await(() -> hub.status().contains("active=0"));
            System.out.println("UDP relay, oversized packets, outage, TCP fallback, recovery and cleanup passed");
        }
    }

    private static void relay(DatagramSocket socket, SocketAddress backend) {
        SocketAddress client = null;
        byte[] data = new byte[2048];
        try {
            while (!socket.isClosed()) {
                var packet = new DatagramPacket(data, data.length);
                socket.receive(packet);
                if (blocked) continue;
                if (packet.getLength() > 500) gamePackets++;
                if (packet.getSocketAddress().equals(backend)) packet.setSocketAddress(client);
                else {
                    client = packet.getSocketAddress();
                    packet.setSocketAddress(backend);
                }
                socket.send(packet);
            }
        } catch (IOException e) {
            if (!socket.isClosed()) throw new UncheckedIOException(e);
        }
    }

    private static void exchange(DatagramSocket desktop, DatagramSocket worker, int size, boolean direct) throws Exception {
        int start = gamePackets;
        byte[] payload = new byte[size];
        Arrays.fill(payload, (byte)42);
        desktop.send(new DatagramPacket(payload, size));
        var packet = new DatagramPacket(new byte[size + 1], size + 1);
        worker.receive(packet);
        if (packet.getLength() != size) throw new AssertionError("Uplink length");
        worker.send(packet);
        var echo = new DatagramPacket(new byte[size + 1], size + 1);
        desktop.receive(echo);
        if (echo.getLength() != size || !Arrays.equals(payload, Arrays.copyOf(echo.getData(), size)))
            throw new AssertionError("Round trip");
        if (gamePackets - start != (direct ? 2 : 0)) throw new AssertionError("Unexpected transport");
    }

    private static void await(BooleanSupplier condition) throws Exception {
        for (int i = 0; i < 120; i++) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50);
        }
        throw new AssertionError("Route transition timed out");
    }
}
