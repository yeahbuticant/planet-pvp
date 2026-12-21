package planetpvp;

import arc.Events;
import arc.util.Log;
import mindustry.Vars;
import mindustry.game.EventType.ClientLoadEvent;
import mindustry.mod.Mod;
import planetpvp.ui.CampaignMenu;

public final class PlanetPvpMod extends Mod {
    @Override
    public void init() {
        if (Vars.headless || Vars.mobile) return;

        Events.on(ClientLoadEvent.class, event -> {
            if (!CampaignMenu.install(Vars.ui.menufrag.desktopButtons)) {
                Log.warn("[planet-pvp] Campaign menu unavailable. Leaving the menu unchanged.");
            }
        });
    }
}
