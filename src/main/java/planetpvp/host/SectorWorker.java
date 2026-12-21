package planetpvp.host;

import arc.Core;
import arc.Events;
import arc.files.Fi;
import arc.mock.MockGraphics;
import arc.util.*;
import mindustry.content.*;
import mindustry.core.GameState.State;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.game.Team;
import planetpvp.Pads;
import planetpvp.Research;
import planetpvp.Deployment;
import mindustry.io.SaveIO;
import mindustry.net.Administration.Config;
import mindustry.net.ArcNetProvider;
import mindustry.net.LocalSectorProvider;
import mindustry.net.NetConnection;
import mindustry.type.Planet;
import planetpvp.net.Lobby;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.LockSupport;

import static java.nio.charset.StandardCharsets.UTF_8;
import static mindustry.Vars.*;

/** A single vanilla world with a dedicated Arc main thread and no local player. */
public final class SectorWorker extends HeadlessEngine {
    private final PrintStream control = System.out;
    private record Admission(String faction, boolean landing, long deadline) {}
    private final Map<String, Admission> admissions = new HashMap<>();
    private final Map<NetConnection, Admission> joining = new HashMap<>();
    private final Path folder;
    private final String key;
    private final Campaign campaign;
    private final Freight freight;
    private final Production production = new Production();
    private final SectorEconomy economy;
    private Technology tech;
    private long nextPoll;
    private final Fi save;
    private long idleSince, lastSave;
    private int previous = -1;
    private volatile boolean stopping;

    public static void main(String[] args) {
        try {
            var worker = new SectorWorker(Path.of(args[0]));
            System.setOut(System.err);
            try (var file = FileChannel.open(worker.folder.resolve("sector.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = file.tryLock()) {
                if (lock == null) throw new IOException("Sector already running");
                worker.run();
            }
            System.exit(0);
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private SectorWorker(Path folder) {
        this.folder = folder;
        campaign = new Campaign(folder.getParent().getParent());
        key = folder.getFileName().toString();
        freight = new Freight(campaign, key);
        economy = new SectorEconomy(key, production);
        save = new Fi(folder.resolve("world.msav").toFile());
    }

    @Override public void exit() { stopping = true; }

    private LocalSectorProvider provider;
    @Override LocalSectorProvider networkProvider() {
        return provider = new LocalSectorProvider();
    }

    private void run() throws Exception {
        initialize(folder.resolve("config"));
        Config.serverName.set("Planet PvP / " + key);
        Events.on(ConnectPacketEvent.class, this::checkAdmission);
        Events.on(PlayerConnect.class, event -> event.player.admin = false);
        Events.fire(new ServerLoadEvent());
        Pads.install(freight::ship, () -> {});
        production.install();
        loadWorld();
        campaign.transact(d -> {
            economy.open(d);
            return null;
        });
        netServer.assigner = (player, others) -> {
            var ticket = joining.get(player.con);
            return ticket == null ? Team.derelict : Team.get(campaign.read().id(ticket.faction));
        };
        Events.on(PlayerJoin.class, e -> join(e.player));
        netServer.addPacketHandler(Deployment.REQUEST, (player, request) -> {
            if (!player.con.hasConnected) return;
            int split = request.indexOf('|');
            String dest = split < 0 ? request : request.substring(0, split);
            String payload = split < 0 ? null : request.substring(split + 1);
            if (dest.length() > 16 || payload != null && payload.length() > Deployment.MAX_PAYLOAD) {
                Call.clientPacketReliable(player.con, Deployment.REQUEST, "发射方案过大");
                return;
            }
            String error = campaign.transact(d -> {
                var result = Flights.reserve(d, player.team(), key, dest, Flights.uuid(player.uuid()), payload);
                SectorEconomy.publish(d, key);
                return result;
            });
            if (error.isEmpty()) persist();
            Call.clientPacketReliable(player.con, Deployment.REQUEST, error.isEmpty() ? "+" + dest : error);
        });
        netServer.addPacketHandler(Research.REQUEST, (player, target) -> {
            if (!player.con.hasConnected || target.length() > 80) return;
            if (campaign.transact(d -> tech.pay(d, player.team(), key, target))) {
                persist();
                poll(null);
            } else player.sendMessage("[scarlet]请检查前置科技和本星球阵营库存，或等待上次投入结算");
        });
        netServer.addPacketHandler(Research.ROUTE, (player, target) -> {
            if (!player.con.hasConnected || target.length() > 16) return;
            if (freight.route(player.team(), target)) poll(null);
            else player.sendMessage("[scarlet]目的地不可用");
        });
        freight.publish();
        poll(null);
        net.host(0);
        Config.port.set(provider.localPort());
        Thread reader = new Thread(this::readCommands, "host-pipe");
        reader.setDaemon(true);
        reader.start();
        idleSince = lastSave = Time.millis();
        control.println("ready " + provider.localPort());
        var graphics = (MockGraphics)Core.graphics;
        long next = System.nanoTime();
        while (!stopping) {
            queue.run();
            graphics.incrementFrameId();
            defaultUpdate();
            updatePopulation();
            for (var listener : listeners) listener.update();
            graphics.updateTime();
            next = Math.max(next + 16_666_667L, System.nanoTime());
            LockSupport.parkNanos(next - System.nanoTime());
        }
        poll(null);
        persist();
        campaign.transact(d -> {
            tech.settle(d, key);
            economy.unload(d);
            return null;
        });
        net.closeServer();
        Core.settings.forceSave();
    }

    private void loadWorld() throws IOException {
        String[] parts = key.split("-");
        Planet planet = parts[0].equals("serpulo") ? Planets.serpulo : Planets.erekir;
        tech = new Technology(planet);
        boolean existing = save.exists() || SaveIO.backupFileFor(save).exists();
        if (existing) {
            SaveIO.load(save);
            SectorTemplate.hideLandings();
        } else {
            SectorTemplate.load(key);
        }
        // Serve a multiplayer map. A campaign sector reference would update personal campaign data.
        if (!existing && state.rules.defaultTeam.core() == null) {
            throw new IOException("No friendly core on " + key);
        }
        state.rules.sector = null;
        state.rules.planet = planet;
        state.rules.allowEditRules = false;
        state.rules.tags.put(Lobby.SECTOR, key);
        state.rules.pvp = true;
        state.rules.pvpAutoPause = false;
        state.rules.cleanupDeadTeams = true;
        state.rules.coreCapture = false;
        // The old Erekir AI's team can now be a human faction. Remove campaign AI bonuses.
        if (state.rules.waveTeam == Team.malis) state.rules.waveTeam = Team.crux;
        var purple = Team.malis.rules();
        purple.cheat = purple.fillItems = purple.infiniteResources = false;
        purple.buildAi = purple.prebuildAi = purple.rtsAi = false;
        purple.buildSpeedMultiplier = 1f;
        purple.unitFactoryActivationDelay = 0f;
        if (state.rules.blockWhitelist) state.rules.bannedBlocks.remove(Blocks.interplanetaryAccelerator);
        else state.rules.bannedBlocks.add(Blocks.interplanetaryAccelerator);
        state.rules.revealedBlocks.remove(Blocks.interplanetaryAccelerator);
        state.rules.revealedBlocks.add(Blocks.launchPad);
        state.rules.revealedBlocks.add(Blocks.advancedLaunchPad);
        state.rules.researched.clear();
        Territory.prepare(campaign.read(), key, state.rules.tags.remove(Lobby.TEAM));
        if (!state.rules.tags.containsKey(SectorTemplate.LANDINGS)) {
            control.println("Legacy save retained. No template landing data for " + key);
            state.rules.canGameOver = state.rules.waves = state.rules.attackMode = false;
        } else {
            SectorTemplate.suppressWaves();
        }
        state.set(State.paused);
        control.println((existing ? "restored " : "template ") + "tick=" + (long)state.tick);
    }

    private void join(Player player) {
        var ticket = joining.remove(player.con);
        if (ticket == null || ticket.deadline < Time.millis()) {
            player.kick("Admission expired.", 0);
            return;
        }
        var error = campaign.transact(d -> Flights.arrive(d, ticket.faction, key, ticket.landing, Flights.uuid(player.uuid())));
        if (error != null) {
            player.kick(error, 0);
            return;
        }
        poll(player);
        if (ticket.landing) persist();
    }

    private void poll(Player joined) {
        boolean[] saveNeeded = {false};
        var data = campaign.transact(d -> {
            saveNeeded[0] = Territory.sync(d, key);
            economy.advance(d, (long)state.tick);
            Flights.expire(d, System.currentTimeMillis());
            Freight.receiveOffline(d);
            freight.receive(d);
            tech.sample(d, key);
            saveNeeded[0] |= tech.settle(d, key);
            economy.snapshot(d);
            return d;
        });
        for (var p : Groups.player) {
            String faction = data.name(p.team().id);
            if (faction == null || !data.owns(faction, key))
                p.kick(data.out(faction) ? "起始区块已失守，阵营出局" : "己方核心已全部失守", 0);
        }
        tech.refresh(data, key, joined);
        if (saveNeeded[0] || freight.pending()) persist();
        nextPoll = Time.millis() + 1000;
    }

    private void checkAdmission(ConnectPacketEvent event) {
        // The vanilla wire UUID appends a checksum to the player's eight ID bytes.
        String uuid = Flights.uuid(event.packet.uuid);
        var endpoint = event.connection instanceof ArcNetProvider.ArcConnection arc
            ? arc.connection.getRemoteAddressTCP() : null;
        Admission ticket = endpoint == null ? null : admissions.remove(
            endpoint.getAddress().getHostAddress() + ":" + endpoint.getPort() + " " + uuid);
        if (ticket == null || ticket.deadline < Time.millis() || stopping) {
            event.connection.kick("Join through Planet PvP.", 0);
        } else {
            joining.put(event.connection, new Admission(ticket.faction, ticket.landing, Time.millis() + 30000));
        }
    }

    private void readCommands() {
        try (var reader = new BufferedReader(new InputStreamReader(System.in, UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                String command = line;
                if (command.equals("stop")) break;
                if (command.equals("save")) post(this::persist);
                if (command.equals("players")) post(() -> Groups.player.each(p ->
                    control.println("player " + p.id + " " + p.plainName().replaceAll("\\p{Cntrl}", ""))));
                if (command.startsWith("kick ")) post(() -> {
                    int id = Integer.parseInt(command.substring(5));
                    var target = Groups.player.getByID(id);
                    if (target != null) target.kick("Removed by host.", 0);
                });
                if (command.startsWith("allow ")) post(() -> {
                    String[] fields = command.split(" ");
                    admissions.put(fields[1] + " " + fields[2],
                        new Admission(fields[3], Boolean.parseBoolean(fields[4]), Time.millis() + 30000));
                    control.println("allowed");
                });
            }
        } catch (IOException e) {
            e.printStackTrace();
        } finally {
            exit();
        }
    }

    private void updatePopulation() {
        int count = Groups.player.size();
        long now = Time.millis();
        admissions.values().removeIf(ticket -> ticket.deadline < now);
        joining.entrySet().removeIf(entry -> entry.getKey().hasConnected || !entry.getKey().isConnected() || entry.getValue().deadline < now);
        if (count != previous) {
            control.println("players " + count);
            state.set(count == 0 ? State.paused : State.playing);
            previous = count;
            idleSince = now;
        }
        if (count == 0 && admissions.isEmpty() && joining.isEmpty() && now - idleSince >= 5000) exit();
        if (now >= nextPoll) poll(null);
        if (count > 0 && now - lastSave >= 60000) persist();
    }

    private void persist() {
        freight.beforeSave();
        SaveIO.save(save);
        freight.publish();
        lastSave = Time.millis();
        control.println("saved tick=" + (long)state.tick);
    }
}
