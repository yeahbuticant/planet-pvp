import arc.Core;
import arc.backend.sdl.SdlApplication;
import arc.backend.sdl.SdlConfig;
import arc.scene.ui.TextButton;
import arc.scene.ui.TextField;
import mindustry.Vars;
import mindustry.core.Version;
import mindustry.desktop.DesktopLauncher;
import mindustry.gen.Groups;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Schematic;
import mindustry.game.Schematic.Stile;
import mindustry.ui.dialogs.LaunchLoadoutDialog;
import mindustry.ui.dialogs.SchematicsDialog.SchematicImage;

import java.nio.file.*;
import java.util.Locale;

import static mindustry.Vars.*;

/** Two isolated desktop clients join separate worlds, meet, then revisit an unloaded world. */
public final class SectorClientTest extends DesktopLauncher {
    private static String name;
    private static boolean first, opposing, four;
    private static String faction;
    private static Path shared;
    private long next;
    private int step;
    private double firstTick;
    private boolean panned;
    private Schematic launch;
    private int launchStep;

    public static void main(String[] args) {
        name = args[0];
        first = name.equals("Alice");
        shared = Path.of(args[1]);
        opposing = Files.exists(shared.resolve("opposing"));
        four = Files.isRegularFile(shared.resolve("four"));
        faction = switch (name) {
            case "Bob" -> opposing || four ? "blue" : "amber";
            case "Cara" -> "green";
            case "Dan" -> "purple";
            default -> "amber";
        };
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE);
        Version.init();
        var config = new SdlConfig();
        config.title = "Sector test " + name;
        config.initialVisible = false;
        config.width = 1024;
        config.height = 680;
        config.glVersions = new int[][]{{4, 6}, {3, 3}, {2, 1}};
        new SdlApplication(new SectorClientTest(), config);
    }

    private SectorClientTest() { super(new String[0]); }

    @Override
    public void update() {
        super.update();
        if (!Vars.clientLoaded || System.currentTimeMillis() < next) return;
        next = System.currentTimeMillis() + 500;
        try {
            if (!advance()) return;
            System.out.println(name + " step " + step++ + " completed");
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }

    private boolean advance() throws Exception {
        String own = first ? "serpulo-15" : "serpulo-86";
        if (four && step >= 6) return fourWay();
        if (opposing && step >= 6) return conquest();
        switch (step) {
            case 0 -> { if (Core.scene.getDialog() != null) Core.scene.getDialog().hide(null); }
            case 1 -> clickMenu("play");
            case 2 -> clickMenu("campaign");
            case 3 -> click("ppvp-pvp");
            case 4 -> click("ppvp-join");
            case 5 -> {
                field("address", argsPort().equals("6567") ? "127.0.0.1" : "127.0.0.1:" + argsPort());
                field("name", name);
                field("invite", "test-" + faction);
                Core.app.post(() -> Core.app.post(() -> click("ppvp-fetch")));
            }
            case 6 -> {
                if (Core.scene.getDialog().find("ppvp-map-" + own) == null) return false;
                if (Core.scene.getDialog().find("ppvp-map-serpulo-81") != null) throw new AssertionError("Enemy map listed");
                click("ppvp-world-erekir");
                if (Core.scene.getDialog().find("ppvp-map-" + own) != null) throw new AssertionError("Serpulo in Erekir list");
                click("ppvp-world-serpulo");
                click("ppvp-map-" + own);
            }
            case 7 -> {
                if (!inWorld(own) || state.tick < 50 || player.dead() || state.rules.tags.get("ppvp-team") == null) return false;
                if (player.admin || player.team().core() == null || state.rules.researched.isEmpty()) throw new AssertionError("Player setup");
                var accelerator = mindustry.content.Blocks.interplanetaryAccelerator;
                if (!accelerator.isBanned() || state.rules.researched.contains(accelerator))
                    throw new AssertionError("Interplanetary accelerator should be disabled");
                if (!own.equals(state.rules.tags.get("ppvp-source")) || spawner.countSpawns() != 0
                    || state.rules.tags.get("ppvp-landings").split(";").length != 4)
                    throw new AssertionError("Missing cleaned map or landing coordinates");
                for (int id = 713000; id < 713004; id++)
                    if (state.markers.has(id)) throw new AssertionError("Visible landing marker " + id);
                firstTick = state.tick;
                Files.writeString(shared.resolve(name + ".ready"), String.valueOf(firstTick));
            }
            case 8 -> {
                if (!Files.exists(shared.resolve(first ? "Bob.ready" : "Alice.ready"))) return false;
                if (first) {
                    if (!Files.exists(shared.resolve("requested"))) {
                        if (!(Core.scene.getDialog() instanceof mindustry.ui.dialogs.ResearchDialog tree)) {
                            capture("hud");
                            clickHud("ppvp-hud-research");
                            return false;
                        }
                        if (tree.items.get(mindustry.content.Items.copper) != 200) return false;
                        System.out.println("Research inventory includes both sectors: 200 copper");
                        click("ppvp-pay-conveyor");
                        tree.hide(null);
                        Files.writeString(shared.resolve("requested"), "ok");
                    }
                    if (!Files.exists(shared.resolve("synced"))) return false;
                    if (player.team().core().items.get(mindustry.content.Items.copper) != 100)
                        throw new AssertionError("Active sector charged before remote one");
                    ui.hudfrag.blockfrag.rebuild();
                } else {
                    if (mindustry.content.Blocks.conveyor.isBanned()) return false;
                    if (player.team().core().items.get(mindustry.content.Items.copper) != 95) return false;
                    if (!Files.exists(shared.resolve("synced"))) Files.writeString(shared.resolve("synced"), "ok");
                    if (Groups.player.size() != 2) return false;
                    Files.writeString(shared.resolve("met"), "ok");
                }
            }
            case 9 -> {
                if (first) clickHud("ppvp-hud-map");
                else {
                    if (!Files.exists(shared.resolve("revisited"))) return false;
                    netClient.disconnectQuietly();
                }
            }
            case 10 -> {
                if (!first) { Core.app.exit(); return true; }
                if (Core.scene.getDialog().find("ppvp-map-serpulo-86") == null) return false;
                click("ppvp-map-serpulo-86");
            }
            case 11 -> {
                if (!inWorld("serpulo-86") || Groups.player.size() != 2 || !Files.exists(shared.resolve("met"))) return false;
                if (!Files.readString(shared.resolve("host.log")).contains("Unloaded serpulo-15, exit=0")) return false;
                ui.paused.show();
            }
            case 12 -> click("ppvp-switch");
            case 13 -> {
                if (Core.scene.getDialog().find("ppvp-map-serpulo-15") == null) return false;
                click("ppvp-map-serpulo-15");
            }
            case 14 -> {
                if (!inWorld("serpulo-15") || player.dead() || state.rules.tags.get("ppvp-team") == null) return false;
                if (mindustry.content.Blocks.conveyor.isBanned()) throw new AssertionError("Lost shared research");
                if (state.tick < firstTick || !Files.readString(shared.resolve("host.log")).contains("restored tick="))
                    throw new AssertionError("Original sector did not persist");
                Files.writeString(shared.resolve("revisited"), "ok");
                netClient.disconnectQuietly();
            }
            case 15 -> Core.app.exit();
        }
        return true;
    }

    private boolean fourWay() throws Exception {
        switch (step) {
            case 6 -> {
                if (Core.scene.getDialog().find("ppvp-map-serpulo-86") == null) return false;
                click("ppvp-map-serpulo-86");
            }
            case 7 -> {
                if (!inWorld("serpulo-86") || Groups.player.size() != 4 || state.rules.tags.get("ppvp-team") == null)
                    return false;
                int expected = switch (faction) { case "blue" -> 5; case "purple" -> 3; case "green" -> 4; default -> 1; };
                if (!faction.equals(state.rules.tags.get("ppvp-team")) || player.team().id != expected ||
                    player.team().core() == null || player.team().rules().infiniteResources || player.team().rules().fillItems)
                    throw new AssertionError("Wrong faction or AI bonuses: " + player.team());
                for (int id = 713000; id < 713004; id++)
                    if (state.markers.has(id)) throw new AssertionError("Old marker visible");
                if (first) {
                    if (!player.team().core().items.has(mindustry.content.Items.copper, 5))
                        throw new AssertionError("Four-way research fixture missing copper");
                    Files.writeString(shared.resolve("met"), "ok");
                    mindustry.gen.Call.serverPacketReliable("ppvp-research", "conveyor");
                }
            }
            case 8 -> {
                if (!Files.readString(shared.resolve("campaign.properties")).contains("tech.amber.conveyor=")) return false;
                if (first && mindustry.content.Blocks.conveyor.isBanned()) return false;
                if (!first && !mindustry.content.Blocks.conveyor.isBanned()) throw new AssertionError("Research leaked");
                Files.writeString(shared.resolve(faction + ".ready"), "ok");
            }
            case 9 -> {
                for (String key : new String[]{"amber", "blue", "green", "purple"})
                    if (!Files.exists(shared.resolve(key + ".ready"))) return false;
                netClient.disconnectQuietly();
            }
            case 10 -> Core.app.exit();
        }
        return true;
    }

    private boolean conquest() throws Exception {
        final String sector = "serpulo-86";
        final var block = mindustry.content.Blocks.conveyor;
        if (!first && step < 12) {
            switch (step) {
                case 6 -> {
                    if (Core.scene.getDialog().find("ppvp-map-serpulo-81") == null) return false;
                    click("ppvp-map-serpulo-81");
                }
                case 7 -> {
                    if (!inWorld("serpulo-81") || player.dead() || state.rules.tags.get("ppvp-team") == null) return false;
                    if (!Files.exists(shared.resolve("defender"))) return false;
                    System.out.println("Source " + player.team().core().items);
                    ui.paused.show();
                }
                case 8 -> click("ppvp-switch");
                case 9 -> {
                    if (Core.scene.getDialog().find("ppvp-sectorlist") == null) return false;
                    var dialog = Core.scene.getDialog();
                    var target = mindustry.content.Planets.serpulo.sectors.get(81).near().first();
                    var point = target.planet.project(target, renderer.planets.cam, new arc.math.geom.Vec3());
                    capture("world");
                    var hit = Core.scene.hit(point.x, point.y, true);
                    if (hit != dialog.find("ppvp-globe")) throw new AssertionError("Map input intercepted by " + hit);
                    Core.scene.touchDown((int)point.x, (int)point.y, 0, arc.input.KeyCode.mouseLeft);
                    Core.scene.touchUp((int)point.x, (int)point.y, 0, arc.input.KeyCode.mouseLeft);
                    if (dialog.find("ppvp-details").userObject != target) throw new AssertionError("Wrong sector picked");
                    dialog.find("ppvp-map-" + sector).fireClick();
                }
                case 10 -> {
                    capture("targets");
                    Core.settings.put("maxresources", false);
                    Core.settings.put("lastloadout-core-shard", "personal");
                    Core.settings.put("skipcoreanimation", false);
                    launch = new Schematic(arc.struct.Seq.with(
                        new Stile(Blocks.coreShard, 1, 1, null, (byte)0),
                        new Stile(Blocks.sorter, 3, 1, Items.copper, (byte)0)),
                        new arc.struct.StringMap(), 4, 3);
                    schematics.all().add(launch);
                    click("ppvp-go");
                }
                case 11 -> {
                    if (launchStep == 2) {
                        if (!(Core.scene.getDialog() instanceof mindustry.ui.dialogs.LoadoutDialog cargo))
                            throw new AssertionError("Vanilla cargo editor missing");
                        cargo.maxItems();
                        cargo.hide(null);
                        launchStep++;
                        return false;
                    }
                    if (!(Core.scene.getDialog() instanceof LaunchLoadoutDialog dialog)) throw new AssertionError("Vanilla launch dialog missing");
                    if (launchStep == 0) {
                        var image = dialog.cont.find(e -> e instanceof SchematicImage && arc.util.Reflect.get(e, "schematic") == launch);
                        if (image == null) throw new AssertionError("Missing faction schematic");
                        var button = image.parent;
                        while (!(button instanceof arc.scene.ui.Button)) button = button.parent;
                        button.fireClick();
                        dialog.buttons.getCells().get(1).get().fireClick();
                        launchStep++;
                        return false;
                    }
                    if (launchStep == 1) {
                        dialog.buttons.getCells().get(2).get().fireClick();
                        launchStep++;
                        return false;
                    }
                    capture("loadout");
                    click("ppvp-confirm");
                    if (Core.settings.getBool("maxresources") || !"personal".equals(Core.settings.getString("lastloadout-core-shard")))
                        throw new AssertionError("Personal launch preferences changed");
                }
            }
            return true;
        }
        switch (first ? step : step - 4) {
            case 6 -> {
                if (Core.scene.getDialog().find("ppvp-map-" + sector) == null) return false;
                click("ppvp-map-" + sector);
            }
            case 7 -> {
                if (first) {
                    if (!inWorld(sector) || player.dead() || state.rules.tags.get("ppvp-team") == null) return false;
                    if (!block.isBanned()) throw new AssertionError("New faction has unlocked conveyor");
                    if (Core.settings.getBool("conveyor-unlocked", false)) throw new AssertionError("Test profile isn't fresh");
                    System.out.println("Starter " + player.team().core().items);
                    ui.paused.show();
                }
            }
            case 8 -> {
                if (first) click("ppvp-research");
                else {
                    if (!inWorld(sector) || player.dead() || state.rules.tags.get("ppvp-team") == null) return false;
                    if (!block.isBanned() || !"blue".equals(state.rules.tags.get("ppvp-team")) || player.team() != mindustry.game.Team.blue)
                        throw new AssertionError("Team/tech leak");
                }
            }
            case 9 -> {
                if (first) {
                    if (!(Core.scene.getDialog() instanceof mindustry.ui.dialogs.ResearchDialog tree)) throw new AssertionError("Vanilla tree missing");
                    if (!panned) {
                        if (tree.view.panX != 0 || tree.view.panY != -200f || tree.view.scaleX != 1f)
                            throw new AssertionError("Non-vanilla initial camera");
                        ui.research.rebuildTree(tree.lastNode);
                        if (tree.nodes.size != ui.research.nodes.size) throw new AssertionError("Hidden branches dropped");
                        for (var n : tree.nodes) {
                            var original = ui.research.nodes.find(other -> other.node == n.node);
                            if (original == null || n.x != original.x || n.y != original.y)
                                throw new AssertionError("Layout changed for " + n.node.content.name);
                        }
                        System.out.println("All " + tree.nodes.size + " node positions match vanilla");
                        capture("tree");
                        var target = tree.nodes.find(n -> n.node.content == block);
                        tree.view.panX = -target.x;
                        tree.view.panY = -target.y;
                        panned = true;
                        return false;
                    }
                    capture("research");
                    var node = Core.scene.getDialog().find("ppvp-pay-conveyor");
                    var point = node.localToStageCoordinates(new arc.math.geom.Vec2(node.getWidth()/2f, node.getHeight()/2f));
                    System.out.println("Conveyor at " + point);
                    var hit = Core.scene.hit(point.x, point.y, true);
                    if (hit != node && (hit == null || !hit.isDescendantOf(node))) throw new AssertionError("Conveyor blocked by " + hit);
                    Core.scene.touchDown((int)point.x, (int)point.y, 0, arc.input.KeyCode.mouseLeft);
                    Core.scene.touchUp((int)point.x, (int)point.y, 0, arc.input.KeyCode.mouseLeft);
                }
                else {
                    if (Groups.player.size() != 2 || mindustry.game.Team.sharded.core() == null ||
                        mindustry.game.Team.blue.core() == null) return false;
                    verifyLanding();
                    Files.writeString(shared.resolve("met"), "ok");
                }
            }
            case 10 -> {
                if (first) {
                    if (block.isBanned() || !state.rules.researched.contains(block)) return false;
                    if (Core.settings.getBool("conveyor-unlocked", false)) throw new AssertionError("Personal research changed");
                    click("ppvp-trees");
                    click("ppvp-tree-erekir");
                    var tree = (mindustry.ui.dialogs.ResearchDialog)Core.scene.getDialog();
                    if (tree.lastNode != mindustry.content.Planets.erekir.techTree) throw new AssertionError("Wrong technology planet");
                    tree.hide(null);
                    Files.writeString(shared.resolve("defender"), "ok");
                } else {
                    if (!Files.exists(shared.resolve("revisited"))) return false;
                    netClient.disconnectQuietly();
                }
            }
            case 11 -> {
                if (!first) Core.app.exit();
                else {
                    if (!Files.exists(shared.resolve("met")) || mindustry.game.Team.blue.core() == null) return false;
                    verifyLanding();
                    if (block.isBanned() || player.team() != mindustry.game.Team.sharded || player.team().core() == null)
                        throw new AssertionError("Defender lost team");
                    click("ppvp-route");
                }
            }
            case 12 -> {
                if (Core.scene.getDialog().find("ppvp-map-serpulo-15") == null) return false;
                click("ppvp-map-serpulo-15");
            }
            case 13 -> {
                if (!"serpulo-15".equals(state.rules.tags.get("ppvp-route"))) return false;
                Files.writeString(shared.resolve("revisited"), "ok");
                netClient.disconnectQuietly();
            }
            case 14 -> Core.app.exit();
        }
        return true;
    }

    private void verifyLanding() {
        var core = mindustry.game.Team.blue.core();
        var sorter = world.build(core.tileX() + 2, core.tileY());
        if (sorter == null || sorter.team != core.team || sorter.block != Blocks.sorter || sorter.config() != Items.copper)
            throw new AssertionError("Missing configured sorter " + sorter);
        if (!first && (core.items.get(Items.copper) != 248 || core.items.get(Items.lead) != 48))
            throw new AssertionError("Incorrect launch cargo " + core.items);
        System.out.println("Vanilla launch and configured sorter verified " + core.items);
    }

    private String argsPort() throws Exception { return Files.readString(shared.resolve("port")); }

    private boolean inWorld(String sector) {
        return net.client() && state.isGame() && sector.equals(state.rules.tags.get("ppvp-sector"));
    }

    private void field(String id, String value) {
        TextField field = Core.scene.getDialog().find("ppvp-" + id);
        field.setText(value);
    }

    private void capture(String file) {
        var pix = arc.util.ScreenUtils.getFrameBufferPixmap(0, 0, Core.graphics.getWidth(), Core.graphics.getHeight(), true);
        arc.graphics.PixmapIO.writePng(new arc.files.Fi(shared.resolve(file + ".png").toFile()), pix);
        pix.dispose();
    }

    private void clickHud(String id) {
        arc.scene.Element button = ui.hudGroup.find(id);
        if (button == null) throw new AssertionError("Missing HUD button " + id);
        var point = button.localToStageCoordinates(new arc.math.geom.Vec2(button.getWidth()/2f, button.getHeight()/2f));
        var hit = Core.scene.hit(point.x, point.y, true);
        if (hit == null || (hit != button && !hit.isDescendantOf(button))) throw new AssertionError("HUD hit " + hit);
        Core.scene.touchDown((int)point.x, (int)point.y, 0, arc.input.KeyCode.mouseLeft);
        Core.scene.touchUp((int)point.x, (int)point.y, 0, arc.input.KeyCode.mouseLeft);
    }

    private void click(String id) {
        var dialog = Core.scene.getDialog();
        if (dialog == null || dialog.find(id) == null)
            throw new AssertionError("Missing " + id + " in " + dialog + " team=" + player.team() + " tags=" + state.rules.tags + " tech=" + state.rules.researched.size);
        if (id.startsWith("ppvp-map-")) {
            if (dialog.find("ppvp-globe") == null) throw new AssertionError("Missing globe");
            dialog.find(id).fireClick();
            dialog.find("ppvp-go").fireClick();
        } else dialog.find(id).fireClick();
    }

    private void clickMenu(String key) {
        String label = Core.bundle.get(key);
        ui.menuGroup.find(e -> e instanceof TextButton b && label.contentEquals(b.getText())).fireClick();
    }
}
