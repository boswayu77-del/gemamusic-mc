package com.gemamusic.mc.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class GemaConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("gemamusicmc");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance()
        .getConfigDir()
        .resolve("gemamusicmc.json");

    private static GemaConfig instance = new GemaConfig();

    public float volume = 0.70f;
    public boolean showHud = true;
    public boolean autoMuteMinecraftMusic = true;
    public boolean loopTrack = false;
    public String customSearchUrl = "";
    public String customStreamUrl = "";
    public String customApiKeyHeader = "";
    public String customApiKeyValue = "";

    public static GemaConfig get() {
        return instance;
    }

    public static void load() {
        if (!Files.exists(CONFIG_PATH)) {
            save();
            return;
        }
        try {
            String raw = Files.readString(CONFIG_PATH, StandardCharsets.UTF_8);
            GemaConfig loaded = GSON.fromJson(raw, GemaConfig.class);
            if (loaded != null) {
                loaded.clamp();
                instance = loaded;
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to load gemamusicmc.json, using defaults: {}", e.getMessage());
        }
    }

    public static void save() {
        instance.clamp();
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Files.writeString(CONFIG_PATH, GSON.toJson(instance), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Failed to save gemamusicmc.json: {}", e.getMessage());
        }
    }

    public void clamp() {
        if (Float.isNaN(volume) || Float.isInfinite(volume)) {
            volume = 0.70f;
        }
        volume = Math.max(0.0f, Math.min(1.0f, volume));
        if (customSearchUrl == null) customSearchUrl = "";
        if (customStreamUrl == null) customStreamUrl = "";
        if (customApiKeyHeader == null) customApiKeyHeader = "";
        if (customApiKeyValue == null) customApiKeyValue = "";
    }
}
