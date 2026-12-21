package planetpvp.host;

import arc.ApplicationListener;
import arc.Core;
import arc.Settings;
import arc.files.Fi;
import arc.mock.*;
import arc.struct.Seq;
import arc.util.TaskQueue;
import arc.util.Time;
import mindustry.Vars;
import mindustry.core.*;
import mindustry.net.Net;
import mindustry.ui.Fonts;
import java.nio.file.Path;
import static mindustry.Vars.*;

/** Identical base content and game services for offline map preparation and live sectors. */
class HeadlessEngine extends MockApplication {
    final TaskQueue queue = new TaskQueue();
    final Seq<ApplicationListener> listeners = new Seq<>();
    private final Thread owner = Thread.currentThread();

    @Override public Seq<ApplicationListener> getListeners() { return listeners; }
    @Override public Thread getMainThread() { return owner; }
    @Override public void post(Runnable task) { queue.post(task); }

    Net.NetProvider networkProvider() { return platform.getNet(); }

    void initialize(Path config) {
        Core.app = this;
        Core.settings = new Settings();
        Core.files = new MockFiles();
        Core.graphics = new MockGraphics();
        Core.audio = new MockAudio();
        Core.input = new MockInput();
        Core.settings.setDataDirectory(new Fi(config.toFile()));
        headless = true;
        loadLocales = false;
        platform = new Platform() {};
        net = new Net(networkProvider());
        Vars.loadSettings();
        Vars.init();
        UI.loadColors();
        Fonts.loadContentIconsHeadless();
        content.createBaseContent();
        content.init();
        bases.load();
        addListener(new ApplicationListener() {
            public void update() { asyncCore.begin(); }
        });
        addListener(logic = new Logic());
        addListener(netServer = new NetServer());
        addListener(new ApplicationListener() {
            public void update() { asyncCore.end(); }
        });
        for (var listener : listeners) listener.init();
        Time.setDeltaProvider(() -> Math.min(Core.graphics.getDeltaTime() * 60f, maxDeltaServer));
    }
}
