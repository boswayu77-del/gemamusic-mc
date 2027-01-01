package com.gemamusic.mc;

import com.gemamusic.mc.api.YtMusicApiClient;
import com.gemamusic.mc.audio.OpenAlMusicPlayer;
import com.gemamusic.mc.config.GemaConfig;
import com.gemamusic.mc.ui.GemaMusicScreen;
import com.gemamusic.mc.ui.NowPlayingHud;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class GemaMusicClient implements ClientModInitializer {
    public static final String MOD_ID = "gemamusicmc";
    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static YtMusicApiClient apiClient;
    private static OpenAlMusicPlayer player;

    private static KeyMapping openPlayerKey;
    private static KeyMapping playPauseKey;
    private static KeyMapping nextTrackKey;
    private static int bgmMuteTickCounter = 0;

    public static YtMusicApiClient getApiClient() {
        return apiClient;
    }

    public static OpenAlMusicPlayer getPlayer() {
        return player;
    }

    @Override
    public void onInitializeClient() {
        GemaConfig.load();
        apiClient = new YtMusicApiClient();
        player = new OpenAlMusicPlayer(apiClient);

        openPlayerKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "key.gemamusicmc.open_player",
            InputConstants.Type.KEYSYM,
            InputConstants.KEY_M,
            KeyMapping.Category.MISC
        ));

        playPauseKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "key.gemamusicmc.play_pause",
            InputConstants.Type.KEYSYM,
            InputConstants.KEY_P,
            KeyMapping.Category.MISC
        ));

        nextTrackKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "key.gemamusicmc.next_track",
            InputConstants.Type.KEYSYM,
            InputConstants.KEY_RBRACKET,
            KeyMapping.Category.MISC
        ));

        HudElementRegistry.addLast(
            Identifier.fromNamespaceAndPath(MOD_ID, "now_playing_hud"),
            NowPlayingHud::render
        );

        // Touch-friendly fallback for Zalith Launcher: type /gm in chat to open UI anytime
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommandManager.literal("gm").executes(ctx -> {
                Minecraft mc = Minecraft.getInstance();
                mc.execute(() -> mc.setScreen(new GemaMusicScreen()));
                return 1;
            }));
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            player.tickOnClientThread();
            while (openPlayerKey.consumeClick()) {
                client.setScreen(new GemaMusicScreen());
            }
            while (playPauseKey.consumeClick()) {
                player.togglePause();
            }
            while (nextTrackKey.consumeClick()) {
                player.nextTrack();
            }

            if (GemaConfig.get().autoMuteMinecraftMusic && player.isPlaying()) {
                bgmMuteTickCounter++;
                if (bgmMuteTickCounter >= 20) {
                    bgmMuteTickCounter = 0;
                    client.getMusicManager().stopPlaying();
                }
            }
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            if (player != null) {
                player.shutdown();
            }
        });

        LOGGER.info("GemaMusic MC v1.0.0+1.21.11 initialized (Zalith Launcher & PC OpenAL ready).");
    }
}
