package com.gemamusic.mc.ui;

import com.gemamusic.mc.GemaMusicClient;
import com.gemamusic.mc.audio.OpenAlMusicPlayer;
import com.gemamusic.mc.config.GemaConfig;
import com.gemamusic.mc.model.Track;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Touch-friendly in-game YTMusic search and player screen designed for PC and Zalith Launcher.
 */
public final class GemaMusicScreen extends Screen {
    private static final int ROWS_PER_PAGE = 5;

    private static String lastQuery = "";
    private static List<Track> cachedResults = new ArrayList<>();

    private EditBox searchBox;
    private boolean showingQueue = false;
    private boolean searching = false;
    private int page = 0;
    private String searchNotice = "Ketik judul lagu atau artis lalu tekan Cari";

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;

    public GemaMusicScreen() {
        super(Component.literal("GemaMusic Player"));
    }

    @Override
    protected void init() {
        this.clearWidgets();

        this.panelW = Math.min(360, this.width - 16);
        this.panelH = Math.min(248, this.height - 16);
        this.panelX = (this.width - this.panelW) / 2;
        this.panelY = (this.height - this.panelH) / 2;

        // Top search bar + Cari + Tab toggle
        int topY = panelY + 24;
        int tabBtnW = 58;
        int searchBtnW = 46;
        int boxW = panelW - 16 - searchBtnW - tabBtnW - 8;

        this.searchBox = new EditBox(this.font, panelX + 8, topY, boxW, 20, Component.literal("Cari lagu"));
        this.searchBox.setMaxLength(120);
        this.searchBox.setValue(lastQuery);
        this.searchBox.setHint(Component.literal("Cari lagu di YTMusic..."));
        this.addRenderableWidget(this.searchBox);

        this.addRenderableWidget(
            Button.builder(Component.literal("Cari"), btn -> triggerSearch())
                .bounds(panelX + 8 + boxW + 4, topY, searchBtnW, 20)
                .build()
        );

        String tabLabel = showingQueue ? "Hasil" : "Antrean";
        this.addRenderableWidget(
            Button.builder(Component.literal(tabLabel), btn -> {
                showingQueue = !showingQueue;
                page = 0;
                rebuildScreen();
            }).bounds(panelX + panelW - 8 - tabBtnW, topY, tabBtnW, 20).build()
        );

        // Close button top-right
        this.addRenderableWidget(
            Button.builder(Component.literal("X"), btn -> this.onClose())
                .bounds(panelX + panelW - 24, panelY + 4, 18, 16)
                .build()
        );

        // Track list rows (large touch targets for Zalith Launcher)
        List<Track> activeList = showingQueue
            ? GemaMusicClient.getPlayer().getQueueSnapshot()
            : cachedResults;

        int listStartY = panelY + 50;
        int rowHeight = 24;
        int totalPages = Math.max(1, (activeList.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE);
        if (page >= totalPages) page = totalPages - 1;
        if (page < 0) page = 0;

        int startIdx = page * ROWS_PER_PAGE;
        for (int i = 0; i < ROWS_PER_PAGE; i++) {
            int idx = startIdx + i;
            if (idx >= activeList.size()) break;
            Track track = activeList.get(idx);
            int rowY = listStartY + i * rowHeight;

            int actionW = 24;
            int playW = panelW - 16 - actionW - 4;
            String rowText = formatRowLabel(track, playW - 10);

            this.addRenderableWidget(
                Button.builder(Component.literal(rowText), btn -> {
                    GemaMusicClient.getPlayer().playNow(track);
                }).bounds(panelX + 8, rowY, playW, 20).build()
            );

            if (showingQueue) {
                final int removeIdx = idx;
                this.addRenderableWidget(
                    Button.builder(Component.literal("-"), btn -> {
                        GemaMusicClient.getPlayer().removeFromQueue(removeIdx);
                        rebuildScreen();
                    }).bounds(panelX + 8 + playW + 4, rowY, actionW, 20).build()
                );
            } else {
                this.addRenderableWidget(
                    Button.builder(Component.literal("+"), btn -> {
                        GemaMusicClient.getPlayer().addToQueue(track);
                    }).bounds(panelX + 8 + playW + 4, rowY, actionW, 20).build()
                );
            }
        }

        // Pagination row
        int pageY = panelY + 172;
        this.addRenderableWidget(
            Button.builder(Component.literal("<"), btn -> {
                if (page > 0) {
                    page--;
                    rebuildScreen();
                }
            }).bounds(panelX + 8, pageY, 24, 18).build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal(">"), btn -> {
                if (page + 1 < totalPages) {
                    page++;
                    rebuildScreen();
                }
            }).bounds(panelX + 36, pageY, 24, 18).build()
        );

        // Quick toggles on pagination row
        GemaConfig cfg = GemaConfig.get();
        this.addRenderableWidget(
            Button.builder(Component.literal(cfg.loopTrack ? "Loop:ON" : "Loop:OFF"), btn -> {
                cfg.loopTrack = !cfg.loopTrack;
                GemaConfig.save();
                rebuildScreen();
            }).bounds(panelX + panelW - 186, pageY, 56, 18).build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal(cfg.showHud ? "HUD:ON" : "HUD:OFF"), btn -> {
                cfg.showHud = !cfg.showHud;
                GemaConfig.save();
                rebuildScreen();
            }).bounds(panelX + panelW - 126, pageY, 54, 18).build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal(cfg.autoMuteMinecraftMusic ? "BGM:OFF" : "BGM:ON"), btn -> {
                cfg.autoMuteMinecraftMusic = !cfg.autoMuteMinecraftMusic;
                GemaConfig.save();
                rebuildScreen();
            }).bounds(panelX + panelW - 68, pageY, 60, 18).build()
        );

        // Bottom playback transport controls
        int ctrlY = panelY + panelH - 26;
        int x = panelX + 8;
        this.addRenderableWidget(
            Button.builder(Component.literal("|<"), btn -> GemaMusicClient.getPlayer().previousTrack())
                .bounds(x, ctrlY, 28, 20).build()
        );
        x += 32;
        this.addRenderableWidget(
            Button.builder(Component.literal("Play/Pause"), btn -> GemaMusicClient.getPlayer().togglePause())
                .bounds(x, ctrlY, 72, 20).build()
        );
        x += 76;
        this.addRenderableWidget(
            Button.builder(Component.literal("Stop"), btn -> GemaMusicClient.getPlayer().stop())
                .bounds(x, ctrlY, 42, 20).build()
        );
        x += 46;
        this.addRenderableWidget(
            Button.builder(Component.literal(">|"), btn -> GemaMusicClient.getPlayer().nextTrack())
                .bounds(x, ctrlY, 28, 20).build()
        );

        // Volume - / +
        this.addRenderableWidget(
            Button.builder(Component.literal("Vol-"), btn -> adjustVolume(-0.10f))
                .bounds(panelX + panelW - 76, ctrlY, 32, 20).build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal("Vol+"), btn -> adjustVolume(0.10f))
                .bounds(panelX + panelW - 40, ctrlY, 32, 20).build()
        );
    }

    private void triggerSearch() {
        String query = searchBox != null ? searchBox.getValue().trim() : "";
        if (query.isEmpty()) {
            searchNotice = "Masukkan kata kunci lagu terlebih dahulu";
            return;
        }
        lastQuery = query;
        showingQueue = false;
        searching = true;
        searchNotice = "Mencari \"" + query + "\" di YTMusic...";

        CompletableFuture.supplyAsync(() -> GemaMusicClient.getApiClient().searchTracks(query, 20))
            .thenAccept(results -> {
                if (this.minecraft != null) {
                    this.minecraft.execute(() -> {
                        searching = false;
                        cachedResults = new ArrayList<>(results);
                        page = 0;
                        searchNotice = results.isEmpty()
                            ? "Lagu tidak ditemukan, coba kata kunci lain"
                            : "Ditemukan " + results.size() + " lagu";
                        rebuildScreen();
                    });
                }
            });
    }

    private void adjustVolume(float delta) {
        GemaConfig cfg = GemaConfig.get();
        cfg.volume = Math.max(0.0f, Math.min(1.0f, cfg.volume + delta));
        GemaConfig.save();
        GemaMusicClient.getPlayer().applyVolume(cfg.volume);
    }

    private void rebuildScreen() {
        if (this.minecraft != null) {
            this.init();
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Panel backdrop
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xEC0E1014);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + 1, 0xFF2A3140);
        graphics.fill(panelX, panelY + panelH - 1, panelX + panelW, panelY + panelH, 0xFF2A3140);
        graphics.fill(panelX, panelY, panelX + 1, panelY + panelH, 0xFF2A3140);
        graphics.fill(panelX + panelW - 1, panelY, panelX + panelW, panelY + panelH, 0xFF2A3140);

        // Header title
        String header = showingQueue ? "GemaMusic MC - Antrean" : "GemaMusic MC - YTMusic";
        graphics.drawString(this.font, header, panelX + 10, panelY + 8, 0xFFF3F4F6, false);

        // Empty list / searching notice
        List<Track> activeList = showingQueue
            ? GemaMusicClient.getPlayer().getQueueSnapshot()
            : cachedResults;
        if (activeList.isEmpty()) {
            String msg = showingQueue ? "Antrean masih kosong" : searchNotice;
            int msgW = this.font.width(msg);
            graphics.drawString(this.font, msg, panelX + (panelW - msgW) / 2, panelY + 104, 0xFF9CA3AF, false);
        }

        // Now playing status bar above transport controls
        OpenAlMusicPlayer player = GemaMusicClient.getPlayer();
        Track current = player.getCurrentTrack();
        int infoY = panelY + panelH - 48;
        String volText = "Vol " + Math.round(GemaConfig.get().volume * 100.0f) + "%";
        String nowText;
        if (player.getState() == OpenAlMusicPlayer.State.ERROR || player.getState() == OpenAlMusicPlayer.State.LOADING) {
            nowText = player.getStatusMessage();
        } else if (current != null && player.getState() != OpenAlMusicPlayer.State.IDLE) {
            String time = Track.formatDuration(player.getElapsedSeconds())
                + "/" + Track.formatDuration(player.getDurationSeconds());
            nowText = ellipsize(current.getTitle() + " - " + current.getArtist(), 36) + "  " + time;
        } else {
            nowText = searching ? searchNotice : player.getStatusMessage();
        }
        graphics.drawString(this.font, nowText, panelX + 8, infoY, 0xFFE5E7EB, false);
        graphics.drawString(this.font, volText, panelX + panelW - this.font.width(volText) - 8, infoY, 0xFF9CA3AF, false);

        // Progress bar
        int barX = panelX + 8;
        int barY = infoY + 12;
        int barW = panelW - 16;
        graphics.fill(barX, barY, barX + barW, barY + 3, 0xFF262B36);
        long dur = player.getDurationSeconds();
        if (current != null && dur > 0L) {
            float ratio = Math.min(1.0f, (float) player.getElapsedSeconds() / (float) dur);
            graphics.fill(barX, barY, barX + (int) (barW * ratio), barY + 3, 0xFF22C55E);
        }

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private String formatRowLabel(Track track, int maxPixelWidth) {
        String base = track.getTitle() + " - " + track.getArtist() + " [" + track.getDurationText() + "]";
        if (this.font.width(base) <= maxPixelWidth) {
            return base;
        }
        String suffix = " [" + track.getDurationText() + "]";
        int avail = Math.max(20, maxPixelWidth - this.font.width(suffix) - this.font.width("..."));
        String trimmed = this.font.plainSubstrByWidth(track.getTitle() + " - " + track.getArtist(), avail);
        return trimmed + "..." + suffix;
    }

    private static String ellipsize(String text, int maxChars) {
        if (text == null) return "";
        if (text.length() <= maxChars) return text;
        return text.substring(0, Math.max(1, maxChars - 3)) + "...";
    }
}
