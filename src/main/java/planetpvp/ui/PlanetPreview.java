package planetpvp.ui;

import arc.math.Mathf;
import arc.math.geom.Vec3;
import arc.scene.Element;
import arc.scene.style.Drawable;
import arc.scene.ui.layout.Table;
import mindustry.Vars;
import mindustry.content.Planets;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.graphics.g3d.PlanetParams;
import mindustry.type.Planet;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

/** Renders the vanilla grid without entering PlanetDialog or touching campaign progress. */
final class PlanetPreview extends BaseDialog {
    private final PlanetParams view = new PlanetParams();
    private final BaseDialog rules = new BaseDialog("@ppvp.rules");
    private float yaw, pitch;

    PlanetPreview(Runnable closeChooser) {
        super("", Styles.fullDialog);
        HostDialog host = new HostDialog();
        SectorBrowser browser = new SectorBrowser(() -> {
            hide();
            closeChooser.run();
        });
        view.drawUi = true;
        view.zoom = 0.8f;
        shown(() -> select(Planets.serpulo));

        Element globe = new Element() {
            @Override
            public void draw() {
                Vars.renderer.planets.render(view);
            }
        };
        globe.dragged((dx, dy) -> {
            yaw += dx * 0.25f;
            pitch = Mathf.clamp(pitch + dy * 0.25f, -85f, 85f);
            updateCamera();
        });

        clearChildren();
        margin(0f);
        stack(globe, new Table(overlay -> {
            overlay.table(Styles.black8, top -> {
                top.add("@ppvp.pvp").color(Pal.accent).padTop(10f).row();
                top.add("@ppvp.preview").pad(8f);
            }).growX().row();
            overlay.add().grow().row();
            overlay.table(actions -> {
                actions.defaults().size(230, 54).pad(4);
                actions.button("@ppvp.host", Icon.host, host::show).name("ppvp-host");
                actions.button("@ppvp.join", Icon.players, browser::open).name("ppvp-join");
            }).padBottom(2).row();
            overlay.table(Styles.black8, bar -> {
                bar.defaults().height(54f).pad(4f);
                bar.button("@back", Icon.left, this::hide).width(116f);
                planetButton(bar, Planets.serpulo);
                planetButton(bar, Planets.erekir);
                bar.button("@ppvp.rules", Icon.infoCircle, rules::show).width(166f).name("ppvp-rules");
            }).growX();
        })).grow();
        addCloseListener();

        rules.cont.pane(list -> {
            rule(list, Icon.map, "map");
            rule(list, Icon.tree, "tech");
            rule(list, Icon.defense, "loss");
        }).maxHeight(360f);
        rules.addCloseButton();
    }

    private void planetButton(Table bar, Planet planet) {
        bar.button(planet.localizedName, Icon.planet.tint(planet.iconColor), Styles.squareTogglet, () -> select(planet))
            .name("ppvp-" + planet.name).width(156f).marginLeft(10f)
            .checked(button -> view.planet == planet);
    }

    private void select(Planet planet) {
        view.planet = planet;
        yaw = -35f;
        pitch = 15f;
        updateCamera();
    }

    private void updateCamera() {
        view.camPos.set(view.planet.getLightNormal()).rotate(Vec3.Y, yaw);
        view.camPos.y = Mathf.sinDeg(pitch);
        view.camPos.x *= Mathf.cosDeg(pitch);
        view.camPos.z *= Mathf.cosDeg(pitch);
    }

    private void rule(Table list, Drawable icon, String key) {
        list.image(icon).size(32f).color(Pal.accent).pad(16f);
        list.add("@ppvp.rules." + key).wrap().width(410f).pad(12f).row();
    }
}
