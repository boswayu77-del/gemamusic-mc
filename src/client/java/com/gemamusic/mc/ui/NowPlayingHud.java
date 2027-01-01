package com.gemamusic.mc.ui;

import com.gemamusic.mc.GemaMusicClient;
import com.gemamusic.mc.audio.OpenAlMusicPlayer;
import com.gemamusic.mc.config.GemaConfig;
import com.gemamusic.mc.model.Track;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

public final class NowPlayingHud {
    private NowPlayingHud() {}

    public static void render(GuiGraphics graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui) {
            return;
        }
        if (!GemaConfig.get().showHud) {
            return;
        }
        OpenAlMusicPlayer player = GemaMusicClient.getPlayer();
        if (player == null) {
            return;
        }
        Track track = player.getCurrentTrack();
        OpenAlMusicPlayer.State state = player.getState();
        if (track == null || state == OpenAlMusicPlayer.State.IDLE) {
            return;
        }

        int x = 8;
        int y = 8;
        int width = 186;
        int height = 38;

        // Minimalist dark card with 1px border
        graphics.fill(x, y, x + width, y + height, 0xD90E1014);
        graphics.fill(x, y, x + width, y + 1, 0xFF2A3140);
        graphics.fill(x, y + height - 1, x + width, y + height, 0xFF2A3140);
        graphics.fill(x, y, x + 1, y + height, 0xFF2A3140);
        graphics.fill(x + width - 1, y, x + width, y + height, 0xFF2A3140);

        String badge = switch (state) {
            case PLAYING -> "PLAY";
            case PAUSED -> "PAUSE";
            case LOADING -> "LOAD";
            case ERROR -> "ERR";
            default -> "";
        };
        int badgeColor = (state == OpenAlMusicPlayer.State.PLAYING) ? 0xFF22C55E : 0xFFEAB308;

        String title = ellipsize(track.getTitle(), 22);
        String artist = ellipsize(track.getArtist(), 20);
        String timeStr = Track.formatDuration(player.getElapsedSeconds())
            + "/" + Track.formatDuration(player.getDurationSeconds());

        graphics.drawString(mc.font, badge, x + 6, y + 6, badgeColor, false);
        graphics.drawString(mc.font, title, x + 38, y + 6, 0xFFF3F4F6, false);
        graphics.drawString(mc.font, artist, x + 6, y + 18, 0xFF9CA3AF, false);
        graphics.drawString(mc.font, timeStr, x + width - mc.font.width(timeStr) - 6, y + 18, 0xFF9CA3AF, false);

        // Progress bar
        int barX = x + 6;
        int barY = y + height - 6;
        int barW = width - 12;
        graphics.fill(barX, barY, barX + barW, barY + 2, 0xFF262B36);
        long dur = player.getDurationSeconds();
        if (dur > 0L) {
            float ratio = Math.min(1.0f, (float) player.getElapsedSeconds() / (float) dur);
            int filled = (int) (barW * ratio);
            graphics.fill(barX, barY, barX + filled, barY + 2, 0xFF22C55E);
        }
    }

    private static String ellipsize(String text, int maxChars) {
        if (text == null) return "";
        if (text.length() <= maxChars) return text;
        return text.substring(0, Math.max(1, maxChars - 3)) + "...";
    }
}
