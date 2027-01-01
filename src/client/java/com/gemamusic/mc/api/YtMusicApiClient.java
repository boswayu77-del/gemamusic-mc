package com.gemamusic.mc.api;

import com.gemamusic.mc.config.GemaConfig;
import com.gemamusic.mc.model.Track;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class YtMusicApiClient {
    private static final Logger LOGGER = LoggerFactory.getLogger("gemamusicmc");
    private static final Pattern VIDEO_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{6,32}$");
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;

    private static final String YTMUSIC_SEARCH_URL =
        "https://music.youtube.com/youtubei/v1/search?prettyPrint=false";
    private static final String YT_SEARCH_URL =
        "https://www.youtube.com/youtubei/v1/search?prettyPrint=false";
    private static final String YT_PLAYER_URL =
        "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";

    private static final String UA_WEB_REMIX =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String UA_ANDROID_VR =
        "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
    private static final String UA_ANDROID =
        "com.google.android.youtube/21.26.364 (Linux; U; Android 14; en_US) gzip";
    private static final String UA_VISIONOS =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15";

    private static final String[] PIPED_INSTANCES = new String[] {
        "https://pipedapi.kavin.rocks",
        "https://api.piped.private.coffee",
        "https://pipedapi.adminforge.de"
    };

    public enum AudioFormat {
        WEBM_OPUS,
        MP3
    }

    public record ResolvedStream(
        String url,
        AudioFormat format,
        String userAgent,
        long durationSeconds
    ) {}

    private final HttpClient http;

    public YtMusicApiClient() {
        this.http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(12))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    }

    public List<Track> searchTracks(String rawQuery, int limit) {
        String query = sanitizeQuery(rawQuery);
        if (query.isEmpty()) {
            return List.of();
        }
        int cappedLimit = Math.max(1, Math.min(25, limit));

        GemaConfig cfg = GemaConfig.get();
        if (!cfg.customSearchUrl.isBlank()) {
            List<Track> custom = searchViaCustomApi(cfg, query, cappedLimit);
            if (!custom.isEmpty()) {
                return custom;
            }
        }

        List<Track> ytMusicResults = searchViaYtMusicInnerTube(query, cappedLimit);
        if (!ytMusicResults.isEmpty()) {
            return ytMusicResults;
        }

        List<Track> ytAndroidResults = searchViaYoutubeAndroid(query, cappedLimit);
        if (!ytAndroidResults.isEmpty()) {
            return ytAndroidResults;
        }

        return searchViaPiped(query, cappedLimit);
    }

    public ResolvedStream resolveAudioStream(String videoId) {
        if (videoId == null || !VIDEO_ID_PATTERN.matcher(videoId).matches()) {
            return null;
        }

        GemaConfig cfg = GemaConfig.get();
        if (!cfg.customStreamUrl.isBlank()) {
            ResolvedStream custom = resolveViaCustomApi(cfg, videoId);
            if (custom != null) {
                return custom;
            }
        }

        // GemaMusic v28/v2.3 full-length resolver chain (Opus WebM prioritized for pure-Java Concentus)
        ResolvedStream vr = resolveViaInnerTubePlayer(
            videoId, "ANDROID_VR", "1.60.19", "Android", "12L", 32, UA_ANDROID_VR
        );
        if (vr != null) {
            return vr;
        }

        ResolvedStream android = resolveViaInnerTubePlayer(
            videoId, "ANDROID", "21.26.364", "Android", "14", 34, UA_ANDROID
        );
        if (android != null) {
            return android;
        }

        ResolvedStream visionOs = resolveViaInnerTubePlayer(
            videoId, "VISIONOS", "1.02", "visionOS", "26.5.23O471", 0, UA_VISIONOS
        );
        if (visionOs != null) {
            return visionOs;
        }

        return resolveViaPiped(videoId);
    }

    private List<Track> searchViaYtMusicInnerTube(String query, int limit) {
        try {
            JsonObject client = new JsonObject();
            client.addProperty("clientName", "WEB_REMIX");
            client.addProperty("clientVersion", "1.20250101.01.00");
            client.addProperty("hl", "en");
            client.addProperty("gl", "ID");

            JsonObject context = new JsonObject();
            context.add("client", client);

            JsonObject body = new JsonObject();
            body.add("context", context);
            body.addProperty("query", query);
            body.addProperty("params", "EgWKAQIIAWoMEAMQBBAJEAoQBRAV");

            String response = postJson(YTMUSIC_SEARCH_URL, body.toString(), UA_WEB_REMIX, "https://music.youtube.com");
            if (response == null) {
                return List.of();
            }

            JsonElement root = JsonParser.parseString(response);
            Map<String, Track> found = new LinkedHashMap<>();
            collectYtMusicRenderers(root, found, limit);
            return new ArrayList<>(found.values());
        } catch (Exception e) {
            LOGGER.debug("YTMusic InnerTube search failed: {}", e.getMessage());
            return List.of();
        }
    }

    private List<Track> searchViaYoutubeAndroid(String query, int limit) {
        try {
            JsonObject client = new JsonObject();
            client.addProperty("clientName", "ANDROID");
            client.addProperty("clientVersion", "21.26.364");
            client.addProperty("androidSdkVersion", 34);
            client.addProperty("hl", "en");
            client.addProperty("gl", "ID");

            JsonObject context = new JsonObject();
            context.add("client", client);

            JsonObject body = new JsonObject();
            body.add("context", context);
            body.addProperty("query", query + " official audio");

            String response = postJson(YT_SEARCH_URL, body.toString(), UA_ANDROID, null);
            if (response == null) {
                return List.of();
            }

            JsonElement root = JsonParser.parseString(response);
            Map<String, Track> found = new LinkedHashMap<>();
            collectVideoRenderers(root, found, limit);
            return new ArrayList<>(found.values());
        } catch (Exception e) {
            LOGGER.debug("YouTube Android search failed: {}", e.getMessage());
            return List.of();
        }
    }

    private List<Track> searchViaPiped(String query, int limit) {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        for (String base : PIPED_INSTANCES) {
            try {
                String url = base + "/search?q=" + encoded + "&filter=music_songs";
                String response = getJson(url, UA_WEB_REMIX, null, null);
                if (response == null) {
                    continue;
                }
                JsonObject obj = JsonParser.parseString(response).getAsJsonObject();
                JsonArray items = obj.has("items") && obj.get("items").isJsonArray()
                    ? obj.getAsJsonArray("items")
                    : null;
                if (items == null) {
                    continue;
                }
                List<Track> list = new ArrayList<>();
                for (JsonElement el : items) {
                    if (list.size() >= limit) break;
                    if (!el.isJsonObject()) continue;
                    JsonObject item = el.getAsJsonObject();
                    String itemUrl = getString(item, "url");
                    String videoId = extractVideoIdFromUrl(itemUrl);
                    if (videoId == null) continue;
                    String title = getString(item, "title");
                    String artist = getString(item, "uploaderName");
                    long dur = getLong(item, "duration");
                    String thumb = getString(item, "thumbnail");
                    list.add(new Track(videoId, title, artist, dur, Track.formatDuration(dur), thumb));
                }
                if (!list.isEmpty()) {
                    return list;
                }
            } catch (Exception ignored) {
            }
        }
        return List.of();
    }

    private List<Track> searchViaCustomApi(GemaConfig cfg, String query, int limit) {
        try {
            String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
            String url = cfg.customSearchUrl.contains("{query}")
                ? cfg.customSearchUrl.replace("{query}", encoded)
                : cfg.customSearchUrl + (cfg.customSearchUrl.contains("?") ? "&q=" : "?q=") + encoded;
            if (!isSafeHttpUrl(url)) {
                return List.of();
            }
            String response = getJson(url, UA_WEB_REMIX, cfg.customApiKeyHeader, cfg.customApiKeyValue);
            if (response == null) {
                return List.of();
            }
            JsonElement root = JsonParser.parseString(response);
            JsonArray arr = null;
            if (root.isJsonArray()) {
                arr = root.getAsJsonArray();
            } else if (root.isJsonObject()) {
                JsonObject o = root.getAsJsonObject();
                for (String key : new String[] {"items", "results", "data", "tracks"}) {
                    if (o.has(key) && o.get(key).isJsonArray()) {
                        arr = o.getAsJsonArray(key);
                        break;
                    }
                }
            }
            if (arr == null) {
                return List.of();
            }
            List<Track> tracks = new ArrayList<>();
            for (JsonElement el : arr) {
                if (tracks.size() >= limit) break;
                if (!el.isJsonObject()) continue;
                JsonObject item = el.getAsJsonObject();
                String videoId = firstNonEmpty(item, "videoId", "id", "video_id");
                if (videoId == null || !VIDEO_ID_PATTERN.matcher(videoId).matches()) continue;
                String title = firstNonEmpty(item, "title", "name");
                String artist = firstNonEmpty(item, "artist", "author", "uploader", "channel");
                long dur = getLong(item, "durationSeconds");
                if (dur <= 0L) dur = getLong(item, "duration");
                String durText = firstNonEmpty(item, "durationText", "duration_text");
                if (dur <= 0L && durText != null) dur = Track.parseDurationSeconds(durText);
                String thumb = firstNonEmpty(item, "thumbnail", "thumbnailUrl", "artwork");
                tracks.add(new Track(videoId, title, artist, dur, durText, thumb));
            }
            return tracks;
        } catch (Exception e) {
            LOGGER.debug("Custom search API failed: {}", e.getMessage());
            return List.of();
        }
    }

    private ResolvedStream resolveViaInnerTubePlayer(
        String videoId,
        String clientName,
        String clientVersion,
        String osName,
        String osVersion,
        int androidSdkVersion,
        String userAgent
    ) {
        try {
            JsonObject client = new JsonObject();
            client.addProperty("clientName", clientName);
            client.addProperty("clientVersion", clientVersion);
            client.addProperty("osName", osName);
            client.addProperty("osVersion", osVersion);
            if (androidSdkVersion > 0) {
                client.addProperty("androidSdkVersion", androidSdkVersion);
            }
            client.addProperty("hl", "en");
            client.addProperty("gl", "ID");

            JsonObject context = new JsonObject();
            context.add("client", client);

            JsonObject body = new JsonObject();
            body.add("context", context);
            body.addProperty("videoId", videoId);
            body.addProperty("contentCheckOk", true);
            body.addProperty("racyCheckOk", true);

            String response = postJson(YT_PLAYER_URL, body.toString(), userAgent, null);
            if (response == null) {
                return null;
            }
            JsonObject root = JsonParser.parseString(response).getAsJsonObject();
            if (!root.has("streamingData") || !root.get("streamingData").isJsonObject()) {
                return null;
            }
            JsonObject streamingData = root.getAsJsonObject("streamingData");
            long durationSec = 0L;
            if (root.has("videoDetails") && root.get("videoDetails").isJsonObject()) {
                durationSec = getLong(root.getAsJsonObject("videoDetails"), "lengthSeconds");
            }

            if (!streamingData.has("adaptiveFormats") || !streamingData.get("adaptiveFormats").isJsonArray()) {
                return null;
            }

            String bestUrl = null;
            int bestBitrate = -1;
            AudioFormat bestFormat = AudioFormat.WEBM_OPUS;

            for (JsonElement el : streamingData.getAsJsonArray("adaptiveFormats")) {
                if (!el.isJsonObject()) continue;
                JsonObject fmt = el.getAsJsonObject();
                String mime = getString(fmt, "mimeType").toLowerCase(Locale.ROOT);
                String url = getString(fmt, "url");
                if (url.isEmpty() || !isSafeHttpUrl(url)) continue;

                int bitrate = (int) getLong(fmt, "bitrate");
                if (mime.contains("audio/webm") && mime.contains("opus")) {
                    if (bitrate > bestBitrate) {
                        bestBitrate = bitrate;
                        bestUrl = url;
                        bestFormat = AudioFormat.WEBM_OPUS;
                    }
                } else if (mime.contains("audio/mpeg") && bestUrl == null) {
                    bestBitrate = bitrate;
                    bestUrl = url;
                    bestFormat = AudioFormat.MP3;
                }
            }

            if (bestUrl != null) {
                return new ResolvedStream(bestUrl, bestFormat, userAgent, durationSec);
            }
        } catch (Exception e) {
            LOGGER.debug("InnerTube {} resolve failed: {}", clientName, e.getMessage());
        }
        return null;
    }

    private ResolvedStream resolveViaPiped(String videoId) {
        for (String base : PIPED_INSTANCES) {
            try {
                String url = base + "/streams/" + videoId;
                String response = getJson(url, UA_WEB_REMIX, null, null);
                if (response == null) continue;
                JsonObject obj = JsonParser.parseString(response).getAsJsonObject();
                long dur = getLong(obj, "duration");
                if (!obj.has("audioStreams") || !obj.get("audioStreams").isJsonArray()) continue;

                String bestUrl = null;
                int bestBitrate = -1;
                AudioFormat bestFormat = AudioFormat.WEBM_OPUS;

                for (JsonElement el : obj.getAsJsonArray("audioStreams")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject s = el.getAsJsonObject();
                    String sUrl = getString(s, "url");
                    if (sUrl.isEmpty() || !isSafeHttpUrl(sUrl)) continue;
                    String mime = getString(s, "mimeType").toLowerCase(Locale.ROOT);
                    String codec = getString(s, "codec").toLowerCase(Locale.ROOT);
                    int bitrate = (int) getLong(s, "bitrate");
                    if ((mime.contains("webm") || codec.contains("opus")) && bitrate > bestBitrate) {
                        bestBitrate = bitrate;
                        bestUrl = sUrl;
                        bestFormat = AudioFormat.WEBM_OPUS;
                    } else if (mime.contains("mpeg") && bestUrl == null) {
                        bestBitrate = bitrate;
                        bestUrl = sUrl;
                        bestFormat = AudioFormat.MP3;
                    }
                }
                if (bestUrl != null) {
                    return new ResolvedStream(bestUrl, bestFormat, UA_WEB_REMIX, dur);
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private ResolvedStream resolveViaCustomApi(GemaConfig cfg, String videoId) {
        try {
            String url = cfg.customStreamUrl.contains("{id}")
                ? cfg.customStreamUrl.replace("{id}", videoId)
                : cfg.customStreamUrl + (cfg.customStreamUrl.contains("?") ? "&id=" : "?id=") + videoId;
            if (!isSafeHttpUrl(url)) {
                return null;
            }
            String response = getJson(url, UA_WEB_REMIX, cfg.customApiKeyHeader, cfg.customApiKeyValue);
            if (response == null) return null;
            JsonObject obj = JsonParser.parseString(response).getAsJsonObject();
            String streamUrl = firstNonEmpty(obj, "url", "audioUrl", "streamUrl", "stream");
            if (streamUrl == null || !isSafeHttpUrl(streamUrl)) return null;
            String mime = firstNonEmpty(obj, "mimeType", "format", "type");
            AudioFormat fmt = (mime != null && mime.toLowerCase(Locale.ROOT).contains("mp3"))
                || streamUrl.toLowerCase(Locale.ROOT).contains(".mp3")
                ? AudioFormat.MP3
                : AudioFormat.WEBM_OPUS;
            long dur = getLong(obj, "duration");
            return new ResolvedStream(streamUrl, fmt, UA_WEB_REMIX, dur);
        } catch (Exception e) {
            LOGGER.debug("Custom stream API failed: {}", e.getMessage());
            return null;
        }
    }

    private void collectYtMusicRenderers(JsonElement node, Map<String, Track> out, int limit) {
        if (node == null || out.size() >= limit) return;
        if (node.isJsonObject()) {
            JsonObject obj = node.getAsJsonObject();
            if (obj.has("musicResponsiveListItemRenderer") && obj.get("musicResponsiveListItemRenderer").isJsonObject()) {
                Track track = parseMusicResponsiveItem(obj.getAsJsonObject("musicResponsiveListItemRenderer"));
                if (track != null && !track.getVideoId().isEmpty()) {
                    out.putIfAbsent(track.getVideoId(), track);
                }
            }
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                if (out.size() >= limit) return;
                collectYtMusicRenderers(entry.getValue(), out, limit);
            }
        } else if (node.isJsonArray()) {
            for (JsonElement child : node.getAsJsonArray()) {
                if (out.size() >= limit) return;
                collectYtMusicRenderers(child, out, limit);
            }
        }
    }

    private Track parseMusicResponsiveItem(JsonObject renderer) {
        String videoId = findFirstVideoId(renderer);
        if (videoId == null || !VIDEO_ID_PATTERN.matcher(videoId).matches()) {
            return null;
        }
        String title = "";
        String artist = "";
        String durationText = "";

        if (renderer.has("flexColumns") && renderer.get("flexColumns").isJsonArray()) {
            JsonArray cols = renderer.getAsJsonArray("flexColumns");
            if (!cols.isEmpty()) {
                title = extractRunsText(cols.get(0));
            }
            if (cols.size() > 1) {
                String second = extractRunsText(cols.get(1));
                String[] parts = second.split("\\s*[\\u2022|]\\s*");
                for (String p : parts) {
                    String trimmed = p.trim();
                    if (trimmed.isEmpty()) continue;
                    if (trimmed.matches("^\\d{1,2}:\\d{2}(:\\d{2})?$")) {
                        durationText = trimmed;
                    } else if (artist.isEmpty() && !trimmed.equalsIgnoreCase("Song") && !trimmed.equalsIgnoreCase("Video")) {
                        artist = trimmed;
                    }
                }
                if (artist.isEmpty()) {
                    artist = second;
                }
            }
        }
        if (title.isEmpty()) {
            return null;
        }
        long durSec = Track.parseDurationSeconds(durationText);
        return new Track(videoId, title, artist, durSec, durationText, "");
    }

    private void collectVideoRenderers(JsonElement node, Map<String, Track> out, int limit) {
        if (node == null || out.size() >= limit) return;
        if (node.isJsonObject()) {
            JsonObject obj = node.getAsJsonObject();
            if (obj.has("videoRenderer") && obj.get("videoRenderer").isJsonObject()) {
                JsonObject vr = obj.getAsJsonObject("videoRenderer");
                String videoId = getString(vr, "videoId");
                if (VIDEO_ID_PATTERN.matcher(videoId).matches()) {
                    String title = extractRunsText(vr.get("title"));
                    String artist = extractRunsText(vr.get("ownerText"));
                    String durText = extractRunsText(vr.get("lengthText"));
                    long durSec = Track.parseDurationSeconds(durText);
                    if (!title.isEmpty()) {
                        out.putIfAbsent(videoId, new Track(videoId, title, artist, durSec, durText, ""));
                    }
                }
            }
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                if (out.size() >= limit) return;
                collectVideoRenderers(entry.getValue(), out, limit);
            }
        } else if (node.isJsonArray()) {
            for (JsonElement child : node.getAsJsonArray()) {
                if (out.size() >= limit) return;
                collectVideoRenderers(child, out, limit);
            }
        }
    }

    private String findFirstVideoId(JsonElement el) {
        if (el == null) return null;
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("videoId") && obj.get("videoId").isJsonPrimitive()) {
                String candidate = obj.get("videoId").getAsString();
                if (VIDEO_ID_PATTERN.matcher(candidate).matches()) {
                    return candidate;
                }
            }
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                String found = findFirstVideoId(entry.getValue());
                if (found != null) return found;
            }
        } else if (el.isJsonArray()) {
            for (JsonElement item : el.getAsJsonArray()) {
                String found = findFirstVideoId(item);
                if (found != null) return found;
            }
        }
        return null;
    }

    private String extractRunsText(JsonElement el) {
        if (el == null) return "";
        StringBuilder sb = new StringBuilder();
        collectTextPrimitives(el, sb);
        return sb.toString().trim();
    }

    private void collectTextPrimitives(JsonElement el, StringBuilder sb) {
        if (el == null) return;
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("text") && obj.get("text").isJsonPrimitive()) {
                sb.append(obj.get("text").getAsString());
                return;
            }
            if (obj.has("simpleText") && obj.get("simpleText").isJsonPrimitive()) {
                sb.append(obj.get("simpleText").getAsString());
                return;
            }
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                collectTextPrimitives(entry.getValue(), sb);
            }
        } else if (el.isJsonArray()) {
            for (JsonElement item : el.getAsJsonArray()) {
                collectTextPrimitives(item, sb);
            }
        }
    }

    private String postJson(String url, String jsonBody, String userAgent, String origin)
        throws IOException, InterruptedException {
        if (!isSafeHttpUrl(url)) {
            return null;
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(18))
            .header("Content-Type", "application/json")
            .header("User-Agent", userAgent)
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        if (origin != null && !origin.isBlank()) {
            builder.header("Origin", origin);
            builder.header("Referer", origin + "/");
        }
        HttpResponse<byte[]> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            return null;
        }
        byte[] bytes = resp.body();
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_RESPONSE_BYTES) {
            return null;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private String getJson(String url, String userAgent, String apiKeyHeader, String apiKeyValue)
        throws IOException, InterruptedException {
        if (!isSafeHttpUrl(url)) {
            return null;
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(15))
            .header("User-Agent", userAgent)
            .GET();
        if (apiKeyHeader != null && !apiKeyHeader.isBlank() && apiKeyValue != null && !apiKeyValue.isBlank()) {
            String cleanHeader = apiKeyHeader.replaceAll("[\\r\\n]", "").trim();
            String cleanValue = apiKeyValue.replaceAll("[\\r\\n]", "").trim();
            if (!cleanHeader.isEmpty() && !cleanValue.isEmpty()) {
                builder.header(cleanHeader, cleanValue);
            }
        }
        HttpResponse<byte[]> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            return null;
        }
        byte[] bytes = resp.body();
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_RESPONSE_BYTES) {
            return null;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public static boolean isSafeHttpUrl(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 4096) {
            return false;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return false;
            }
        }
        try {
            URI uri = URI.create(raw.trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!scheme.equalsIgnoreCase("https") && !scheme.equalsIgnoreCase("http"))) {
                return false;
            }
            if (uri.getRawUserInfo() != null) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            int port = uri.getPort();
            return port == -1 || (port >= 1 && port <= 65535);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static String sanitizeQuery(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[\\p{Cntrl}]", " ").trim();
        return cleaned.length() > 120 ? cleaned.substring(0, 120) : cleaned;
    }

    private static String extractVideoIdFromUrl(String itemUrl) {
        if (itemUrl == null) return null;
        int idx = itemUrl.indexOf("v=");
        if (idx >= 0) {
            String rest = itemUrl.substring(idx + 2);
            int amp = rest.indexOf('&');
            String candidate = amp >= 0 ? rest.substring(0, amp) : rest;
            if (VIDEO_ID_PATTERN.matcher(candidate).matches()) {
                return candidate;
            }
        }
        return null;
    }

    private static String firstNonEmpty(JsonObject obj, String... keys) {
        for (String key : keys) {
            String val = getString(obj, key);
            if (!val.isEmpty()) return val;
        }
        return null;
    }

    private static String getString(JsonObject obj, String key) {
        if (obj != null && obj.has(key) && obj.get(key).isJsonPrimitive()) {
            return obj.get(key).getAsString().trim();
        }
        return "";
    }

    private static long getLong(JsonObject obj, String key) {
        if (obj != null && obj.has(key) && obj.get(key).isJsonPrimitive()) {
            try {
                return Long.parseLong(obj.get(key).getAsString().trim());
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }
}
