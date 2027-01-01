package dev.phonepal;

import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/** Saved to config/phonepal.json. The password is never stored, only the login token. */
public final class Config {
    public String server = "http://localhost:8765";
    public String username = "";
    public String token = "";
    public boolean shareAddress = true;
    public boolean invisible = false;

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("phonepal.json");
    }

    public static Config load() {
        try {
            if (Files.exists(file())) {
                Config c = new GsonBuilder().create().fromJson(Files.readString(file()), Config.class);
                if (c != null) return c;
            }
        } catch (IOException | RuntimeException e) {
            PhonePal.LOG.warn("Could not read phonepal.json", e);
        }
        return new Config();
    }

    public void save() {
        try {
            Files.writeString(file(), new GsonBuilder().setPrettyPrinting().create().toJson(this));
        } catch (IOException e) {
            PhonePal.LOG.warn("Could not save phonepal.json", e);
        }
    }
}
