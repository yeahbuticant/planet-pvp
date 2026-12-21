import arc.Core;
import arc.backend.sdl.SdlApplication;
import arc.backend.sdl.SdlConfig;
import arc.files.Fi;
import arc.graphics.Pixmap;
import arc.graphics.PixmapIO;
import arc.input.KeyCode;
import arc.math.geom.Vec3;
import arc.scene.Group;
import arc.scene.ui.Button;
import arc.scene.ui.Label;
import arc.scene.ui.TextField;
import arc.scene.ui.TextButton;
import arc.util.ScreenUtils;
import mindustry.Vars;
import mindustry.core.Version;
import mindustry.desktop.DesktopLauncher;

import java.util.Locale;

/** Runs against the packaged mod, without putting its classes on the game classpath. */
public class MenuSmokeTest extends DesktopLauncher {
    private int step;
    private long next;
    private String lastPlanet;
    private Fi saveRoot;
    private String hostConfig;
    private final Vec3 originalDirection = new Vec3();

    public static void main(String[] args) {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE);
        Version.init();
        SdlConfig config = new SdlConfig();
        config.title = "Mindustry menu test";
        config.initialVisible = false;
        config.width = 1100;
        config.height = 700;
        config.glVersions = new int[][]{{4, 6}, {3, 3}, {2, 1}};
        new SdlApplication(new MenuSmokeTest(), config);
    }

    private MenuSmokeTest() {
        super(new String[0]);
    }

    @Override
    public void update() {
        super.update();
        if (!Vars.clientLoaded || System.currentTimeMillis() < next) return;
        next = System.currentTimeMillis() + 500;
        switch (step++) {
            case 0 -> lastPlanet = Core.settings.getString("lastplanet", "");
            case 1 -> {
                if (Core.scene.getDialog() != null) Core.scene.getDialog().hide(null);
                click(Vars.ui.menuGroup, "play");
            }
            case 2 -> click(Vars.ui.menuGroup, "campaign");
            case 3 -> {
                capture("mode");
                Core.scene.getDialog().find("ppvp-pvp").fireClick();
            }
            case 4 -> {
                capture("serpulo");
                originalDirection.set(Vars.renderer.planets.cam.direction);
                int x = Core.graphics.getWidth() / 2, y = Core.graphics.getHeight() / 2;
                Core.scene.touchDown(x, y, 0, KeyCode.mouseLeft);
                Core.scene.touchDragged(x + 100, y, 0);
                Core.scene.touchUp(x + 100, y, 0, KeyCode.mouseLeft);
            }
            case 5 -> {
                if (originalDirection.dst(Vars.renderer.planets.cam.direction) < 0.1f) {
                    throw new AssertionError("Planet did not rotate");
                }
                Core.scene.getDialog().find("ppvp-erekir").fireClick();
            }
            case 6 -> {
                capture("erekir");
                Button selected = Core.scene.getDialog().find("ppvp-erekir");
                if (!selected.isChecked()) throw new AssertionError("Planet switch failed");
                Core.scene.getDialog().find("ppvp-rules").fireClick();
            }
            case 7 -> {
                capture("rules");
                click(Core.scene.getDialog(), "back");
            }
            case 8 -> Core.scene.getDialog().find("ppvp-host").fireClick();
            case 9 -> {
                Fi root = saveRoot = Vars.dataDirectory.child("host-test-" + System.nanoTime());
                root.mkdirs();
                root.child("host.properties").writeString("port=16880\ncapacity=2\namber.code=sample-demo\namber.maps=serpulo-15,serpulo-86\nblue.code=demo-blue\nblue.maps=erekir-10\n");
                TextField path = Core.scene.getDialog().find("ppvp-folder");
                hostConfig = root.child("host.properties").readString();
                path.setText(root.absolutePath());
                Core.scene.getDialog().find("ppvp-factions-4").fireClick();
                Core.scene.getDialog().find("ppvp-host-start").fireClick();
            }
            case 10 -> {
                capture("host-start");
                Label status = Core.scene.getDialog().find("ppvp-host-status");
                if (Core.bundle.get("ppvp.error").contentEquals(status.getText())) throw new AssertionError("Host failed");
                if (!Core.bundle.get("ppvp.online").contentEquals(status.getText())) { step--; return; }
                Button back = Core.scene.getDialog().find("ppvp-host-back");
                if (!back.isDisabled()) throw new AssertionError("Host must remain in administrator mode");
                Button delete = Core.scene.getDialog().find("ppvp-delete-save");
                if (!delete.isDisabled()) throw new AssertionError("Delete enabled while hosting");
                Core.scene.getDialog().find("ppvp-host-status-button").fireClick();
            }
            case 11 -> {
                String expanded = saveRoot.child("host.properties").readString();
                if (!expanded.startsWith(hostConfig)) throw new AssertionError("Old configuration changed");
                for (String name : new String[]{"amber", "blue", "green", "purple"}) {
                    if (Core.scene.getDialog().find("ppvp-invite-" + name) == null || !expanded.contains(name + ".code="))
                        throw new AssertionError("Missing faction " + name);
                }
                hostConfig = expanded;
                capture("host");
                Core.scene.getDialog().find("ppvp-host-stop").fireClick();
            }
            case 12 -> {
                Label status = Core.scene.getDialog().find("ppvp-host-status");
                if (!Core.bundle.get("ppvp.offline").contentEquals(status.getText())) { step--; return; }
                var sector = saveRoot.child("sectors/serpulo-15");
                sector.mkdirs();
                sector.child("sector.lock").writeString("");
                sector.child("world.msav").writeString("sample map");
                sector.child("world.msav-backup.msav").writeString("sample backup");
                sector.child("personal.msav").writeString("keep");
                capture("host-stopped");
                Core.scene.getDialog().find("ppvp-delete-save").fireClick();
            }
            case 13 -> {
                capture("delete-confirm");
                Core.scene.getDialog().find("ppvp-delete-cancel").fireClick();
            }
            case 14 -> {
                if (!saveRoot.child("campaign.properties").exists() || !saveRoot.child("sectors/serpulo-15/world.msav").exists())
                    throw new AssertionError("Cancel removed save data");
                Core.scene.getDialog().find("ppvp-delete-save").fireClick();
            }
            case 15 -> Core.scene.getDialog().find("ppvp-delete-confirm").fireClick();
            case 16 -> {
                Label status = Core.scene.getDialog().find("ppvp-host-status");
                if (status == null) throw new AssertionError("Save deletion failed");
                if (!Core.bundle.get("ppvp.offline").contentEquals(status.getText())) { step--; return; }
                var sector = saveRoot.child("sectors/serpulo-15");
                if (saveRoot.child("campaign.properties").exists() || sector.child("world.msav").exists()
                    || sector.child("world.msav-backup.msav").exists()) throw new AssertionError("Save data remains");
                if (!hostConfig.equals(saveRoot.child("host.properties").readString()) ||
                    !sector.child("personal.msav").readString().equals("keep")) throw new AssertionError("Unrelated file changed");
                Core.scene.getDialog().find("ppvp-factions-0").fireClick();
                Core.scene.getDialog().find("ppvp-host-start").fireClick();
            }
            case 17 -> {
                Label status = Core.scene.getDialog().find("ppvp-host-status");
                if (Core.bundle.get("ppvp.error").contentEquals(status.getText())) throw new AssertionError("Restart failed");
                if (!Core.bundle.get("ppvp.online").contentEquals(status.getText())) { step--; return; }
                if (!saveRoot.child("campaign.properties").exists() ||
                    !saveRoot.child("campaign.properties").readString().contains("id.purple=3") ||
                    !saveRoot.child("host.properties").readString().equals(hostConfig))
                    throw new AssertionError("New match lost factions or changed invites");
                Core.scene.getDialog().find("ppvp-host-stop").fireClick();
            }
            case 18 -> {
                Label status = Core.scene.getDialog().find("ppvp-host-status");
                if (!Core.bundle.get("ppvp.offline").contentEquals(status.getText())) { step--; return; }
                Core.scene.getDialog().find("ppvp-host-back").fireClick();
            }
            case 19 -> click(Core.scene.getDialog(), "back");
            case 20 -> {
                if (Vars.ui.planet.isShown() || !lastPlanet.equals(Core.settings.getString("lastplanet", ""))) {
                    throw new AssertionError("Preview affected the vanilla campaign");
                }
                Core.scene.getDialog().find("ppvp-campaign").fireClick();
            }
            case 21 -> {
                if (!Vars.ui.planet.isShown()) throw new AssertionError("Vanilla campaign did not open");
                System.out.println("Menu smoke test passed");
                Core.app.exit();
            }
        }
    }

    private void click(Group root, String key) {
        String label = Core.bundle.get(key);
        TextButton button = root.find(e -> e instanceof TextButton b && label.contentEquals(b.getText()));
        if (button == null) throw new AssertionError("Missing button: " + key);
        button.fireClick();
    }

    private void capture(String name) {
        Pixmap image = ScreenUtils.getFrameBufferPixmap(0, 0, Core.graphics.getWidth(), Core.graphics.getHeight(), true);
        PixmapIO.writePng(new Fi(name + ".png"), image);
        image.dispose();
    }
}
