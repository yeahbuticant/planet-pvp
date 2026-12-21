package planetpvp.host;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

/** A snapshot of only this mod's game progress. Never delete a user-selected directory. */
public final class MatchSave {
    private record Stamp(long size, java.nio.file.attribute.FileTime modified, Object key) {}
    private final Path root;
    private final Map<Path, Stamp> files = new LinkedHashMap<>();
    private final List<Path> locks = new ArrayList<>();
    private int sectors;

    public Path root() { return root; }
    public int sectors() { return sectors; }

    public static class Busy extends IOException {}
    public static class Changed extends IOException {}

    private MatchSave(Path root) { this.root = root; }

    public static MatchSave inspect(Path folder) throws IOException {
        if (!folder.isAbsolute()) throw new IOException("Expected an absolute host directory");
        Path root = folder.normalize().toRealPath();
        if (root.getParent() == null) throw new IOException("Invalid host directory");
        MatchSave save = new MatchSave(root);
        Path host = root.resolve("host.properties");
        if (!save.check(host, false) || !save.check(root.resolve("host.lock"), false))
            throw new IOException("Missing Planet PvP host files");
        var settings = new Properties();
        try (var in = Files.newBufferedReader(host)) { settings.load(in); }
        if (settings.stringPropertyNames().stream().noneMatch(k -> k.matches("[a-zA-Z0-9_-]{1,32}\\.maps")
            && settings.containsKey(k.substring(0, k.length() - 5) + ".code")))
            throw new IOException("Invalid Planet PvP configuration");

        save.locks.add(root.resolve("host.lock"));
        if (save.check(root.resolve("campaign.lock"), false)) save.locks.add(root.resolve("campaign.lock"));
        save.scan("sectors", "(serpulo|erekir)-(0|[1-9][0-9]{0,2})", true);
        save.scan("teams", "[a-zA-Z0-9_-]{1,32}", false);
        save.include(root.resolve("campaign.tmp"));
        save.include(root.resolve("campaign.properties"));
        return save.files.isEmpty() ? null : save;
    }

    private void scan(String name, String pattern, boolean worlds) throws IOException {
        Path directory = root.resolve(name);
        if (!check(directory, true)) return;
        try (var entries = Files.newDirectoryStream(directory)) {
            for (var dir : entries) {
                String key = dir.getFileName().toString();
                if (!key.matches(pattern) || !check(dir, true)) continue;
                if (worlds) {
                    if (MatchSave.class.getResource(SectorTemplate.resource(key)) == null) continue;
                    if (check(dir.resolve("sector.lock"), false)) locks.add(dir.resolve("sector.lock"));
                    int before = files.size();
                    include(dir.resolve("world.msav"));
                    include(dir.resolve("world.msav-backup.msav"));
                    if (files.size() != before) sectors++;
                } else {
                    include(dir.resolve("research.txt"));
                }
            }
        }
    }

    private boolean check(Path path, boolean directory) throws IOException {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false;
        if (!(directory ? Files.isDirectory(path, NOFOLLOW_LINKS) : Files.isRegularFile(path, NOFOLLOW_LINKS))
            || !path.toRealPath().equals(path) || !path.startsWith(root))
            throw new IOException("Unexpected path: " + path);
        return true;
    }

    private void include(Path path) throws IOException {
        if (!check(path, false)) return;
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        files.put(path, new Stamp(attrs.size(), attrs.lastModifiedTime(), attrs.fileKey()));
    }

    public void delete() throws IOException {
        var channels = new ArrayDeque<FileChannel>();
        try {
            for (Path path : locks) {
                if (!check(path, false)) throw new Changed();
                var channel = FileChannel.open(path, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
                channels.push(channel);
                if (channel.tryLock() == null) throw new Busy();
            }
            MatchSave current = inspect(root);
            if (current == null || !files.equals(current.files) || !new HashSet<>(locks).equals(new HashSet<>(current.locks)))
                throw new Changed();
            removeFiles();
        } catch (OverlappingFileLockException e) {
            throw new Busy();
        } finally {
            while (!channels.isEmpty()) channels.pop().close();
        }
    }

    private void removeFiles() throws IOException {
        // Stage on the same volume, restoring the original files if any move fails.
        Path staging = Files.createTempDirectory(root, ".ppvp-delete-");
        var moved = new LinkedHashMap<Path, Path>();
        try {
            for (Path original : files.keySet()) {
                Path tmp = staging.resolve(Integer.toString(moved.size()));
                Files.move(original, tmp, ATOMIC_MOVE);
                moved.put(tmp, original);
            }
        } catch (IOException failure) {
            for (var entry : moved.entrySet()) {
                try { Files.move(entry.getKey(), entry.getValue()); }
                catch (IOException rollback) { failure.addSuppressed(rollback); }
            }
            try { Files.delete(staging); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        for (Path tmp : moved.keySet()) Files.delete(tmp);
        Files.delete(staging);
    }
}
