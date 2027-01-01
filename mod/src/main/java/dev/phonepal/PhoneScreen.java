package dev.phonepal;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;

/** The phone. Works over menus, worlds and servers and never pauses the game. */
public final class PhoneScreen extends Screen {
    private static final int W = 160;
    private static final int WHITE = 0xFFFFFFFF, GREY = 0xFF9A9AA8, GREEN = 0xFF4ADE80, RED = 0xFFF87171;
    private static final int CARD = 0xFF24242E, ACCENT = 0xFF6D5EF5;

    private enum Tab { FRIENDS, REQUESTS, SETTINGS }

    private record Hit(int x, int y, int w, int h, Runnable action) {
        boolean has(double mx, double my) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    }

    private final Screen parent;
    private final List<Hit> hits = new ArrayList<>();
    private Tab tab = Tab.FRIENDS;
    private String selected;      // friend whose details are open
    private boolean confirmRemove;
    private String notice = "";
    private boolean busy;
    private int scroll;
    private int left, top, h;
    private double mouseX, mouseY;

    // Kept as fields so text survives a window resize or tab switch.
    private String serverText = PhonePal.config.server;
    private String nameText = PhonePal.config.username;
    private String passText = "";
    private String addText = "";
    private TextFieldWidget serverField, nameField, passField, addField;
    private boolean builtLoggedIn;

    public PhoneScreen(Screen parent) {
        super(Text.literal("PhonePal"));
        this.parent = parent;
    }

    private static boolean loggedIn() { return !PhonePal.config.token.isEmpty(); }

    @Override
    protected void init() {
        h = Math.min(260, height - 8);
        left = (width - W) / 2;
        top = (height - h) / 2;
        builtLoggedIn = loggedIn();
        serverField = nameField = passField = addField = null;

        if (!loggedIn()) {
            if (nameText.isEmpty()) nameText = client.getSession().getUsername();
            serverField = field(top + 48, serverText, 200);
            nameField = field(top + 82, nameText, 16);
            passField = field(top + 116, passText, 100);
            passField.addFormatter((s, first) ->
                    OrderedText.styledForwardsVisitedString("*".repeat(s.length()), Style.EMPTY));
        } else if (tab == Tab.REQUESTS) {
            addField = field(top + 44, addText, 16);
        }
        PhonePal.sync(client);
    }

    private TextFieldWidget field(int y, String text, int max) {
        TextFieldWidget f = new TextFieldWidget(textRenderer, left + 12, y, W - 24, 18, Text.empty());
        f.setMaxLength(max);
        f.setText(text);
        return addDrawableChild(f);
    }

    private void remember() {
        if (serverField != null) serverText = serverField.getText().trim();
        if (nameField != null) nameText = nameField.getText().trim();
        if (passField != null) passText = passField.getText();
        if (addField != null) addText = addField.getText().trim();
    }

    private void rebuild() {
        remember();
        clearAndInit();
    }

    // ---- drawing ----

    @Override
    public void renderBackground(DrawContext g, int mx, int my, float delta) {
        g.fill(0, 0, width, height, 0x66000000);
        // Phone body, screen and notch.
        round(g, left - 5, top - 5, W + 10, h + 10, 0xFF050507);
        round(g, left, top, W, h, 0xFF15151C);
        g.fill(left + W / 2 - 22, top, left + W / 2 + 22, top + 7, 0xFF050507);
    }

    @Override
    public void render(DrawContext g, int mx, int my, float delta) {
        mouseX = mx;
        mouseY = my;
        if (builtLoggedIn != loggedIn()) rebuild(); // the server logged us out
        hits.clear();

        text(g, LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")), left + 8, top + 3, GREY);
        String net = !loggedIn() ? "" : PhonePal.connected ? "online" : "no signal";
        text(g, net, left + W - 8 - textRenderer.getWidth(net), top + 3, PhonePal.connected ? GREEN : RED);

        if (!loggedIn()) drawLogin(g);
        else {
            if (selected != null) drawDetails(g);
            else if (tab == Tab.FRIENDS) drawFriends(g);
            else if (tab == Tab.REQUESTS) drawRequests(g);
            else drawSettings(g);
            drawTabs(g);
        }

        String line = !notice.isEmpty() ? notice : PhonePal.error;
        int lineY = top + h - (loggedIn() ? 32 : 14);
        if (!line.isEmpty()) center(g, fit(line, W - 12), lineY, 0xFFFBBF24);

        super.render(g, mx, my, delta); // text fields on top
    }

    private void drawLogin(DrawContext g) {
        center(g, "PhonePal", top + 18, WHITE);
        text(g, "Friend server", left + 12, top + 38, GREY);
        text(g, "Name", left + 12, top + 72, GREY);
        text(g, "Password (new one, not MC)", left + 12, top + 106, GREY);
        button(g, left + 12, top + 142, 66, 18, "Log in", ACCENT, () -> auth("login"));
        button(g, left + W - 78, top + 142, 66, 18, "Sign up", CARD, () -> auth("register"));
    }

    private void drawFriends(DrawContext g) {
        text(g, "Friends", left + 10, top + 18, WHITE);
        List<SocialApi.Friend> list = new ArrayList<>(PhonePal.data.friends());
        list.sort(Comparator.comparing((SocialApi.Friend f) -> !f.online())
                .thenComparing(SocialApi.Friend::username, String.CASE_INSENSITIVE_ORDER));
        if (list.isEmpty()) {
            center(g, "No friends yet", top + 60, GREY);
            center(g, "Add one in Requests", top + 72, GREY);
            return;
        }
        int rows = Math.max(1, (h - 66) / 28);
        scroll = Math.max(0, Math.min(scroll, list.size() - rows));
        for (int i = 0; i < rows && scroll + i < list.size(); i++) {
            SocialApi.Friend f = list.get(scroll + i);
            int y = top + 30 + i * 28;
            card(g, left + 6, y, W - 12, 26);
            dot(g, left + 12, y + 6, f.online());
            text(g, f.username(), left + 22, y + 4, WHITE);
            text(g, fit(describe(f), W - 36), left + 22, y + 15, f.online() ? GREEN : GREY);
            hits.add(new Hit(left + 6, y, W - 12, 26, () -> {
                selected = f.username();
                confirmRemove = false;
                notice = "";
            }));
        }
    }

    private static String describe(SocialApi.Friend f) {
        if (!f.online()) return "Offline";
        return switch (f.state()) {
            case "world" -> "In a world";
            case "server" -> f.address().isEmpty() ? "On a server" : "On " + f.address();
            default -> "Online";
        };
    }

    private void drawDetails(DrawContext g) {
        SocialApi.Friend f = PhonePal.data.friends().stream()
                .filter(x -> x.username().equals(selected)).findFirst().orElse(null);
        if (f == null) {
            selected = null;
            return;
        }
        button(g, left + 6, top + 14, 40, 14, "< Back", CARD, () -> selected = null);
        center(g, f.username(), top + 36, WHITE);
        String status = !f.online() ? "Offline" : switch (f.state()) {
            case "world" -> "In a world";
            case "server" -> "Playing on a server";
            default -> "Online";
        };
        center(g, status, top + 50, f.online() ? GREEN : GREY);

        int y = top + 66;
        if (f.online() && f.state().equals("server")) {
            if (f.address().isEmpty()) {
                center(g, "IP is hidden", y, GREY);
                y += 14;
            } else {
                center(g, fit(f.address(), W - 12), y, WHITE);
                y += 14;
                button(g, left + 12, y, W - 24, 18, "Copy IP", CARD, () -> {
                    client.keyboard.setClipboard(f.address());
                    notice = "Copied!";
                });
                y += 22;
                if (client.world == null) {
                    button(g, left + 12, y, W - 24, 18, "Join", ACCENT, () -> join(f.address()));
                    y += 22;
                } else {
                    center(g, "Leave your game to join", y + 2, GREY);
                    y += 16;
                }
            }
        }
        button(g, left + 12, y + 4, W - 24, 18, confirmRemove ? "Tap again to remove" : "Remove friend", 0xFF5B2330, () -> {
            if (!confirmRemove) {
                confirmRemove = true;
                return;
            }
            friendAction("friends/remove", f.username());
            selected = null;
        });
    }

    private void drawRequests(DrawContext g) {
        text(g, "Add friend", left + 10, top + 18, WHITE);
        text(g, "Their PhonePal name", left + 12, top + 32, GREY);
        button(g, left + 12, top + 66, W - 24, 16, "Send request", ACCENT, () -> {
            remember();
            if (addText.isEmpty()) return;
            friendAction("friends/add", addText);
            addText = "";
            addField.setText("");
        });
        List<String> requests = PhonePal.data.requests();
        text(g, "Requests (" + requests.size() + ")", left + 10, top + 90, WHITE);
        int rows = Math.max(1, (h - 136) / 22);
        scroll = Math.max(0, Math.min(scroll, requests.size() - rows));
        for (int i = 0; i < rows && scroll + i < requests.size(); i++) {
            String name = requests.get(scroll + i);
            int y = top + 102 + i * 22;
            card(g, left + 6, y, W - 12, 20);
            text(g, fit(name, W - 64), left + 12, y + 6, WHITE);
            button(g, left + W - 48, y + 2, 18, 16, "✔", 0xFF1F6F43, () -> friendAction("friends/accept", name));
            button(g, left + W - 28, y + 2, 18, 16, "✖", 0xFF5B2330, () -> friendAction("friends/remove", name));
        }
    }

    private void drawSettings(DrawContext g) {
        Config c = PhonePal.config;
        text(g, "Settings", left + 10, top + 18, WHITE);
        center(g, "Signed in as " + c.username, top + 34, GREY);
        button(g, left + 12, top + 48, W - 24, 18, "Share server IP: " + onOff(c.shareAddress), CARD, () -> {
            c.shareAddress = !c.shareAddress;
            changed();
        });
        button(g, left + 12, top + 70, W - 24, 18, "Appear offline: " + onOff(c.invisible), CARD, () -> {
            c.invisible = !c.invisible;
            changed();
        });
        button(g, left + 12, top + 100, W - 24, 18, "Log out", 0xFF5B2330, () -> {
            PhonePal.logout(true);
            passText = "";
            tab = Tab.FRIENDS;
        });
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

    private void changed() {
        PhonePal.config.save();
        PhonePal.sync(client);
    }

    private void drawTabs(DrawContext g) {
        int y = top + h - 20;
        int w = (W - 8) / 3;
        int n = PhonePal.data.requests().size();
        String[] labels = {"Friends", n > 0 ? "Req (" + n + ")" : "Requests", "Settings"};
        for (Tab t : Tab.values()) {
            button(g, left + 4 + t.ordinal() * w, y, w - 1, 16, labels[t.ordinal()], t == tab ? ACCENT : CARD, () -> {
                remember();
                tab = t;
                selected = null;
                notice = "";
                scroll = 0;
                clearAndInit();
            });
        }
    }

    private void button(DrawContext g, int x, int y, int w, int bh, String label, int color, Runnable action) {
        Hit hit = new Hit(x, y, w, bh, action);
        round(g, x, y, w, bh, color);
        if (hit.has(mouseX, mouseY)) round(g, x, y, w, bh, 0x30FFFFFF);
        center(g, fit(label, w - 2), x + w / 2, y + (bh - 8) / 2, WHITE);
        hits.add(hit);
    }

    private void card(DrawContext g, int x, int y, int w, int ch) {
        round(g, x, y, w, ch, mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + ch ? 0xFF33333F : CARD);
    }

    private static void round(DrawContext g, int x, int y, int w, int rh, int color) {
        g.fill(x + 2, y, x + w - 2, y + 1, color);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, color);
        g.fill(x, y + 2, x + w, y + rh - 2, color);
        g.fill(x + 1, y + rh - 2, x + w - 1, y + rh - 1, color);
        g.fill(x + 2, y + rh - 1, x + w - 2, y + rh, color);
    }

    private static void dot(DrawContext g, int x, int y, boolean online) {
        round(g, x, y, 6, 6, online ? GREEN : 0xFF55555F);
    }

    private void text(DrawContext g, String s, int x, int y, int color) {
        g.drawText(textRenderer, s, x, y, color, false);
    }

    private void center(DrawContext g, String s, int y, int color) {
        center(g, s, left + W / 2, y, color);
    }

    private void center(DrawContext g, String s, int cx, int y, int color) {
        text(g, s, cx - textRenderer.getWidth(s) / 2, y, color);
    }

    private String fit(String s, int max) {
        return textRenderer.getWidth(s) <= max ? s
                : textRenderer.trimToWidth(s, max - textRenderer.getWidth("..")) + "..";
    }

    // ---- actions ----

    private void auth(String path) {
        remember();
        if (busy) return;
        busy = true;
        notice = "Connecting...";
        String server = serverText;
        PhonePal.API.post(server, path, null, Map.of("username", nameText, "password", passText))
                .whenComplete((json, fail) -> client.execute(() -> {
                    busy = false;
                    if (fail != null) {
                        notice = PhonePal.message(fail);
                        return;
                    }
                    notice = "";
                    passText = "";
                    PhonePal.config.server = server;
                    PhonePal.login(json.get("token").getAsString(), json.get("username").getAsString());
                    if (client.currentScreen == this) clearAndInit();
                }));
    }

    private void friendAction(String path, String username) {
        PhonePal.API.post(PhonePal.config.server, path, PhonePal.config.token, Map.of("username", username))
                .whenComplete((json, fail) -> client.execute(() -> {
                    notice = fail != null ? PhonePal.message(fail) : json.get("message").getAsString();
                    PhonePal.sync(client);
                }));
    }

    private void join(String address) {
        if (!ServerAddress.isValid(address)) {
            notice = "Bad server address";
            return;
        }
        ServerInfo info = new ServerInfo("Friend's server", address, ServerInfo.ServerType.OTHER);
        ConnectScreen.connect(new TitleScreen(), client, ServerAddress.parse(address), info, false, null);
    }

    // ---- input ----

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        if (click.button() == 0) {
            for (Hit hit : List.copyOf(hits)) {
                if (hit.has(mouseX, mouseY)) {
                    hit.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(click, doubled);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        scroll = Math.max(0, scroll - (int) Math.signum(vertical));
        return true;
    }

    @Override
    public boolean keyPressed(KeyInput input) {
        boolean typing = getFocused() instanceof TextFieldWidget;
        if (!typing && PhonePal.openKey.matchesKey(input)) {
            close();
            return true;
        }
        return super.keyPressed(input);
    }

    @Override
    public boolean shouldPause() { return false; }

    @Override
    public void close() { client.setScreen(parent); }
}
