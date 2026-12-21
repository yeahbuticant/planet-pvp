package planetpvp.ui;

import arc.scene.style.Drawable;
import arc.struct.Seq;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.ui.dialogs.BaseDialog;
import mindustry.ui.fragments.MenuFragment.MenuButton;

public final class CampaignMenu extends BaseDialog {
    // Mindustry builds the Play submenu from these definitions each time it opens.
    public static boolean install(Seq<MenuButton> buttons) {
        if (buttons == null) return false;
        for (MenuButton play : buttons) {
            if (play == null || !"@play".equals(play.text) || play.submenu == null) continue;
            for (int i = 0; i < play.submenu.size; i++) {
                MenuButton original = play.submenu.get(i);
                if (original == null || !"@campaign".equals(original.text)) continue;
                if (original.submenu != null || original.runnable == null) return false;

                CampaignMenu chooser = new CampaignMenu(original.runnable);
                play.submenu.set(i, new MenuButton(original.text, original.icon, chooser::show));
                return true;
            }
        }
        return false;
    }

    private final PlanetPreview preview = new PlanetPreview(this::hide);

    private CampaignMenu(Runnable campaign) {
        super("@ppvp.mode");
        choice("campaign", Icon.play, () -> {
            hide();
            campaign.run();
        });
        choice("pvp", Icon.modePvp, () -> {
            if (Vars.mods.hasContentErrors()) {
                Vars.ui.showInfo("@mod.noerrorplay");
            } else {
                preview.show();
            }
        });
        addCloseButton();
    }

    private void choice(String key, Drawable icon, Runnable action) {
        cont.button(button -> {
            button.image(icon).size(38f).pad(16f).color(Pal.accent);
            button.table(text -> {
                text.left();
                text.add("@ppvp." + key).left().padBottom(6f).row();
                text.add("@ppvp." + key + ".hint").color(Pal.lightishGray).left();
            }).growX();
            button.image(Icon.rightOpenSmall).pad(14f);
        }, action).name("ppvp-" + key).size(448f, 92f).pad(4f).row();
    }
}
