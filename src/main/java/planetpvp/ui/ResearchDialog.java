package planetpvp.ui;

import arc.Core;
import arc.Events;
import mindustry.game.EventType.WorldLoadEvent;
import arc.graphics.Color;
import arc.math.Mathf;
import arc.scene.event.Touchable;
import arc.scene.ui.ImageButton;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import mindustry.content.TechTree.TechNode;
import mindustry.content.Planets;
import mindustry.content.Blocks;
import mindustry.ui.dialogs.BaseDialog;
import mindustry.ctype.UnlockableContent;
import mindustry.game.Rules;
import mindustry.gen.*;
import mindustry.graphics.Pal;
import mindustry.type.*;
import mindustry.ui.Styles;
import planetpvp.Research;
import planetpvp.net.Lobby;
import static mindustry.Vars.*;

/** Vanilla layout, connectors, pan and zoom. Only the worker may spend or unlock. */
final class ResearchDialog extends mindustry.ui.dialogs.ResearchDialog {
    private final Table tip = new Table(Tex.button);
    private Rules seen;
    private Planet planet;
    private TechNode hovering;
    private ItemSeq stock = new ItemSeq();

    ResearchDialog() {
        Events.on(WorldLoadEvent.class, e -> stock = new ItemSeq());
        netClient.addPacketHandler(Research.STOCK, text -> {
            if (!state.rules.tags.containsKey(Lobby.SECTOR)) return;
            stock = Research.decode(text);
            if (isShown()) inventory();
        });
        setBackground(Styles.black);
        titleTable.clear();
        titleTable.button(t -> {
            t.image(Icon.tree).pad(10);
            t.label(() -> lastNode.localizedName() + "  ·  " + state.rules.tags.get(Lobby.TEAM, ""))
                .color(Pal.accent).padRight(16);
            t.image(Icon.downOpen).padRight(10);
        }, this::selectPlanet).name("ppvp-trees").minWidth(300f).height(52).row();
        titleTable.add("@ppvp.previewOnly").color(Pal.accent).visible(() -> planet != state.rules.planet);
        itemDisplay.visible(() -> planet == state.rules.planet);
        tip.touchable = Touchable.disabled;
        tip.margin(10);
        shown(() -> refresh(true));
        hidden(() -> hover(null));
        update(() -> {
            if (!net.client() || !state.isGame() || !state.rules.tags.containsKey(Lobby.TEAM)) hide();
            else if (seen != state.rules) refresh(false);
            view.setOrigin(Align.center);
            if (tip.parent != null) {
                float x = Core.input.mouseX() + 18f, y = Core.input.mouseY() - tip.getHeight();
                if (x + tip.getWidth() > getWidth()) x = Core.input.mouseX() - tip.getWidth() - 12f;
                tip.setPosition(Math.max(0, x), Mathf.clamp(y, 0, getHeight() - tip.getHeight()));
            }
        });
    }

    void open(Planet target) {
        if (!net.client() || !state.rules.tags.containsKey(Lobby.TEAM)) return;
        planet = target;
        show();
    }

    private void selectPlanet() {
        var select = new BaseDialog("@techtree.select");
        for (var p : new Planet[]{Planets.serpulo, Planets.erekir}) {
            select.cont.button(p.localizedName, p.techTree.icon(), Styles.flatTogglet, () -> {
                select.hide();
                if (planet == p) return;
                planet = p;
                hover(null);
                refresh(true);
            }).name("ppvp-tree-" + p.name).checked(b -> planet == p).size(300, 60).row();
        }
        select.addCloseButton();
        select.show();
    }

    // Never build the vanilla ItemSeq that removes inventory from personal campaign sectors.
    @Override public void rebuildItems() { items = new ItemSeq(); }

    private void inventory() {
        items = stock.copy();
        itemDisplay.rebuild(items);
    }

    private void refresh(boolean opening) {
        float x = view.panX, y = view.panY, scale = view.scaleX;
        seen = state.rules;
        rebuildTree(planet.techTree);
        // Keep the vanilla starting position and zoom. A live rules update keeps the
        // user's current view instead of snapping back to the root.
        if (!opening) {
            view.panX = x;
            view.panY = y;
            view.setScale(scale);
        }
        // Vanilla's multiplayer nodes are read-only. Replace just the node controls.
        view.clearChildren();
        for (var node : nodes) {
            var n = node.node;
            var b = new ImageButton(n.content.uiIcon, Styles.nodei);
            b.setDisabled(n.content == Blocks.interplanetaryAccelerator);
            b.visible(() -> node.visible);
            b.touchable(() -> node.visible ? Touchable.enabled : Touchable.disabled);
            b.name = "ppvp-pay-" + n.content.name;
            b.resizeImage(32f);
            b.setSize(nodeSize);
            b.hovered(() -> hover(n));
            b.exited(() -> { if (hovering == n) hover(null); });
            b.clicked(() -> {
                if (view.moved || n.content == Blocks.interplanetaryAccelerator) return;
                if (known(n.content)) ui.content.show(n.content);
                else if (canPay(n)) Call.serverPacketReliable(Research.REQUEST, n.content.name);
            });
            b.update(() -> {
                b.setPosition(node.x + view.panX + view.getWidth()/2f, node.y + view.panY + view.getHeight()/2f, Align.center);
                boolean known = known(n.content);
                b.getStyle().up = known ? Tex.buttonOver : canPay(n) ? Tex.button : Tex.buttonRed;
                b.getImage().setColor(known ? Color.white : Color.gray);
            });
            view.addChild(b);
        }
        inventory();
        hover(hovering);
    }

    private boolean known(UnlockableContent c) { return Research.initial(c) || seen.researched.contains(c); }

    private int remaining(TechNode node, ItemStack req) {
        return req.amount - Integer.parseInt(seen.tags.get(Research.PAID + node.content.name + "." + req.item.name, "0"));
    }

    private boolean canPay(TechNode node) {
        if (node.content == Blocks.interplanetaryAccelerator || planet != seen.planet ||
            Research.missing(node, this::known) != null || player.team().core() == null) return false;
        for (var req : node.requirements)
            if (remaining(node, req) > 0 && items.has(req.item)) return true;
        return node.requirements.length == 0;
    }

    private void hover(TechNode node) {
        hovering = node;
        tip.remove();
        tip.clearChildren();
        if (node == null) return;
        tip.defaults().left().pad(3);
        tip.add(node.content.localizedName).color(Pal.accent).row();
        if (node.content == Blocks.interplanetaryAccelerator) {
            tip.add("@ppvp.acceleratorDisabled").color(Pal.remove).row();
        } else if (known(node.content)) {
            tip.add("@ppvp.done").color(Color.lightGray).row();
        } else {
            var missing = Research.missing(node, this::known);
            if (missing != null) tip.add(Core.bundle.format("ppvp.need", missing.localizedName)).color(Pal.remove).row();
            if (node.requirements.length > 0 && planet == seen.planet) {
                tip.add("@ppvp.invest").color(Color.lightGray).row();
                for (var req : node.requirements) {
                    int left = remaining(node, req);
                    tip.label(() -> req.item.emoji() + " " + req.item.localizedName + "   " +
                        (left == 0 ? "[accent]✓" : items.get(req.item) + " / " + left)).row();
                }
            }
            if (missing == null && planet == seen.planet) tip.add("@ppvp.clickResearch").color(Pal.accent).row();
        }
        tip.pack();
        addChild(tip);
    }
}
