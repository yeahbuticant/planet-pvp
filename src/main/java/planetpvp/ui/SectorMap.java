package planetpvp.ui;

import arc.Core;
import arc.graphics.*;
import arc.graphics.g2d.Draw;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.scene.Element;
import arc.scene.event.*;
import arc.scene.ui.Label;
import arc.scene.ui.layout.Table;
import arc.util.*;
import mindustry.content.Planets;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.graphics.g3d.*;
import mindustry.input.Binding;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.BaseDialog;
import planetpvp.Research;
import planetpvp.net.Lobby;

import java.util.*;
import java.util.function.*;
import static mindustry.Vars.*;
import static mindustry.graphics.g3d.PlanetRenderer.*;

/** PlanetDialog's renderer and gesture model, driven by the host's sector snapshot.
 * Never set Sector.save/info or call the personal campaign's playSector. */
final class SectorMap extends BaseDialog implements PlanetRenderer.PlanetInterfaceRenderer {
    private final PlanetRenderer planets = renderer.planets;
    private final PlanetParams camera = new PlanetParams();
    private final Table details = new Table(Styles.black8), entries = new Table();
    private final Label hoverLabel = new Label("", Styles.outlineLabel);
    private final Map<Sector, String> keys = new LinkedHashMap<>();
    private final Set<Sector> reachable = new HashSet<>(), hostile = new HashSet<>();
    private final Consumer<String> choose;
    private final BooleanSupplier busy;
    private Sector focus, hovered, current, home, route;
    private boolean routing, expanded;
    private float zoom;
    private String faction;

    SectorMap(Consumer<String> choose, BooleanSupplier busy, Consumer<Planet> research) {
        super("", Styles.fullDialog);
        details.name = "ppvp-details";
        this.choose = choose;
        this.busy = busy;
        camera.drawUi = true;
        camera.renderer = this;
        Element globe = new Element() {
            @Override public void draw() { planets.render(camera); }
            @Override public void act(float delta) {
                super.act(delta);
                boolean over = Core.scene.getDialog() == SectorMap.this && Core.scene.getHoverElement() == this;
                if (over) requestScroll();
                hovered = over ? camera.planet.getSector(planets.cam.getMouseRay(), outlineRad * camera.planet.radius) : null;
                camera.zoom = Mathf.lerpDelta(camera.zoom, zoom, 0.4f);
                hoverLabel.visible = hovered != null;
                if (hovered != null) {
                    var pos = camera.planet.project(hovered, planets.cam, Tmp.v31);
                    hoverLabel.setText("[accent][[ [white]" + name(hovered) + " [accent]]");
                    hoverLabel.pack();
                    hoverLabel.setPosition(pos.x - Core.scene.marginLeft, pos.y - Core.scene.marginBottom, Align.center);
                }
            }
        };
        globe.name = "ppvp-globe";
        globe.touchable = Touchable.enabled;
        globe.dragged((dx, dy) -> {
            float angle = camera.camPos.angle(camera.camUp);
            camera.camPos.rotate(camera.camUp, dx / 9f * (1f - Math.abs(angle - 90f) / 90f));
            camera.camPos.rotate(Tmp.v31.set(camera.camUp).rotate(camera.camDir, 90),
                Mathf.clamp(dy / 10f, 1f - angle, 179f - angle));
        });
        globe.scrolled(amount -> zoom = Mathf.clamp(zoom + amount / 10f, camera.planet.minZoom, camera.planet.maxZoom));
        globe.addListener(new ElementGestureListener() {
            @Override public void tap(InputEvent event, float x, float y, int count, KeyCode button) {
                if (button != KeyCode.mouseLeft || busy.getAsBoolean()) return;
                var hit = camera.planet.getSector(planets.cam.getPickRay(event.stageX, event.stageY),
                    outlineRad * camera.planet.radius);
                if (count == 2 && hit != null && hit == focus) activate();
                else select(hit, false);
            }
        });
        clearChildren();
        margin(0);
        stack(globe,
            new Table(t -> {
                t.top().left();
                t.table(Tex.pane, p -> {
                    for (Planet planet : List.of(Planets.serpulo, Planets.erekir)) {
                        var icon = Icon.icons.get(planet.icon + "Small", Icon.planet);
                        p.button(planet.localizedName, icon, Styles.flatTogglet, () -> changePlanet(planet))
                            .size(196, 42).name("ppvp-world-" + planet.name)
                            .checked(b -> camera.planet == planet).disabled(b -> routing && camera.planet != planet)
                            .with(b -> { b.marginLeft(10); b.getLabel().setColor(planet.iconColor.cpy().lerp(Color.white, 0.3f)); }).row();
                    }
                }).row();
                t.table(Styles.black6, legend -> {
                    legend.defaults().left().pad(4);
                    legend.label(() -> Core.bundle.format("ppvp.team", faction)).color(Pal.accent).row();
                    legend.add("@ppvp.bases").color(Pal.accent).row();
                    legend.add("@ppvp.conflict").color(Color.orange).row();
                    legend.add("@ppvp.enemy").color(Pal.remove).row();
                    legend.add("@ppvp.land").color(Color.sky).row();
                }).width(196).padTop(6);
            }),
            new Table(t -> {
                t.top();
                t.label(() -> busy.getAsBoolean() ? "@ppvp.wait" : routing ? "@ppvp.route" : "@sectors.select")
                    .style(Styles.outlineLabel).color(Pal.accent).padTop(14);
            }),
            new Table(t -> {
                t.top().right();
                t.button("@sectorlist", Icon.downOpen, Styles.squareTogglet, () -> expanded = !expanded)
                    .checked(b -> expanded).name("ppvp-sectorlist").size(254, 52).row();
                t.pane(Styles.smallPane, entries).scrollX(false).width(254).maxHeight(370)
                    .visible(() -> expanded).row();
            }),
            new Table(t -> {
                t.bottom().defaults().bottom().pad(3);
                t.button("@back", Icon.left, this::hide).size(180, 54);
                t.add().growX();
                t.add(details).minWidth(236);
                t.add().growX();
                t.stack(new Table(b -> b.button("@techtree", Icon.tree, () -> research.accept(camera.planet)).size(180, 54)
                        .name("ppvp-map-tech").visible(() -> !routing && current != null)),
                    new Table(b -> b.button("@ppvp.stoproute", Icon.cancel, () -> choose.accept(""))
                        .size(180, 54).visible(() -> routing))).size(180, 54);
            })
        ).grow();
        hoverLabel.touchable = Touchable.disabled;
        addChild(hoverLabel);
        update(() -> {
            if (current != null && (!net.client() || !state.isGame())) hide();
        });
        keyDown(key -> {
            if (key == Binding.planetMap.value.key) hide();
            else if (key == Binding.research.value.key && current != null && !routing) research.accept(camera.planet);
            else if (key == KeyCode.escape || key == KeyCode.back) {
                if (focus != null) select(null, false);
                else hide();
            }
        });
    }

    void open(Lobby.Reply reply, boolean inGame, boolean routing) {
        this.routing = routing;
        expanded = false;
        faction = reply.faction();
        current = inGame ? resolve(state.rules.tags.get(Lobby.SECTOR)) : null;
        route = inGame ? resolve(state.rules.tags.get(Research.ROUTE)) : null;
        home = resolve(reply.home());
        keys.clear();
        reachable.clear();
        hostile.clear();
        for (var key : reply.maps()) {
            var s = resolve(key);
            if (s != null && (!routing || current != null && s.planet == current.planet)) keys.put(s, key);
        }
        if (!routing) for (var key : reply.frontier()) {
            var s = resolve(key);
            if (s != null) { keys.put(s, key); reachable.add(s); }
        }
        for (var key : reply.occupied()) {
            var s = resolve(key);
            if (s != null) hostile.add(s);
        }
        Sector start = routing && route != null ? route : current != null ? current : home;
        if (start == null) start = keys.keySet().stream().findFirst().orElse(Planets.serpulo.getStartSector());
        camera.planet = start.planet;
        zoom = camera.zoom = 0.75f;
        select(start, true);
        rebuildList();
        show();
    }

    private static Sector resolve(String key) {
        if (key == null || !key.matches("(serpulo|erekir)-[0-9]{1,3}")) return null;
        var planet = key.startsWith("serpulo") ? Planets.serpulo : Planets.erekir;
        int id = Integer.parseInt(key.split("-")[1]);
        return id < planet.sectors.size ? planet.sectors.get(id) : null;
    }

    private void changePlanet(Planet planet) {
        if (camera.planet == planet || routing) return;
        camera.planet = planet;
        hovered = null;
        zoom = camera.zoom = 0.75f;
        var start = keys.keySet().stream().filter(s -> s.planet == planet).findFirst().orElse(planet.getStartSector());
        select(start, true);
        rebuildList();
    }

    private void rebuildList() {
        entries.clear();
        entries.background(Styles.black8);
        for (var entry : keys.entrySet()) {
            Sector sector = entry.getKey();
            if (sector.planet != camera.planet || routing && sector == current) continue;
            entries.button(name(sector), hostile.contains(sector) ? Icon.warning : reachable.contains(sector) ? Icon.upOpen : Icon.planet,
                Styles.flatTogglet, () -> { expanded = false; select(sector, true); })
                .name("ppvp-map-" + entry.getValue()).size(240, 48).checked(b -> focus == sector)
                .with(b -> { b.marginLeft(10); b.getLabel().setColor(color(sector)); }).row();
        }
        if (entries.getChildren().isEmpty()) entries.add("@ppvp.empty").pad(12);
    }

    private String name(Sector sector) {
        return "#" + sector.id + (sector.preset != null && sector.preset.requireUnlock ? "  " + sector.preset.localizedName : "");
    }

    private Color color(Sector sector) {
        if (hostile.contains(sector)) return reachable.contains(sector) ? Pal.remove : Color.orange;
        return reachable.contains(sector) ? Color.sky : Pal.accent;
    }

    private void select(Sector sector, boolean center) {
        focus = sector;
        details.userObject = sector;
        details.clearChildren();
        details.visible = sector != null;
        if (sector == null) return;
        if (center) sector.planet.lookAt(sector, camera.camPos);
        boolean available = keys.containsKey(sector);
        String status = !available ? "locked" : hostile.contains(sector) ?
            (reachable.contains(sector) ? "ppvp.enemy" : "ppvp.conflict") :
            reachable.contains(sector) ? "ppvp.land" : "ppvp.bases";
        String text = Core.bundle.get(status);
        if (sector == current) text += " · " + Core.bundle.get("ppvp.here");
        if (sector == home) text += " · " + Core.bundle.get("ppvp.home");
        if (sector == route) text += " · " + Core.bundle.get("ppvp.route");
        details.add(name(sector)).color(Pal.accent).pad(6).row();
        details.add(text).color(available ? color(sector) : Color.lightGray).pad(5).row();
        if (!available && current != null && !routing)
            details.add("@ppvp.mapLocked").wrap().width(270).pad(5).row();
        String action = !available ? "@locked" : routing ? "@sectors.select" : sector == current ?
            "@sectors.resume" : reachable.contains(sector) ? "@sectors.launch" : "@sectors.go";
        details.button(action, available ? Icon.play : Icon.lock, this::activate)
            .name("ppvp-go").growX().height(54).disabled(b -> !available || busy.getAsBoolean() || routing && sector == current);
    }

    private void activate() {
        if (busy.getAsBoolean() || !keys.containsKey(focus) || routing && focus == current) return;
        choose.accept(keys.get(focus));
    }

    @Override public void renderSectors(Planet planet) {
        for (Sector s : planet.sectors) {
            if (!keys.containsKey(s)) planets.fill(s, shadowColor, -0.001f);
            else {
                planets.fill(s, Tmp.c1.set(color(s)).a(s == current ? 0.45f : reachable.contains(s) ? 0.09f : 0.28f), -0.001f);
                planets.drawSelection(s, color(s), 0.026f, -0.001f);
            }
        }
        if (hovered != null) {
            planets.fill(hovered, hoverColor, -0.003f);
            planets.drawBorders(hovered, borderColor, 1f);
        }
        if (focus != null) {
            planets.drawSelection(focus, 1f);
            planets.drawBorders(focus, borderColor, 1f);
        }
        planets.batch.flush(Gl.triangles);
    }

    @Override public void renderProjections(Planet planet) {
        for (Sector s : keys.keySet()) {
            if (s.planet != planet || s == hovered) continue;
            var icon = hostile.contains(s) ? Icon.warning.getRegion() : s == home ? Icon.home.getRegion() :
                !reachable.contains(s) ? planet.defaultCore.uiIcon :
                s.preset != null && s.preset.requireUnlock ? s.preset.uiIcon : Icon.upOpen.getRegion();
            planets.drawPlane(s, () -> {
                Draw.color(hostile.contains(s) || s == home ? color(s) : Color.white);
                Draw.rect(icon, 0, 0, 16, 16f * icon.height / icon.width);
            });
        }
        Draw.reset();
    }

    @Override public void renderOverProjections(Planet planet) {
        if (current == null || current.planet != planet) return;
        Sector target = hovered != null ? hovered : focus;
        if (target != null && target != current && keys.containsKey(target))
            planets.drawArcLine(planet, current.tile.v, target.tile.v);
        if (route != null && route.planet == planet) planets.drawArc(planet, current.tile.v, route.tile.v);
    }
}
