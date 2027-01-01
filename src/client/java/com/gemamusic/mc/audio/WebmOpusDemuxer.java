package com.gemamusic.mc.audio;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Queue;

/**
 * Pure-Java streaming EBML/Matroska demuxer for YouTube audio/webm Opus streams.
 * Extracts raw Opus packets from SimpleBlock (0xA3) and Block (0xA1) elements.
 */
public final class WebmOpusDemuxer {
    private static final int ID_SEGMENT = 0x18538067;
    private static final int ID_CLUSTER = 0x1F43B675;
    private static final int ID_BLOCK_GROUP = 0xA0;
    private static final int ID_SIMPLE_BLOCK = 0xA3;
    private static final int ID_BLOCK = 0xA1;

    private static final int MAX_BLOCK_BYTES = 1024 * 1024;
    private static final int MAX_LACE_FRAMES = 64;

    private final BufferedInputStream in;
    private final Queue<byte[]> pendingFrames = new ArrayDeque<>();

    public WebmOpusDemuxer(InputStream source) {
        this.in = (source instanceof BufferedInputStream bis)
            ? bis
            : new BufferedInputStream(source, 32768);
    }

    public byte[] nextOpusPacket() throws IOException {
        if (!pendingFrames.isEmpty()) {
            return pendingFrames.poll();
        }

        while (true) {
            long elementId = readElementId();
            if (elementId < 0) {
                return null;
            }
            long size = readVintSize();
            if (size < -1) {
                return null;
            }

            if (elementId == ID_SEGMENT || elementId == ID_CLUSTER || elementId == ID_BLOCK_GROUP) {
                continue;
            }

            if (elementId == ID_SIMPLE_BLOCK || elementId == ID_BLOCK) {
                if (size <= 0 || size > MAX_BLOCK_BYTES) {
                    if (size > 0) skipFully(size);
                    continue;
                }
                byte[] blockData = readExact((int) size);
                extractFramesFromBlock(blockData);
                if (!pendingFrames.isEmpty()) {
                    return pendingFrames.poll();
                }
                continue;
            }

            if (size > 0) {
                skipFully(size);
            }
        }
    }

    private void extractFramesFromBlock(byte[] block) {
        if (block.length < 4) {
            return;
        }
        int pos = 0;
        // Skip track number VINT
        int first = block[pos] & 0xFF;
        if (first == 0) {
            return;
        }
        int mask = 0x80;
        int trackLen = 1;
        while ((first & mask) == 0 && trackLen < 8) {
            mask >>= 1;
            trackLen++;
        }
        pos += trackLen;
        // Skip 2-byte relative timecode + 1-byte flags
        if (pos + 3 > block.length) {
            return;
        }
        int flags = block[pos + 2] & 0xFF;
        pos += 3;

        int lacing = (flags >> 1) & 0x03;
        if (lacing == 0) {
            enqueueSlice(block, pos, block.length - pos);
            return;
        }

        if (pos >= block.length) {
            return;
        }
        int frameCount = (block[pos++] & 0xFF) + 1;
        if (frameCount <= 0 || frameCount > MAX_LACE_FRAMES) {
            return;
        }

        int[] frameSizes = new int[frameCount];
        if (lacing == 1) {
            // Xiph lacing
            int sum = 0;
            for (int i = 0; i < frameCount - 1; i++) {
                int len = 0;
                while (pos < block.length) {
                    int b = block[pos++] & 0xFF;
                    len += b;
                    if (b != 255) break;
                }
                frameSizes[i] = len;
                sum += len;
            }
            frameSizes[frameCount - 1] = Math.max(0, (block.length - pos) - sum);
        } else if (lacing == 2) {
            // Fixed-size lacing
            int remaining = block.length - pos;
            int each = remaining / frameCount;
            for (int i = 0; i < frameCount; i++) {
                frameSizes[i] = each;
            }
        } else if (lacing == 3) {
            // EBML lacing
            long[] firstVint = readBufferVint(block, pos, false);
            if (firstVint == null) return;
            long prev = firstVint[0];
            pos = (int) firstVint[1];
            frameSizes[0] = (int) prev;
            int sum = frameSizes[0];

            for (int i = 1; i < frameCount - 1; i++) {
                long[] deltaVint = readBufferVint(block, pos, true);
                if (deltaVint == null) return;
                prev += deltaVint[0];
                pos = (int) deltaVint[1];
                if (prev < 0 || prev > MAX_BLOCK_BYTES) return;
                frameSizes[i] = (int) prev;
                sum += frameSizes[i];
            }
            frameSizes[frameCount - 1] = Math.max(0, (block.length - pos) - sum);
        }

        for (int size : frameSizes) {
            if (size <= 0 || pos + size > block.length) {
                break;
            }
            enqueueSlice(block, pos, size);
            pos += size;
        }
    }

    private void enqueueSlice(byte[] block, int offset, int length) {
        if (length <= 0 || offset < 0 || offset + length > block.length) {
            return;
        }
        byte[] frame = new byte[length];
        System.arraycopy(block, offset, frame, 0, length);
        pendingFrames.add(frame);
    }

    private long[] readBufferVint(byte[] data, int pos, boolean signed) {
        if (pos >= data.length) return null;
        int first = data[pos] & 0xFF;
        if (first == 0) return null;
        int mask = 0x80;
        int len = 1;
        while ((first & mask) == 0 && len < 8) {
            mask >>= 1;
            len++;
        }
        if (pos + len > data.length) return null;
        long value = first & (mask - 1);
        for (int i = 1; i < len; i++) {
            value = (value << 8) | (data[pos + i] & 0xFF);
        }
        if (signed) {
            long bias = (1L << (7 * len - 1)) - 1;
            value -= bias;
        }
        return new long[] { value, pos + len };
    }

    private long readElementId() throws IOException {
        int first = in.read();
        if (first < 0) {
            return -1;
        }
        int mask = 0x80;
        int len = 1;
        while ((first & mask) == 0 && len < 4) {
            mask >>= 1;
            len++;
        }
        long id = first;
        for (int i = 1; i < len; i++) {
            int next = in.read();
            if (next < 0) return -1;
            id = (id << 8) | next;
        }
        return id;
    }

    private long readVintSize() throws IOException {
        int first = in.read();
        if (first < 0) {
            return -2;
        }
        int mask = 0x80;
        int len = 1;
        while ((first & mask) == 0 && len < 8) {
            mask >>= 1;
            len++;
        }
        long value = first & (mask - 1);
        long allOnes = mask - 1;
        for (int i = 1; i < len; i++) {
            int next = in.read();
            if (next < 0) return -2;
            value = (value << 8) | next;
            allOnes = (allOnes << 8) | 0xFFL;
        }
        if (value == allOnes) {
            return -1;
        }
        return value;
    }

    private byte[] readExact(int length) throws IOException {
        byte[] buf = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(buf, offset, length - offset);
            if (read < 0) {
                throw new EOFException("Unexpected EOF in WebM block");
            }
            offset += read;
        }
        return buf;
    }

    private void skipFully(long bytes) throws IOException {
        long remaining = bytes;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
            } else {
                if (in.read() < 0) {
                    return;
                }
                remaining--;
            }
        }
    }
}
