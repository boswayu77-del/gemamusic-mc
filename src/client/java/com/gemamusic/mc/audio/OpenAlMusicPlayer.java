package com.gemamusic.mc.audio;

import com.gemamusic.mc.api.YtMusicApiClient;
import com.gemamusic.mc.config.GemaConfig;
import com.gemamusic.mc.model.Track;
import io.github.jaredmdobson.concentus.OpusDecoder;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;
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
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public final class OpenAlMusicPlayer {
    private static final Logger LOGGER = LoggerFactory.getLogger("gemamusicmc");
    private static final int BUFFER_COUNT = 24;
    private static final int MAX_PENDING_CHUNKS = 48;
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

    private record PcmChunk(long gen, short[] pcm, int length, int sampleRate, int channels) {}

    private final YtMusicApiClient apiClient;
    private final ExecutorService executor;
    private final CopyOnWriteArrayList<Track> queue = new CopyOnWriteArrayList<>();
    private final ArrayBlockingQueue<PcmChunk> pcmQueue = new ArrayBlockingQueue<>(MAX_PENDING_CHUNKS);
    private final AtomicLong generation = new AtomicLong(0);
    private final AtomicBoolean pausedFlag = new AtomicBoolean(false);
    private final AtomicBoolean streamFinished = new AtomicBoolean(false);
    private final AtomicBoolean resetRequested = new AtomicBoolean(false);
    private final AtomicBoolean volumeDirty = new AtomicBoolean(true);

    private volatile State state = State.IDLE;
    private volatile Track currentTrack = null;
    private volatile int currentIndex = -1;
    private volatile String statusMessage = "Siap memutar musik";
    private volatile long elapsedMillis = 0L;
    private volatile long durationSeconds = 0L;
    private volatile float targetVolume = 0.70f;

    private int alSource = 0;
    private int[] alBuffers = null;
    private int freeBufferCount = 0;
    private int[] freeBuffers = null;
    private ByteBuffer directScratch = ByteBuffer.allocateDirect(OPUS_MAX_FRAME_SAMPLES * 4)
        .order(ByteOrder.nativeOrder());

    public OpenAlMusicPlayer(YtMusicApiClient apiClient) {
        this.apiClient = apiClient;
        this.targetVolume = GemaConfig.get().volume;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "GemaMusic-Decoder");
            t.setDaemon(true);
            return t;
        });
    }

    public State getState() { return state; }
    public Track getCurrentTrack() { return currentTrack; }
    public String getStatusMessage() { return statusMessage; }
    public long getElapsedSeconds() { return elapsedMillis / 1000L; }

    public long getDurationSeconds() {
        if (durationSeconds > 0L) return durationSeconds;
        Track t = currentTrack;
        return t != null ? t.getDurationSeconds() : 0L;
    }

    public List<Track> getQueueSnapshot() {
        return Collections.unmodifiableList(new ArrayList<>(queue));
    }

    public int getCurrentIndex() { return currentIndex; }
    public boolean isPlaying() { return state == State.PLAYING || state == State.LOADING; }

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
        statusMessage = "Masuk antrean: " + track.getTitle();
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
            state = State.PAUSED;
            statusMessage = "Dijeda";
        } else if (state == State.PAUSED) {
            pausedFlag.set(false);
            state = State.PLAYING;
            statusMessage = "Memutar";
        }
    }

    public void nextTrack() {
        if (queue.isEmpty()) { stop(); return; }
        currentIndex = (currentIndex + 1) % queue.size();
        startTrackAsync(queue.get(currentIndex));
    }

    public void previousTrack() {
        if (queue.isEmpty()) { stop(); return; }
        currentIndex = (currentIndex - 1 + queue.size()) % queue.size();
        startTrackAsync(queue.get(currentIndex));
    }

    public void stop() {
        generation.incrementAndGet();
        pausedFlag.set(false);
        streamFinished.set(false);
        pcmQueue.clear();
        resetRequested.set(true);
        state = State.IDLE;
        elapsedMillis = 0L;
        statusMessage = "Berhenti";
    }

    public void applyVolume(float volume) {
        this.targetVolume = Math.max(0.0f, Math.min(1.0f, volume));
        this.volumeDirty.set(true);
    }

    public void tickOnClientThread() {
        try {
            if (resetRequested.compareAndSet(true, false)) {
                resetAlSourceOnClientThread();
            }
            if (alSource != 0 && volumeDirty.compareAndSet(true, false)) {
                AL10.alSourcef(alSource, AL10.AL_GAIN, targetVolume);
            }
            if (alSource != 0) {
                int alState = AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE);
                if (pausedFlag.get()) {
                    if (alState == AL10.AL_PLAYING) AL10.alSourcePause(alSource);
                    return;
                } else if (state == State.PLAYING && alState == AL10.AL_PAUSED) {
                    AL10.alSourcePlay(alSource);
                }
                int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
                while (processed > 0) {
                    int buf = AL10.alSourceUnqueueBuffers(alSource);
                    if (freeBufferCount < freeBuffers.length) {
                        freeBuffers[freeBufferCount++] = buf;
                    }
                    processed--;
                }
            }

            long activeGen = generation.get();
            while (!pcmQueue.isEmpty()) {
                ensureAlInitializedOnClientThread();
                if (alSource == 0 || freeBufferCount == 0) break;

                PcmChunk chunk = pcmQueue.poll();
                if (chunk == null) break;
                if (chunk.gen() != activeGen) continue;

                int bufId = freeBuffers[--freeBufferCount];
                int alFormat = (chunk.channels() == 1) ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
                int byteLen = chunk.length() * 2;
                if (directScratch.capacity() < byteLen) {
                    directScratch = ByteBuffer.allocateDirect(byteLen).order(ByteOrder.nativeOrder());
                }
                directScratch.clear();
                ShortBuffer sb = directScratch.asShortBuffer();
                sb.put(chunk.pcm(), 0, chunk.length());
                sb.flip();
                directScratch.limit(byteLen);

                AL10.alBufferData(bufId, alFormat, sb, chunk.sampleRate());
                AL10.alSourceQueueBuffers(alSource, bufId);

                int samplesPerChannel = chunk.length() / Math.max(1, chunk.channels());
                elapsedMillis += (samplesPerChannel * 1000L) / Math.max(1, chunk.sampleRate());

                if (!pausedFlag.get()) {
                    int alState = AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE);
                    if (alState != AL10.AL_PLAYING) {
                        AL10.alSourcef(alSource, AL10.AL_GAIN, targetVolume);
                        AL10.alSourcePlay(alSource);
                    }
                }
            }

            if (streamFinished.get() && pcmQueue.isEmpty() && state == State.PLAYING && !pausedFlag.get()) {
                int alState = (alSource != 0) ? AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE) : AL10.AL_STOPPED;
                if (alState != AL10.AL_PLAYING && alState != AL10.AL_PAUSED) {
                    streamFinished.set(false);
                    Track finishedTrack = currentTrack;
                    if (GemaConfig.get().loopTrack && finishedTrack != null) {
                        startTrackAsync(finishedTrack);
                    } else if (queue.size() > 1) {
                        nextTrack();
                    } else {
                        state = State.IDLE;
                        statusMessage = "Selesai";
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.warn("OpenAL tick error: {}", t.getMessage());
            state = State.ERROR;
            statusMessage = "OpenAL err: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        }
    }

    public void shutdown() {
        generation.incrementAndGet();
        pausedFlag.set(false);
        pcmQueue.clear();
        executor.shutdownNow();
        try {
            if (alSource != 0) {
                AL10.alSourceStop(alSource);
                AL10.alSourcei(alSource, AL10.AL_BUFFER, 0);
                AL10.alDeleteSources(alSource);
                alSource = 0;
            }
            if (alBuffers != null) {
                AL10.alDeleteBuffers(alBuffers);
                alBuffers = null;
                freeBuffers = null;
                freeBufferCount = 0;
            }
        } catch (Throwable ignored) {}
    }

    private void startTrackAsync(Track track) {
        final long myGen = generation.incrementAndGet();
        pausedFlag.set(false);
        streamFinished.set(false);
        pcmQueue.clear();
        resetRequested.set(true);
        currentTrack = track;
        elapsedMillis = 0L;
        durationSeconds = track.getDurationSeconds();
        state = State.LOADING;
        statusMessage = "Memuat: " + track.getTitle();
        executor.submit(() -> runDecodeLoop(track, myGen));
    }

    private void runDecodeLoop(Track track, long myGen) {
        if (generation.get() != myGen) return;

        YtMusicApiClient.ResolvedStream stream = apiClient.resolveAudioStream(track.getVideoId());
        if (generation.get() != myGen) return;

        if (stream == null) {
            state = State.ERROR;
            statusMessage = "Gagal ambil URL stream";
            return;
        }
        if (stream.durationSeconds() > 0L) durationSeconds = stream.durationSeconds();

        HttpURLConnection conn = null;
        try {
            if (!YtMusicApiClient.isSafeHttpUrl(stream.url())) {
                state = State.ERROR;
                statusMessage = "URL stream tidak valid";
                return;
            }
            conn = (HttpURLConnection) URI.create(stream.url()).toURL().openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(25000);
            conn.setRequestProperty("User-Agent", stream.userAgent());
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Range", "bytes=0-");
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                state = State.ERROR;
                statusMessage = "Stream HTTP " + code;
                return;
            }

            state = State.PLAYING;
            statusMessage = stream.format() == YtMusicApiClient.AudioFormat.MP3 ? "Memutar (MP3)" : "Memutar (Opus)";

            int decodedPackets;
            try (InputStream in = conn.getInputStream()) {
                if (stream.format() == YtMusicApiClient.AudioFormat.MP3) {
                    decodedPackets = decodeMp3(in, myGen);
                } else {
                    decodedPackets = decodeWebmOpus(in, myGen);
                }
            }

            if (generation.get() == myGen) {
                if (decodedPackets == 0) {
                    state = State.ERROR;
                    statusMessage = "Audio kosong (0 frame)";
                } else {
                    streamFinished.set(true);
                }
            }
        } catch (Exception e) {
            if (generation.get() == myGen) {
                LOGGER.warn("Audio decode error: {}", e.getMessage());
                state = State.ERROR;
                statusMessage = "Err: " + (e.getMessage() != null ? e.getMessage() : "putus");
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private int decodeWebmOpus(InputStream in, long myGen) throws Exception {
        WebmOpusDemuxer demuxer = new WebmOpusDemuxer(in);
        OpusDecoder decoder = new OpusDecoder(OPUS_SAMPLE_RATE, OPUS_CHANNELS);
        short[] scratch = new short[OPUS_MAX_FRAME_SAMPLES * OPUS_CHANNELS];
        int decodedCount = 0;

        byte[] packet;
        while (generation.get() == myGen && (packet = demuxer.nextOpusPacket()) != null) {
            waitWhilePaused(myGen);
            if (generation.get() != myGen) return decodedCount;

            int samplesPerChannel;
            try {
                samplesPerChannel = decoder.decode(packet, 0, packet.length, scratch, 0, OPUS_MAX_FRAME_SAMPLES, false);
            } catch (Exception decodeErr) {
                continue;
            }
            if (samplesPerChannel <= 0) continue;

            int totalShorts = samplesPerChannel * OPUS_CHANNELS;
            short[] copy = new short[totalShorts];
            System.arraycopy(scratch, 0, copy, 0, totalShorts);
            offerChunk(new PcmChunk(myGen, copy, totalShorts, OPUS_SAMPLE_RATE, OPUS_CHANNELS), myGen);
            decodedCount++;
        }
        return decodedCount;
    }

    private int decodeMp3(InputStream in, long myGen) throws Exception {
        Bitstream bitstream = new Bitstream(in);
        Decoder decoder = new Decoder();
        int decodedCount = 0;
        try {
            Header header;
            while (generation.get() == myGen && (header = bitstream.readFrame()) != null) {
                waitWhilePaused(myGen);
                if (generation.get() != myGen) return decodedCount;

                SampleBuffer output = (SampleBuffer) decoder.decodeFrame(header, bitstream);
                int len = output.getBufferLength();
                int rate = output.getSampleFrequency();
                int channels = output.getChannelCount();
                if (len > 0 && rate > 0) {
                    short[] copy = new short[len];
                    System.arraycopy(output.getBuffer(), 0, copy, 0, len);
                    offerChunk(new PcmChunk(myGen, copy, len, rate, channels), myGen);
                    decodedCount++;
                }
                bitstream.closeFrame();
            }
        } finally {
            try { bitstream.close(); } catch (Exception ignored) {}
        }
        return decodedCount;
    }

    private void offerChunk(PcmChunk chunk, long myGen) throws InterruptedException {
        while (generation.get() == myGen) {
            if (pcmQueue.offer(chunk, 40L, TimeUnit.MILLISECONDS)) return;
        }
    }

    private void waitWhilePaused(long myGen) throws InterruptedException {
        while (pausedFlag.get() && generation.get() == myGen) Thread.sleep(30L);
    }

    private void ensureAlInitializedOnClientThread() {
        if (alSource == 0) {
            alSource = AL10.alGenSources();
            if (alSource != 0) {
                AL10.alSourcei(alSource, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
                AL10.alSource3f(alSource, AL10.AL_POSITION, 0.0f, 0.0f, 0.0f);
                AL10.alSource3f(alSource, AL10.AL_VELOCITY, 0.0f, 0.0f, 0.0f);
                AL10.alSourcef(alSource, AL10.AL_ROLLOFF_FACTOR, 0.0f);
                AL10.alSourcef(alSource, AL10.AL_GAIN, targetVolume);
            }
        }
        if (alBuffers == null && alSource != 0) {
            alBuffers = new int[BUFFER_COUNT];
            freeBuffers = new int[BUFFER_COUNT];
            AL10.alGenBuffers(alBuffers);
            System.arraycopy(alBuffers, 0, freeBuffers, 0, BUFFER_COUNT);
            freeBufferCount = BUFFER_COUNT;
        }
    }

    private void resetAlSourceOnClientThread() {
        if (alSource != 0) {
            AL10.alSourceStop(alSource);
            int queued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
            while (queued > 0) {
                AL10.alSourceUnqueueBuffers(alSource);
                queued--;
            }
            if (alBuffers != null && freeBuffers != null) {
                System.arraycopy(alBuffers, 0, freeBuffers, 0, BUFFER_COUNT);
                freeBufferCount = BUFFER_COUNT;
            }
        }
    }

    private int findTrackIndex(String videoId) {
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).getVideoId().equals(videoId)) return i;
        }
        return -1;
    }
}
