package planetpvp.ui;

import arc.Core;
import arc.Events;
import arc.input.KeyCode;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Table;
import arc.util.Threads;
import mindustry.Vars;
import mindustry.game.EventType.DisposeEvent;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;
import planetpvp.PlanetPvpMod;
import planetpvp.host.PlanetHost;
import planetpvp.host.MatchSave;

import java.io.*;
import java.nio.file.*;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Local administrator console. The game stays in this dialog while the supervisor runs. */
final class HostDialog extends BaseDialog {
    private static final String directorySetting = "ppvp-host-dir";
    private final Table invites = new Table();
    private final TextField folder = new TextField();
    private final TextField command = new TextField();
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private volatile Process process;
    private PrintWriter commands;
    private String status = "ppvp.offline";
    private boolean stopping, deleting;
    private int factionCount;

    HostDialog() {
        super("@ppvp.host");
        var hint = Vars.modDirectory.child("config/planet-pvp/host-dir.txt");
        String initial = hint.exists() ? hint.readString().trim() : Vars.dataDirectory.child("planet-data").absolutePath();
        folder.setText(Core.settings.getString(directorySetting, initial));
        folder.changed(() -> factionCount = 0);
        shown(() -> factionCount = 0);
        command.setMessageText(Core.bundle.get("ppvp.command"));
        command.keyDown(KeyCode.enter, this::submit);
        cont.pane(body -> {
            body.defaults().pad(4);
            body.label(() -> Core.bundle.get(status)).color(Pal.accent).name("ppvp-host-status").row();
            body.add("@ppvp.adminonly").color(Pal.lightishGray).row();
            body.table(line -> {
                line.add("@ppvp.folder").padRight(8);
                line.add(folder).growX().height(44).name("ppvp-folder");
            }).width(600).row();
            body.table(line -> {
                line.add("@ppvp.factions").left().growX();
                for (int count : new int[]{0, 2, 3, 4}) {
                    line.button(count == 0 ? "@ppvp.keepFactions" : String.valueOf(count), Styles.flatTogglet,
                            () -> factionCount = count)
                        .checked(b -> factionCount == count).disabled(b -> occupied())
                        .name("ppvp-factions-" + count).size(count == 0 ? 156 : 68, 42).padLeft(4);
                }
            }).width(600).row();
            body.add("@ppvp.factionsHint").color(Pal.lightishGray).wrap().width(600).row();
            body.add(invites).width(600).row();
            body.table(controls -> {
                controls.defaults().height(46).pad(3);
                action(controls, "@ppvp.status", "status");
                action(controls, "@ppvp.players", "players");
                action(controls, "@ppvp.save", "save");
            }).row();
            body.table(Styles.black8, box -> box.label(() -> String.join("\n", log))
                .wrap().width(574).left().pad(10)).width(600).minHeight(124).row();
            body.table(line -> {
                line.add(command).growX().height(44);
                line.button(Icon.right, this::submit).size(50, 44).disabled(b -> !active());
            }).width(600).row();
            body.button("@ppvp.deleteSave", Icon.trash, this::confirmDelete)
                .name("ppvp-delete-save").width(600).height(48).disabled(b -> occupied())
                .with(b -> b.getLabel().setColor(Pal.remove)).row();
        }).growX();
        buttons.defaults().size(184, 56).pad(4);
        buttons.button("@back", Icon.left, this::hide).disabled(b -> occupied()).name("ppvp-host-back");
        buttons.button("@ppvp.start", Icon.play, this::start).disabled(b -> occupied())
            .name("ppvp-host-start");
        buttons.button("@ppvp.stop", Icon.cancel, this::stop).disabled(b -> !active())
            .name("ppvp-host-stop");
        keyDown(KeyCode.escape, () -> { if (!occupied()) hide(); });
        Events.on(DisposeEvent.class, e -> shutdown());
    }

    private boolean active() { return process != null && !stopping; }
    private boolean occupied() { return process != null || deleting; }

    private void confirmDelete() {
        if (occupied()) return;
        try {
            Path path = Path.of(folder.getText().trim());
            if (!path.isAbsolute()) {
                Vars.ui.showInfo("@ppvp.absolute");
                return;
            }
            MatchSave save = MatchSave.inspect(path);
            if (save == null) {
                Vars.ui.showInfo("@ppvp.noSave");
                return;
            }
            var confirm = new BaseDialog("@ppvp.deleteSave");
            confirm.cont.add(save.root().toString().replace("[", "[[")).color(Pal.accent).wrap().width(500).pad(12).row();
            confirm.cont.add(Core.bundle.format("ppvp.deleteWarning", save.sectors())).wrap().width(500).pad(12).row();
            confirm.buttons.button("@cancel", Icon.left, confirm::hide).size(210, 54).name("ppvp-delete-cancel");
            confirm.buttons.button("@ppvp.deleteConfirm", Icon.trash, () -> {
                confirm.hide();
                delete(save);
            }).size(210, 54).name("ppvp-delete-confirm").with(b -> b.getLabel().setColor(Pal.remove));
            confirm.addCloseListener();
            confirm.show();
        } catch (Exception problem) {
            Vars.ui.showErrorMessage(Core.bundle.get("ppvp.invalidSave"));
        }
    }

    private void delete(MatchSave save) {
        if (occupied()) return;
        deleting = true;
        folder.setDisabled(true);
        status = "ppvp.deleting";
        Threads.daemon("ppvp-delete-save", () -> {
            try {
                save.delete();
                Core.app.post(() -> {
                    log.clear();
                    append(Core.bundle.get("ppvp.deleted"));
                });
            } catch (MatchSave.Busy e) {
                Core.app.post(() -> Vars.ui.showInfo("@ppvp.saveBusy"));
            } catch (MatchSave.Changed e) {
                Core.app.post(() -> Vars.ui.showInfo("@ppvp.saveChanged"));
            } catch (Exception e) {
                Core.app.post(() -> Vars.ui.showErrorMessage(Core.bundle.get("ppvp.deleteFailed") + "\n" + e));
            } finally {
                Core.app.post(() -> {
                    deleting = false;
                    folder.setDisabled(false);
                    status = "ppvp.offline";
                });
            }
        });
    }

    private void action(Table table, String title, String value) {
        table.button(title, () -> send(value)).width(194).disabled(b -> !active()).name("ppvp-host-" + value + "-button");
    }

    private void start() {
        if (occupied()) return;
        log.clear();
        invites.clear();
        try {
            Path data = Path.of(folder.getText().trim());
            if (!data.isAbsolute()) throw new IOException(Core.bundle.get("ppvp.absolute"));
            Path mod = Vars.mods.getMod(PlanetPvpMod.class).file.file().toPath().toAbsolutePath();
            Path game = Path.of(Vars.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path bin = Path.of(System.getProperty("java.home"), "bin");
            Path java = Files.exists(bin.resolve("javaw.exe")) ? bin.resolve("javaw.exe") : bin.resolve("java");
            Files.createDirectories(data);
            Process child = new ProcessBuilder(java.toString(), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
                "-cp", mod + File.pathSeparator + game, PlanetHost.class.getName(), data.toString(), "" + factionCount)
                .directory(data.toFile()).redirectErrorStream(true).start();
            process = child;
            commands = new PrintWriter(child.getOutputStream(), true, UTF_8);
            stopping = false;
            folder.setDisabled(true);
            status = "ppvp.starting";
            Threads.daemon("planet-host-console", () -> monitor(child, data));
        } catch (Exception problem) {
            status = "ppvp.error";
            append(problem.toString());
        }
    }

    private void monitor(Process child, Path data) {
        try (var input = child.inputReader(UTF_8)) {
            for (String line; (line = input.readLine()) != null;) {
                String text = line;
                Core.app.post(() -> {
                    if (process != child) return;
                    if (text.startsWith("Planet PvP |")) {
                        if (!stopping) status = "ppvp.online";
                        Core.settings.put(directorySetting, data.toString());
                    }
                    if (text.matches("[a-zA-Z0-9_-]+ [a-zA-Z0-9_-]+ \\[.*]")) {
                        String[] info = text.split(" ", 3);
                        invites.table(Styles.black6, t -> {
                            var color = switch (info[0]) {
                                case "blue" -> mindustry.game.Team.blue.color;
                                case "green" -> mindustry.game.Team.green.color;
                                case "purple" -> mindustry.game.Team.malis.color;
                                default -> Pal.accent;
                            };
                            t.add(info[0]).color(color).width(130).left().padLeft(10);
                            t.add(info[1]).growX().ellipsis(true).left();
                            t.button("@ppvp.copy", Icon.copySmall, () -> {
                                Core.app.setClipboardText(info[1]);
                                Vars.ui.showInfoFade("@ppvp.copied");
                            }).size(160, 42);
                        }).name("ppvp-invite-" + info[0]).growX().padBottom(3).row();
                    } else append(text);
                });
            }
        } catch (IOException e) {
            Core.app.post(() -> append(e.toString()));
        }
        int result = child.onExit().join().exitValue();
        Core.app.post(() -> {
            process = null;
            commands.close();
            stopping = false;
            folder.setDisabled(false);
            invites.clear();
            status = result == 0 ? "ppvp.offline" : "ppvp.error";
        });
    }

    private void append(String text) {
        if (log.size() == 6) log.removeFirst();
        log.addLast(text.replace("[", "[["));
    }

    private void submit() {
        String line = command.getText().trim();
        if (!active() || line.isEmpty()) return;
        command.setText("");
        if (line.equals("stop")) stop();
        else {
            if (line.equals("codes")) invites.clear();
            send(line);
        }
    }

    private void send(String line) { if (active()) commands.println(line); }

    private void stop() {
        if (!active()) return;
        status = "ppvp.stopping";
        send("stop");
        stopping = true;
    }

    private void shutdown() {
        Process child = process;
        if (child == null) return;
        stop();
        try { child.waitFor(10, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
