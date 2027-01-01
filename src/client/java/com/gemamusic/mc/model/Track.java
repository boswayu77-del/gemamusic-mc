package com.gemamusic.mc.model;

import java.util.Objects;

public final class Track {
    private final String videoId;
    private final String title;
    private final String artist;
    private final long durationSeconds;
    private final String durationText;
    private final String thumbnailUrl;

    public Track(
        String videoId,
        String title,
        String artist,
        long durationSeconds,
        String durationText,
        String thumbnailUrl
    ) {
        this.videoId = Objects.requireNonNullElse(videoId, "").trim();
        this.title = sanitizeLabel(title, "Unknown Title");
        this.artist = sanitizeLabel(artist, "Unknown Artist");
        this.durationSeconds = Math.max(0L, durationSeconds);
        this.durationText = (durationText == null || durationText.isBlank())
            ? formatDuration(this.durationSeconds)
            : durationText.trim();
        this.thumbnailUrl = Objects.requireNonNullElse(thumbnailUrl, "").trim();
    }

    public String getVideoId() {
        return videoId;
    }

    public String getTitle() {
        return title;
    }

    public String getArtist() {
        return artist;
    }

    public long getDurationSeconds() {
        return durationSeconds;
    }

    public String getDurationText() {
        return durationText;
    }

    public String getThumbnailUrl() {
        return thumbnailUrl;
    }

    public static String formatDuration(long totalSeconds) {
        if (totalSeconds <= 0L) {
            return "--:--";
        }
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format("%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format("%02d:%02d", minutes, seconds);
    }

    public static long parseDurationSeconds(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        String cleaned = raw.trim();
        String[] parts = cleaned.split(":");
        if (parts.length < 2 || parts.length > 3) {
            return 0L;
        }
        long total = 0L;
        try {
            for (String part : parts) {
                long value = Long.parseLong(part.trim());
                if (value < 0L) {
                    return 0L;
                }
                total = total * 60L + value;
            }
            return total;
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static String sanitizeLabel(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }
}
