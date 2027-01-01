package com.gemamusic.mc.audio;

import com.gemamusic.mc.api.YtMusicApiClient;
import com.gemamusic.mc.config.GemaConfig;
import com.gemamusic.mc.model.Track;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;
import io.github.jaredmdobson.concentus.OpusDecoder;
import org.lwjgl.openal.AL10;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure-Java + LWJGL OpenAL streaming music player.
 * Uses Minecraft's existing OpenAL context so it runs reliably on PC and Android Zalith Launcher.
 */
public final class OpenAlMusicPlayer {
    private static final Logger LOGGER = LoggerFactory.getLogger("gemamusicmc");
    private static final int BUFFER_COUNT = 16;
    private static final int OPUS_SAMPLE_RATE = 48000;
    private static final int OPUS_CHANNELS = 2;
    private static final int OPUS_MAX_FRAME_SAMPLES = 5760;

    public enum State {
        IDLE,
        LOADING,
        PLAYING,
        PAUSED,
        ERROR
    }

    private final YtMusicApiClient apiClient;
    private final ExecutorService executor;
    private final CopyOnWriteArrayList<Track> queue = new CopyOnWriteArrayList<>();
    private final AtomicLong generation = new AtomicLong(0);
    private final AtomicBoolean pausedFlag = new AtomicBoolean(false);
    private final Object alLock = new Object();

    private volatile State state = State.IDLE;
    private volatile Track currentTrack = null;
    private volatile int currentIndex = -1;
    private volatile String statusMessage = "Siap memutar musik";
    private volatile long elapsedMillis = 0L;
    private volatile long durationSeconds = 0L;

    private int alSource = 0;
    private int[] alBuffers = null;

    public OpenAlMusicPlayer(YtMusicApiClient apiClient) {
        this.apiClient = apiClient;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "GemaMusic-OpenAL-Stream");
            t.setDaemon(true);
            return t;
        });
    }

    public State getState() {
        return state;
    }

    public Track getCurrentTrack() {
        return currentTrack;
    }

    public String getStatusMessage() {
        return statusMessage;
    }

    public long getElapsedSeconds() {
        return elapsedMillis / 1000L;
    }

    public long getDurationSeconds() {
        if (durationSeconds > 0L) return durationSeconds;
        Track t = currentTrack;
        return t != null ? t.getDurationSeconds() : 0L;
    }

    public List<Track> getQueueSnapshot() {
        return Collections.unmodifiableList(new ArrayList<>(queue));
    }

    public int getCurrentIndex() {
        return currentIndex;
    }

    public boolean isPlaying() {
        return state == State.PLAYING || state == State.LOADING;
    }

    public void playNow(Track track) {
        if (track == null || track.getVideoId().isEmpty()) return;
        int existing = findTrackIndex(track.getVideoId());
        if (existing >= 0) {
            currentIndex = existing;
        } else {
            queue.add(track);
            currentIndex = queue.size() - 1;
        }
        startTrackAsync(track);
    }

    public void addToQueue(Track track) {
        if (track == null || track.getVideoId().isEmpty()) return;
        queue.add(track);
        statusMessage = "Ditambahkan ke antrean: " + track.getTitle();
        if (state == State.IDLE) {
            currentIndex = queue.size() - 1;
            startTrackAsync(track);
        }
    }

    public void removeFromQueue(int index) {
        if (index < 0 || index >= queue.size()) return;
        queue.remove(index);
        if (index < currentIndex) {
            currentIndex--;
        } else if (index == currentIndex) {
            if (queue.isEmpty()) {
                stop();
            } else {
                currentIndex = Math.min(currentIndex, queue.size() - 1);
                startTrackAsync(queue.get(currentIndex));
            }
        }
    }

    public void togglePause() {
        if (state == State.PLAYING) {
            pausedFlag.set(true);
            synchronized (alLock) {
                if (alSource != 0) {
                    AL10.alSourcePause(alSource);
                }
            }
            state = State.PAUSED;
            statusMessage = "Dijeda";
        } else if (state == State.PAUSED) {
            pausedFlag.set(false);
            synchronized (alLock) {
                if (alSource != 0) {
                    AL10.alSourcePlay(alSource);
                }
            }
            state = State.PLAYING;
            statusMessage = "Memutar";
        }
    }

    public void nextTrack() {
        if (queue.isEmpty()) {
            stop();
            return;
        }
        currentIndex = (currentIndex + 1) % queue.size();
        startTrackAsync(queue.get(currentIndex));
    }

    public void previousTrack() {
        if (queue.isEmpty()) {
            stop();
            return;
        }
        currentIndex = (currentIndex - 1 + queue.size()) % queue.size();
        startTrackAsync(queue.get(currentIndex));
    }

    public void stop() {
        generation.incrementAndGet();
        pausedFlag.set(false);
        stopAlSourceInternal();
        state = State.IDLE;
        elapsedMillis = 0L;
        statusMessage = "Berhenti";
    }

    public void applyVolume(float volume) {
        float clamped = Math.max(0.0f, Math.min(1.0f, volume));
        synchronized (alLock) {
            if (alSource != 0) {
                AL10.alSourcef(alSource, AL10.AL_GAIN, clamped);
            }
        }
    }

    public void shutdown() {
        generation.incrementAndGet();
        pausedFlag.set(false);
        executor.shutdownNow();
        synchronized (alLock) {
            if (alSource != 0) {
                try {
                    AL10.alSourceStop(alSource);
                    AL10.alSourcei(alSource, AL10.AL_BUFFER, 0);
                    AL10.alDeleteSources(alSource);
                } catch (Exception ignored) {
                }
                alSource = 0;
            }
            if (alBuffers != null) {
                try {
                    AL10.alDeleteBuffers(alBuffers);
                } catch (Exception ignored) {
                }
                alBuffers = null;
            }
        }
    }

    private void startTrackAsync(Track track) {
        final long myGen = generation.incrementAndGet();
        pausedFlag.set(false);
        currentTrack = track;
        elapsedMillis = 0L;
        durationSeconds = track.getDurationSeconds();
        state = State.LOADING;
        statusMessage = "Memuat stream: " + track.getTitle();

        executor.submit(() -> runPlaybackLoop(track, myGen));
    }

    private void runPlaybackLoop(Track track, long myGen) {
        stopAlSourceInternal();
        if (generation.get() != myGen) return;

        YtMusicApiClient.ResolvedStream stream = apiClient.resolveAudioStream(track.getVideoId());
        if (generation.get() != myGen) return;

        if (stream == null) {
            state = State.ERROR;
            statusMessage = "Gagal mengambil stream audio";
            return;
        }
        if (stream.durationSeconds() > 0L) {
            durationSeconds = stream.durationSeconds();
        }

        HttpURLConnection conn = null;
        try {
            if (!YtMusicApiClient.isSafeHttpUrl(stream.url())) {
                state = State.ERROR;
                statusMessage = "URL stream tidak valid";
                return;
            }
            conn = (HttpURLConnection) URI.create(stream.url()).toURL().openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", stream.userAgent());
            conn.setRequestProperty("Accept", "*/*");
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                state = State.ERROR;
                statusMessage = "HTTP " + code + " saat memuat audio";
                return;
            }

            ensureAlInitialized();
            applyVolume(GemaConfig.get().volume);

            state = State.PLAYING;
            statusMessage = "Memutar";

            try (InputStream in = conn.getInputStream()) {
                if (stream.format() == YtMusicApiClient.AudioFormat.MP3) {
                    streamMp3ToOpenAl(in, myGen);
                } else {
                    streamWebmOpusToOpenAl(in, myGen);
                }
            }

            waitForDrain(myGen);

            if (generation.get() == myGen) {
                if (GemaConfig.get().loopTrack) {
                    startTrackAsync(track);
                } else if (queue.size() > 1) {
                    nextTrack();
                } else {
                    state = State.IDLE;
                    statusMessage = "Selesai";
                }
            }
        } catch (Exception e) {
            if (generation.get() == myGen) {
                LOGGER.warn("Audio playback error: {}", e.getMessage());
                state = State.ERROR;
                statusMessage = "Error audio: " + (e.getMessage() != null ? e.getMessage() : "putus");
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private void streamWebmOpusToOpenAl(InputStream in, long myGen) throws Exception {
        WebmOpusDemuxer demuxer = new WebmOpusDemuxer(in);
        OpusDecoder decoder = new OpusDecoder(OPUS_SAMPLE_RATE, OPUS_CHANNELS);
        short[] pcm = new short[OPUS_MAX_FRAME_SAMPLES * OPUS_CHANNELS];
        int bufferCursor = 0;

        byte[] packet;
        while (generation.get() == myGen && (packet = demuxer.nextOpusPacket()) != null) {
            waitWhilePaused(myGen);
            if (generation.get() != myGen) return;

            int samplesPerChannel;
            try {
                samplesPerChannel = decoder.decode(packet, 0, packet.length, pcm, 0, OPUS_MAX_FRAME_SAMPLES, false);
            } catch (Exception decodeErr) {
                continue;
            }
            if (samplesPerChannel <= 0) continue;

            int totalShorts = samplesPerChannel * OPUS_CHANNELS;
            bufferCursor = queuePcmBuffer(pcm, totalShorts, OPUS_SAMPLE_RATE, OPUS_CHANNELS, bufferCursor, myGen);
            elapsedMillis += (samplesPerChannel * 1000L) / OPUS_SAMPLE_RATE;
        }
    }

    private void streamMp3ToOpenAl(InputStream in, long myGen) throws Exception {
        Bitstream bitstream = new Bitstream(in);
        Decoder decoder = new Decoder();
        int bufferCursor = 0;

        try {
            Header header;
            while (generation.get() == myGen && (header = bitstream.readFrame()) != null) {
                waitWhilePaused(myGen);
                if (generation.get() != myGen) return;

                SampleBuffer output = (SampleBuffer) decoder.decodeFrame(header, bitstream);
                int len = output.getBufferLength();
                int rate = output.getSampleFrequency();
                int channels = output.getChannelCount();
                if (len > 0 && rate > 0) {
                    bufferCursor = queuePcmBuffer(output.getBuffer(), len, rate, channels, bufferCursor, myGen);
                    int samplesPerChannel = len / Math.max(1, channels);
                    elapsedMillis += (samplesPerChannel * 1000L) / rate;
                }
                bitstream.closeFrame();
            }
        } finally {
            try {
                bitstream.close();
            } catch (Exception ignored) {
            }
        }
    }

    private int queuePcmBuffer(
        short[] pcm,
        int length,
        int sampleRate,
        int channels,
        int bufferCursor,
        long myGen
    ) throws InterruptedException {
        int alFormat = (channels == 1) ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
        int targetBuf;

        if (bufferCursor < BUFFER_COUNT) {
            targetBuf = alBuffers[bufferCursor++];
        } else {
            while (generation.get() == myGen) {
                waitWhilePaused(myGen);
                int processed;
                synchronized (alLock) {
                    processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
                }
                if (processed > 0) {
                    break;
                }
                Thread.sleep(10L);
            }
            if (generation.get() != myGen) return bufferCursor;
            synchronized (alLock) {
                targetBuf = AL10.alSourceUnqueueBuffers(alSource);
            }
        }

        ByteBuffer direct = ByteBuffer.allocateDirect(length * 2).order(ByteOrder.nativeOrder());
        ShortBuffer sb = direct.asShortBuffer();
        sb.put(pcm, 0, length);
        sb.flip();

        synchronized (alLock) {
            if (alSource == 0) return bufferCursor;
            AL10.alBufferData(targetBuf, alFormat, sb, sampleRate);
            AL10.alSourceQueueBuffers(alSource, targetBuf);
            int alState = AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE);
            if (!pausedFlag.get() && alState != AL10.AL_PLAYING) {
                AL10.alSourcePlay(alSource);
            }
        }
        return bufferCursor;
    }

    private void waitWhilePaused(long myGen) throws InterruptedException {
        while (pausedFlag.get() && generation.get() == myGen) {
            Thread.sleep(30L);
        }
    }

    private void waitForDrain(long myGen) throws InterruptedException {
        while (generation.get() == myGen) {
            waitWhilePaused(myGen);
            int alState;
            synchronized (alLock) {
                if (alSource == 0) return;
                alState = AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE);
            }
            if (alState != AL10.AL_PLAYING && alState != AL10.AL_PAUSED) {
                return;
            }
            Thread.sleep(40L);
        }
    }

    private void ensureAlInitialized() {
        synchronized (alLock) {
            if (alSource == 0) {
                alSource = AL10.alGenSources();
                AL10.alSourcei(alSource, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
                AL10.alSource3f(alSource, AL10.AL_POSITION, 0.0f, 0.0f, 0.0f);
                AL10.alSourcef(alSource, AL10.AL_ROLLOFF_FACTOR, 0.0f);
            }
            if (alBuffers == null) {
                alBuffers = new int[BUFFER_COUNT];
                AL10.alGenBuffers(alBuffers);
            }
        }
    }

    private void stopAlSourceInternal() {
        synchronized (alLock) {
            if (alSource != 0) {
                AL10.alSourceStop(alSource);
                int queued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
                while (queued > 0) {
                    AL10.alSourceUnqueueBuffers(alSource);
                    queued--;
                }
            }
        }
    }

    private int findTrackIndex(String videoId) {
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).getVideoId().equals(videoId)) {
                return i;
            }
        }
        return -1;
    }
}
