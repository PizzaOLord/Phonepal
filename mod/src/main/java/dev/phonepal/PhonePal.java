package dev.phonepal;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.toast.SystemToast;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PhonePal implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("phonepal");
    private static final int SYNC_TICKS = 200; // 10 seconds

    public static final SocialApi API = new SocialApi();
    public static Config config;
    public static KeyBinding openKey;

    // Only touched on the client thread.
    public static SocialApi.Snapshot data = new SocialApi.Snapshot(List.of(), List.of());
    public static String error = "";
    public static boolean connected = false;
    private static final Set<String> onlineBefore = new HashSet<>();
    private static boolean syncing = false;
    private static int ticks = 0;
    private static int session = 0; // changes on login/logout so old replies are ignored

    @Override
    public void onInitializeClient() {
        config = Config.load();
        openKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.phonepal.open", GLFW.GLFW_KEY_O,
                KeyBinding.Category.create(Identifier.of("phonepal", "main"))));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openKey.wasPressed()) {
                if (client.currentScreen == null) client.setScreen(new PhoneScreen(null));
            }
            if (--ticks <= 0) {
                ticks = SYNC_TICKS;
                sync(client);
            }
        });

        // A phone button on the title, pause and multiplayer screens.
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (screen instanceof TitleScreen || screen instanceof GameMenuScreen || screen instanceof MultiplayerScreen) {
                Screens.getButtons(screen).add(ButtonWidget
                        .builder(Text.literal("📱 Social"), b -> client.setScreen(new PhoneScreen(screen)))
                        .dimensions(6, 6, 70, 20)
                        .build());
            }
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            if (config.token.isEmpty()) return;
            try {
                API.post(config.server, "offline", config.token, Map.of()).get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // The server marks us offline after 30 seconds anyway.
            }
        });
    }

    /** What we report: menu, world (singleplayer or LAN) or server. */
    private static Map<String, Object> status(MinecraftClient client) {
        String state = "menu";
        String address = "";
        if (client.world != null) {
            ServerInfo server = client.getCurrentServerEntry();
            if (client.isInSingleplayer() || (server != null && server.isLocal())) {
                state = "world";
            } else {
                state = "server";
                if (config.shareAddress && server != null && !server.isRealm()) address = server.address;
            }
        }
        return Map.of("state", state, "address", address, "invisible", config.invisible);
    }

    public static void sync(MinecraftClient client) {
        if (config.token.isEmpty() || syncing) return;
        syncing = true;
        int mine = session;
        API.post(config.server, "sync", config.token, status(client)).whenComplete((json, fail) -> client.execute(() -> {
            if (mine != session) return;
            syncing = false;
            if (fail != null) {
                connected = false;
                error = message(fail);
                if (isUnauthorized(fail)) logout(false);
                return;
            }
            SocialApi.Snapshot next = SocialApi.snapshot(json);
            notifyOnline(client, next);
            data = next;
            connected = true;
            error = "";
        }));
    }

    private static void notifyOnline(MinecraftClient client, SocialApi.Snapshot next) {
        for (SocialApi.Friend f : next.friends()) {
            if (f.online() && connected && !onlineBefore.contains(f.username())) {
                SystemToast.add(client.getToastManager(), SystemToast.Type.PERIODIC_NOTIFICATION,
                        Text.literal(f.username()), Text.literal("is now online"));
            }
        }
        onlineBefore.clear();
        next.friends().stream().filter(SocialApi.Friend::online).forEach(f -> onlineBefore.add(f.username()));
    }

    public static void login(String token, String username) {
        reset();
        config.token = token;
        config.username = username;
        config.save();
        ticks = 0;
    }

    public static void logout(boolean tellServer) {
        if (tellServer) API.post(config.server, "logout", config.token, Map.of());
        String why = error;
        reset();
        error = tellServer ? "" : why;
        config.token = "";
        config.save();
    }

    private static void reset() {
        session++;
        syncing = false;
        connected = false;
        error = "";
        onlineBefore.clear();
        data = new SocialApi.Snapshot(List.of(), List.of());
    }

    private static Throwable cause(Throwable t) {
        while (t.getCause() != null && !(t instanceof SocialApi.ApiException)) t = t.getCause();
        return t;
    }

    public static boolean isUnauthorized(Throwable t) {
        return cause(t) instanceof SocialApi.ApiException e && e.status == 401;
    }

    public static String message(Throwable t) {
        return cause(t) instanceof SocialApi.ApiException e ? e.getMessage() : "Can't reach server";
    }
}
