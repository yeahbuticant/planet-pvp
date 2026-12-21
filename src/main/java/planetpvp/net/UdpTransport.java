package planetpvp.net;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.TimeUnit;

/** One public socket per host. Routes live exactly as long as their authenticated TCP links. */
public final class UdpTransport implements AutoCloseable {
    private static final int LIMIT = 1200, HEADER = 17, TAG = 32;
    private static final byte PING = 1, PONG = 2, CONFIRM = 3, DATA = 4;
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
    private static final SecureRandom random = new SecureRandom();

    private final DatagramSocket socket;
    private final boolean server;
    private final ConcurrentHashMap<Long, Session> sessions = new ConcurrentHashMap<>();
    private final LongAdder received = new LongAdder(), sent = new LongAdder();

    private UdpTransport(DatagramSocket socket, boolean server) {
        this.socket = socket;
        this.server = server;
    }

    public static UdpTransport listen(InetSocketAddress address) throws SocketException {
        var hub = new UdpTransport(new DatagramSocket(address), true);
        GameLink.daemon("udp-host", hub::receive);
        return hub;
    }

    public String status() {
        long active = sessions.values().stream().filter(Session::active).count();
        return "UDP active=" + active + " rx=" + received.sum() + " tx=" + sent.sum();
    }

    SocketAddress address() { return socket.getLocalSocketAddress(); }

    Session offer(GameLink link, DataOutputStream out) throws IOException {
        byte[] key = new byte[32];
        random.nextBytes(key);
        Session session;
        do {
            session = new Session(random.nextLong(), key, link, null);
        } while (sessions.putIfAbsent(session.id, session) != null);
        try {
            out.writeLong(session.id);
            out.write(key);
            return session;
        } catch (IOException e) {
            session.close();
            throw e;
        }
    }

    static Session join(GameLink link, SocketAddress host, DataInputStream in) throws IOException {
        if (!in.readBoolean()) return null;
        long id = in.readLong();
        byte[] key = new byte[32];
        in.readFully(key);
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.connect(host);
            socket.setSoTimeout(500);
            var client = new UdpTransport(socket, false);
            var session = client.new Session(id, key, link, host);
            client.sessions.put(id, session);
            GameLink.daemon("udp-client", client::receive);
            return session;
        } catch (IOException e) {
            if (socket != null) socket.close();
            return null; // TCP already carries Arc datagrams until UDP is confirmed.
        }
    }

    private void receive() {
        byte[] bytes = new byte[LIMIT + 1];
        var packet = new DatagramPacket(bytes, bytes.length);
        var buffer = ByteBuffer.wrap(bytes);
        long lastProbe = System.nanoTime() - SECOND;
        while (!socket.isClosed()) {
            // Check the clock on busy sockets too. A one-way outage must expire both routes.
            if (!server && System.nanoTime() - lastProbe >= SECOND) {
                lastProbe = System.nanoTime();
                for (Session session : sessions.values()) session.control(PING, session.peer);
            }
            try {
                packet.setLength(bytes.length);
                socket.receive(packet);
                int length = packet.getLength();
                if (length < HEADER + TAG || length > LIMIT) continue;
                Session session = sessions.get(buffer.getLong(0));
                if (session != null) session.accept(buffer, length, packet.getSocketAddress());
            } catch (SocketTimeoutException | PortUnreachableException ignored) {
                // Keep probing even if the tunnel currently forwards TCP only.
            } catch (IOException e) {
                if (!socket.isClosed()) System.err.println("Planet UDP: " + e.getMessage());
                close();
            }
        }
    }

    @Override public void close() { socket.close(); }

    private static Mac mac(byte[] key) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    final class Session implements AutoCloseable {
        private final long id;
        private final GameLink link;
        private final Mac signer, verifier;
        private final ByteBuffer output = ByteBuffer.allocate(LIMIT);
        private final byte[] tag = new byte[TAG];
        private long sequence, highest, seen;
        private volatile SocketAddress peer;
        private volatile long confirmed = System.nanoTime() - 4 * SECOND;
        private volatile boolean closed;

        Session(long id, byte[] key, GameLink link, SocketAddress peer) {
            this.id = id;
            this.link = link;
            this.peer = peer;
            signer = mac(key);
            verifier = mac(key);
        }

        private boolean active() {
            return !closed && !socket.isClosed() && System.nanoTime() - confirmed < 3 * SECOND;
        }

        boolean send(byte[] data, int length) {
            if (length > LIMIT - HEADER - TAG || !active()) return false;
            if (!write(DATA, peer, data, length)) return false;
            sent.increment();
            return true;
        }

        private void control(byte type, SocketAddress target) {
            write(type, target, null, 0);
        }

        private synchronized boolean write(byte type, SocketAddress target, byte[] data, int length) {
            if (closed || target == null) return false;
            output.clear();
            output.putLong(id).putLong(++sequence).put(type);
            if (length > 0) output.put(data, 0, length);
            signer.update((byte)(server ? 1 : 0));
            signer.update(output.array(), 0, output.position());
            output.put(signer.doFinal());
            try {
                socket.send(new DatagramPacket(output.array(), output.position(), target));
                return true;
            } catch (IOException e) {
                confirmed = System.nanoTime() - 4 * SECOND;
                return false;
            }
        }

        // Only the socket reader updates the receive window. Allow ordinary UDP reordering.
        private boolean fresh(long seq) {
            if (seq <= 0) return false;
            if (seq > highest) {
                long gap = seq - highest;
                seen = gap >= 64 ? 1 : (seen << gap) | 1;
                highest = seq;
                return true;
            }
            long age = highest - seq;
            if (age >= 64 || (seen & (1L << age)) != 0) return false;
            seen |= 1L << age;
            return true;
        }

        private void accept(ByteBuffer buffer, int length, SocketAddress source) {
            byte[] bytes = buffer.array();
            verifier.update((byte)(server ? 0 : 1));
            verifier.update(bytes, 0, length - TAG);
            System.arraycopy(bytes, length - TAG, tag, 0, TAG);
            if (!MessageDigest.isEqual(verifier.doFinal(), tag) || closed || !fresh(buffer.getLong(8))) return;
            byte type = buffer.get(16);
            if (type == DATA) {
                if (source.equals(peer) && link.deliver(bytes, HEADER, length - HEADER - TAG)) received.increment();
            } else if (length == HEADER + TAG) {
                if (server && type == PING) {
                    if (!source.equals(peer)) {
                        confirmed = System.nanoTime() - 4 * SECOND;
                        peer = source;
                    }
                    control(PONG, source);
                } else if (!server && type == PONG && source.equals(peer)) {
                    confirmed = System.nanoTime();
                    control(CONFIRM, source);
                } else if (server && type == CONFIRM && source.equals(peer)) {
                    confirmed = System.nanoTime();
                }
            }
        }

        @Override public void close() {
            closed = true;
            sessions.remove(id, this);
            if (!server) socket.close();
        }
    }
}
