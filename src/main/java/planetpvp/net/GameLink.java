package planetpvp.net;

import java.io.*;
import java.net.*;

/** Carries one ArcNet session over TCP and, when reachable, UDP on the same public port. */
public final class GameLink implements AutoCloseable {
    private static final int MAX_DATAGRAM = 65507;
    private final Socket remote;
    private final ServerSocket listener;
    private final DatagramSocket udp;
    private volatile Socket tcp;
    private final DataOutputStream out;
    private UdpTransport.Session realtime;

    public static InetSocketAddress local(int port) {
        return new InetSocketAddress("127.0.0.1", port);
    }

    private GameLink(Socket remote, ServerSocket listener, Socket tcp, DatagramSocket udp) throws IOException {
        this.remote = remote;
        this.listener = listener;
        this.tcp = tcp;
        this.udp = udp;
        remote.setTcpNoDelay(true);
        remote.setSoTimeout(45000);
        out = new DataOutputStream(new BufferedOutputStream(remote.getOutputStream()));
    }

    /** Arc's desktop client needs TCP and UDP on the same local port. Accept one client only. */
    static GameLink client(Socket remote, DataInputStream in) throws IOException {
        for (int attempt = 0; ; attempt++) {
            ServerSocket listener = new ServerSocket();
            DatagramSocket udp = new DatagramSocket(null);
            try {
                listener.bind(local(0), 1);
                listener.setSoTimeout(10000);
                udp.bind(local(listener.getLocalPort()));
                var link = new GameLink(remote, listener, null, udp);
                link.realtime = UdpTransport.join(link, remote.getRemoteSocketAddress(), in);
                daemon("client", link::run);
                return link;
            } catch (IOException e) {
                udp.close();
                listener.close();
                if (!(e instanceof BindException) || attempt >= 9) throw e;
            }
        }
    }

    public int localPort() {
        return listener.getLocalPort();
    }

    public static GameLink host(Socket remote, Socket game) throws IOException {
        DatagramSocket udp = new DatagramSocket(new InetSocketAddress(game.getLocalAddress(), 0));
        try {
            udp.connect(game.getRemoteSocketAddress());
            return new GameLink(remote, null, game, udp);
        } catch (IOException e) {
            udp.close();
            throw e;
        }
    }

    public void offerUdp(UdpTransport transport, DataOutputStream reply) throws IOException {
        reply.writeBoolean(transport != null);
        if (transport != null) realtime = transport.offer(this, reply);
    }

    static void daemon(String name, Runnable task) {
        Thread thread = new Thread(task, "planet-link-" + name);
        thread.setDaemon(true);
        thread.start();
    }

    /** Positive lengths are segments of the TCP stream. Negative lengths preserve UDP boundaries. */
    private synchronized void send(byte[] bytes, int count, boolean datagram) throws IOException {
        out.writeInt(datagram ? ~count : count);
        out.write(bytes, 0, count);
        out.flush();
    }

    private void readTcp() {
        try {
            var input = tcp.getInputStream();
            byte[] bytes = new byte[16384];
            for (int n; (n = input.read(bytes)) != -1;) send(bytes, n, false);
        } catch (IOException ignored) {
            // Either peer can leave the sector.
        } finally {
            close();
        }
    }

    private void readUdp() {
        try {
            byte[] bytes = new byte[MAX_DATAGRAM];
            var packet = new DatagramPacket(bytes, bytes.length);
            while (!udp.isClosed()) {
                packet.setLength(bytes.length);
                udp.receive(packet);
                // Arc registers the client's UDP endpoint before the server sends any datagrams.
                if (!udp.isConnected()) udp.connect(packet.getSocketAddress());
                if (realtime == null || !realtime.send(bytes, packet.getLength())) {
                    send(bytes, packet.getLength(), true);
                }
            }
        } catch (IOException ignored) {
            // Closing TCP also interrupts the local datagram reader.
        } finally {
            close();
        }
    }

    boolean deliver(byte[] bytes, int offset, int length) {
        SocketAddress target = udp.getRemoteSocketAddress();
        if (target == null || udp.isClosed()) return false;
        try {
            udp.send(new DatagramPacket(bytes, offset, length, target));
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    public void run() {
        try {
            if (listener != null) {
                tcp = listener.accept();
                listener.close();
            }
            tcp.setTcpNoDelay(true);
            var output = tcp.getOutputStream();
            var in = new DataInputStream(new BufferedInputStream(remote.getInputStream()));
            daemon("tcp", this::readTcp);
            daemon("udp", this::readUdp);
            byte[] bytes = new byte[MAX_DATAGRAM];
            while (!remote.isClosed()) {
                int header = in.readInt();
                int length = header < 0 ? ~header : header;
                if (header == 0 || length > bytes.length) break;
                in.readFully(bytes, 0, length);
                if (header > 0) output.write(bytes, 0, length);
                else deliver(bytes, 0, length);
            }
        } catch (IOException ignored) {
            // EOF, timeout or a local disconnect ends this session only.
        } finally {
            close();
        }
    }

    @Override public void close() {
        if (realtime != null) realtime.close();
        try { remote.close(); } catch (IOException ignored) {}
        if (listener != null) try { listener.close(); } catch (IOException ignored) {}
        if (tcp != null) try { tcp.close(); } catch (IOException ignored) {}
        udp.close();
    }
}
