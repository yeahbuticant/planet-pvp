package planetpvp.ui;

import arc.Core;
import arc.Events;
import mindustry.game.EventType.Trigger;
import mindustry.gen.Call;
import mindustry.game.Rules;
import mindustry.input.Binding;
import planetpvp.Pads;
import planetpvp.Deployment;
import planetpvp.Research;
import arc.scene.ui.ImageButton;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Stack;
import arc.scene.ui.layout.Table;
import arc.util.Threads;
import arc.util.Time;
import mindustry.core.NetClient;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;
import planetpvp.net.Lobby;

import static mindustry.Vars.*;

/** Disconnect from the old map after the destination is ready. */
final class SectorBrowser extends BaseDialog {
    private final Runnable leaveMenus;
    private final Table body = new Table();
    private final TextField address = new TextField("127.0.0.1:" + Lobby.PORT);
    private final TextField invite = new TextField();
    private final TextField nickname = new TextField();
    private String host, code, faction;
    private int port, requestId;
    private boolean switching, busy, routing, landing;
    private String arriving;
    private Rules seen;
    private ImageButton hudMap;
    private final ResearchDialog research = new ResearchDialog();
    private final SectorMap map;
    private Lobby.Reply snapshot;

    SectorBrowser(Runnable leaveMenus) {
        super("@ppvp.join");
        this.leaveMenus = leaveMenus;
        invite.setPasswordMode(true);
        invite.setMaxLength(64);
        nickname.setMaxLength(32);
        cont.add(body).row();
        cont.label(() -> busy ? Core.bundle.get("ppvp.wait") : "").color(Pal.accent).padTop(10);
        addCloseButton();
        hidden(() -> {
            requestId++;
            busy = false;
        });
        map = new SectorMap(this::choose, () -> busy, research::open);
        map.hidden(() -> {
            requestId++;
            busy = false;
            if (switching) hide();
        });
        netClient.addPacketHandler(Deployment.REQUEST, response -> {
            if (!isShown() || !landing || !busy) return;
            busy = false;
            if (response.startsWith("+")) request(response);
            else ui.showInfo(response);
        });
        Pads.install(pad -> false, this::routes);
        Events.run(Trigger.update, () -> {
            if (seen != state.rules && state.isGame() && net.client() && state.rules.tags.containsKey(Lobby.TEAM)) {
                seen = state.rules;
                ui.hudfrag.blockfrag.rebuild();
            }
            if (!inSector()) return;
            if (arriving != null && arriving.equals(state.rules.tags.get(Lobby.SECTOR)) && player.team().core() != null) {
                arriving = null;
                renderer.showLanding(player.team().core());
            }
            if (hudMap == null || !hudMap.isDescendantOf(ui.hudGroup)) installHud();
            if (!Core.scene.hasDialog() && !Core.scene.hasField() && !ui.chatfrag.shown()) {
                if (Core.input.keyTap(Binding.planetMap)) browse(false);
                else if (Core.input.keyTap(Binding.research)) research.open(state.rules.planet);
            }
        });
        ui.paused.shown(() -> {
            // The world can be visible one network round-trip before the private faction rules.
            if (!net.client() || faction == null || !state.rules.tags.containsKey(Lobby.SECTOR)) return;
            ui.paused.cont.row();
            ui.paused.cont.button("@ppvp.switch", Icon.planet, () -> browse(false)).name("ppvp-switch").colspan(2).width(450f);
            ui.paused.cont.row();
            ui.paused.cont.button("@ppvp.research", Icon.tree, () -> research.open(state.rules.planet)).name("ppvp-research")
                .disabled(b -> !faction.equals(state.rules.tags.get(Lobby.TEAM))).width(222);
            ui.paused.cont.button("@ppvp.route", Icon.upOpen, this::routes).name("ppvp-route")
                .disabled(b -> !faction.equals(state.rules.tags.get(Lobby.TEAM))).width(222);
        });
    }

    private boolean inSector() {
        return net.client() && state.isGame() && faction != null && state.rules.tags.containsKey(Lobby.SECTOR)
            && faction.equals(state.rules.tags.get(Lobby.TEAM));
    }

    // DesktopInput already reserves these two 48px cells after schematics and database.
    // Keep vanilla actions and visibility intact when the same HUD returns to campaign.
    private void installHud() {
        Table input = ui.hudGroup.find("inputTable");
        if (input == null) return;
        for (arc.scene.ui.layout.Cell<?> cell : input.getCells()) {
            if (!(cell.get() instanceof ImageButton original)) continue;
            var icon = original.getStyle().imageUp;
            if (icon != Icon.tree && icon != Icon.map) continue;
            boolean tree = icon == Icon.tree;
            var stack = new Stack();
            cell.setElement(stack);
            stack.add(original);
            var layer = new Table();
            layer.visible(this::inSector);
            var button = layer.button(icon, Styles.clearNonei, () -> {
                if (!inSector() || busy || Core.scene.hasDialog()) return;
                if (tree) research.open(state.rules.planet);
                else browse(false);
            }).grow().name(tree ? "ppvp-hud-research" : "ppvp-hud-map")
                .tooltip(tree ? "@research" : "@planetmap").get();
            stack.add(layer);
            if (!tree) hudMap = button;
        }
        input.invalidateHierarchy();
    }

    private void routes() {
        if (!net.client() || faction == null || !faction.equals(state.rules.tags.get(Lobby.TEAM))) return;
        browse(true);
    }

    private void browse(boolean routes) {
        if (renderer.isLaunching()) return;
        switching = true;
        routing = routes;
        landing = false;
        body.clear();
        show();
        request("");
    }

    void open() {
        switching = routing = landing = false;
        nickname.setText(player.name);
        form();
        show();
    }

    private void form() {
        body.clear();
        field("@ppvp.address", address, "address");
        field("@ppvp.invite", invite, "invite");
        field("@ppvp.name", nickname, "name");
        body.button("@ppvp.fetch", Icon.right, () -> {
            String[] target = address.getText().trim().split(":", -1);
            try {
                if (target.length > 2 || target[0].isBlank() || target[0].contains("/")) throw new NumberFormatException();
                port = target.length == 1 ? Lobby.PORT : Integer.parseInt(target[1]);
                if (port < 1 || port > 65535) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                ui.showInfo("@ppvp.invalid");
                return;
            }
            if (mods.getModStrings().any()) {
                ui.showInfo("@ppvp.content");
                return;
            }
            host = target[0];
            code = invite.getText().trim();
            request("");
        }).name("ppvp-fetch").disabled(b -> busy || invite.getText().isBlank() || nickname.getText().isBlank())
            .colspan(2).size(420, 56).padTop(15);
    }

    private void field(String label, TextField field, String name) {
        body.add(label).left().pad(8);
        body.add(field).name("ppvp-" + name).size(300, 48).pad(5).row();
    }

    private void request(String sector) {
        if (busy) return;
        int id = ++requestId;
        busy = true;
        String target = host, key = code, uuid = platform.getUUID();
        int service = port;
        String from = switching ? state.rules.tags.get(Lobby.SECTOR, "") : "";
        Threads.daemon("planet-pvp-lobby", () -> {
            try {
                Lobby.Reply reply = Lobby.request(target, service, key, sector, uuid, from);
                Core.app.post(() -> {
                    if (id != requestId || !isShown()) {
                        reply.close();
                        return;
                    }
                    busy = false;
                    if (sector.isEmpty()) list(reply);
                    else connect(reply, sector);
                });
            } catch (Exception e) {
                Core.app.post(() -> {
                    if (id != requestId || !isShown()) return;
                    busy = false;
                    if (switching && !map.isShown()) hide();
                    ui.showErrorMessage(Core.bundle.get("ppvp.failed") + "\n" + e.getMessage());
                });
            }
        });
    }

    private void list(Lobby.Reply reply) {
        snapshot = reply;
        faction = reply.faction();
        map.open(reply, switching, routing);
    }

    private void choose(String key) {
        if (busy) return;
        if (routing) {
            Call.serverPacketReliable(Research.ROUTE, key);
            map.hide();
        } else if (switching && key.equals(state.rules.tags.get(Lobby.SECTOR))) {
            map.hide();
            ui.paused.hide();
        } else if (snapshot.frontier().contains(key)) {
            landing = true;
            launch(state.rules.planet.sectors.get(Integer.parseInt(key.split("-")[1])), key);
        } else {
            landing = false;
            request(key);
        }
    }

    private void launch(mindustry.type.Sector sector, String key) {
        LaunchDialog.show(sector, payload -> {
            if (busy || !inSector() || !map.isShown()) return;
            busy = true;
            Call.serverPacketReliable(Deployment.REQUEST, key + "|" + payload);
        });
    }

    private void connect(Lobby.Reply reply, String sector) {
        if (reply.link() == null || !reply.faction().equals(faction)) {
            reply.close();
            return;
        }
        map.hide();
        hide();
        if (switching) {
            ui.paused.hide();
        } else {
            leaveMenus.run();
            player.name = nickname.getText().trim();
            Core.settings.put("name", player.name);
        }
        arriving = null;
        var core = player.team().core();
        if (sector.startsWith("+") && core != null && !Core.settings.getBool("skipcoreanimation")) {
            int id = requestId;
            String source = state.rules.tags.get(Lobby.SECTOR);
            renderer.showLaunch(core);
            Time.runTask(core.launchDuration() - 8f, () -> {
                if (id != requestId || !inSector() || !source.equals(state.rules.tags.get(Lobby.SECTOR))) {
                    reply.close();
                    return;
                }
                arriving = sector.substring(1);
                NetClient.connect("127.0.0.1", reply.link().localPort());
            });
        } else NetClient.connect("127.0.0.1", reply.link().localPort());
    }
}
