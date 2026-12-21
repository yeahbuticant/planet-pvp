package planetpvp.net;

import java.io.*;
import java.net.*;
import java.util.List;

/** A sector request upgrades the authenticated connection to a game session. */
public final class Lobby {
    public static final int PORT = 6567;
    public static final int TCP_ONLY = 0x50565003, MAGIC = 0x50565004;
    public static final String SECTOR = "ppvp-sector", TEAM = "ppvp-team";

    public record Reply(String faction, List<String> maps, List<String> frontier,
                        List<String> occupied, String home, GameLink link) implements AutoCloseable {
        @Override public void close() { if (link != null) link.close(); }
    }

    private static List<String> list(DataInputStream in) throws IOException {
        String csv = in.readUTF();
        return csv.isEmpty() ? List.of() : List.of(csv.split(","));
    }

    public static Reply request(String host, int port, String code, String sector, String uuid) throws IOException {
        return request(host, port, code, sector, uuid, "");
    }

    public static Reply request(String host, int port, String code, String sector, String uuid, String from) throws IOException {
        Socket socket = new Socket();
        boolean transferred = false;
        try {
            socket.connect(new InetSocketAddress(host, port), 4000);
            socket.setSoTimeout(45000);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeInt(MAGIC);
            out.writeUTF(code);
            out.writeUTF(sector);
            out.writeUTF(uuid);
            out.writeUTF(from);
            out.flush();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            String error = in.readUTF();
            if (!error.isEmpty()) throw new IOException(error);
            String faction = in.readUTF();
            var maps = list(in);
            var frontier = list(in);
            var occupied = list(in);
            String home = in.readUTF();
            boolean joining = !sector.isEmpty();
            if (in.readBoolean() != joining) throw new IOException("Invalid sector reply");
            GameLink link = joining ? GameLink.client(socket, in) : null;
            transferred = link != null;
            return new Reply(faction, maps, frontier, occupied, home, link);
        } finally {
            if (!transferred) socket.close();
        }
    }
}
