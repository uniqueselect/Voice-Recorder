package com.uniqueselect.voicerecorder;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.List;

final class AudioProcessor {
    private AudioProcessor() {}

    static void writeWavHeader(File file, int sampleRate, int channels, int bitsPerSample, long pcmDataBytes) throws Exception {
        byte[] header = new byte[44];
        long totalDataLen = pcmDataBytes + 36;
        long byteRate = (long) sampleRate * channels * bitsPerSample / 8;
        int blockAlign = channels * bitsPerSample / 8;

        header[0] = 'R'; header[1] = 'I'; header[2] = 'F'; header[3] = 'F';
        header[4] = (byte) (totalDataLen & 0xff);
        header[5] = (byte) ((totalDataLen >> 8) & 0xff);
        header[6] = (byte) ((totalDataLen >> 16) & 0xff);
        header[7] = (byte) ((totalDataLen >> 24) & 0xff);
        header[8] = 'W'; header[9] = 'A'; header[10] = 'V'; header[11] = 'E';
        header[12] = 'f'; header[13] = 'm'; header[14] = 't'; header[15] = ' ';
        header[16] = 16; header[17] = 0; header[18] = 0; header[19] = 0;
        header[20] = 1; header[21] = 0;
        header[22] = (byte) channels; header[23] = 0;
        header[24] = (byte) (sampleRate & 0xff);
        header[25] = (byte) ((sampleRate >> 8) & 0xff);
        header[26] = (byte) ((sampleRate >> 16) & 0xff);
        header[27] = (byte) ((sampleRate >> 24) & 0xff);
        header[28] = (byte) (byteRate & 0xff);
        header[29] = (byte) ((byteRate >> 8) & 0xff);
        header[30] = (byte) ((byteRate >> 16) & 0xff);
        header[31] = (byte) ((byteRate >> 24) & 0xff);
        header[32] = (byte) blockAlign; header[33] = 0;
        header[34] = (byte) bitsPerSample; header[35] = 0;
        header[36] = 'd'; header[37] = 'a'; header[38] = 't'; header[39] = 'a';
        header[40] = (byte) (pcmDataBytes & 0xff);
        header[41] = (byte) ((pcmDataBytes >> 8) & 0xff);
        header[42] = (byte) ((pcmDataBytes >> 16) & 0xff);
        header[43] = (byte) ((pcmDataBytes >> 24) & 0xff);

        RandomAccessFile raf = new RandomAccessFile(file, "rw");
        try {
            raf.seek(0);
            raf.write(header);
        } finally {
            raf.close();
        }
    }

    static boolean mergeM4aSegments(List<File> parts, File outFile) {
        if (parts == null || parts.isEmpty()) return false;
        if (parts.size() == 1) {
            return copyFile(parts.get(0), outFile);
        }
        MediaMuxer muxer = null;
        try {
            muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int muxTrack = -1;
            long ptsOffsetUs = 0L;
            ByteBuffer buffer = ByteBuffer.allocateDirect(256 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            for (File part : parts) {
                if (!part.exists() || part.length() <= 0) continue;
                MediaExtractor extractor = new MediaExtractor();
                try {
                    extractor.setDataSource(part.getAbsolutePath());
                    int audioTrack = findAudioTrack(extractor);
                    if (audioTrack < 0) continue;
                    extractor.selectTrack(audioTrack);
                    MediaFormat format = extractor.getTrackFormat(audioTrack);
                    if (muxTrack < 0) {
                        muxTrack = muxer.addTrack(format);
                        muxer.start();
                    }
                    long firstPts = -1L;
                    long lastPts = 0L;
                    while (true) {
                        buffer.clear();
                        int sampleSize = extractor.readSampleData(buffer, 0);
                        if (sampleSize < 0) break;
                        long sampleTime = extractor.getSampleTime();
                        if (firstPts < 0) firstPts = sampleTime;
                        long relPts = Math.max(0L, sampleTime - firstPts);
                        info.offset = 0;
                        info.size = sampleSize;
                        info.presentationTimeUs = ptsOffsetUs + relPts;
                        info.flags = extractor.getSampleFlags();
                        muxer.writeSampleData(muxTrack, buffer, info);
                        lastPts = info.presentationTimeUs;
                        extractor.advance();
                    }
                    ptsOffsetUs = lastPts + 23220L;
                } finally {
                    extractor.release();
                }
            }
            muxer.stop();
            return outFile.exists() && outFile.length() > 0;
        } catch (Exception e) {
            return false;
        } finally {
            if (muxer != null) {
                try { muxer.release(); } catch (Exception ignored) {}
            }
        }
    }

    static boolean trimAudio(File srcFile, File dstFile, String format, long startMs, long endMs) {
        if (srcFile == null || !srcFile.exists() || endMs <= startMs) return false;
        if ("wav".equalsIgnoreCase(format)) {
            return trimWav(srcFile, dstFile, startMs, endMs);
        }
        return trimM4a(srcFile, dstFile, startMs, endMs);
    }

    private static boolean trimWav(File srcFile, File dstFile, long startMs, long endMs) {
        try {
            FileInputStream fis = new FileInputStream(srcFile);
            try {
                byte[] hdr = new byte[44];
                if (fis.read(hdr) != 44) return false;
                if (hdr[0] != 'R' || hdr[1] != 'I' || hdr[2] != 'F' || hdr[3] != 'F') return false;
                int channels = (hdr[22] & 0xff) | ((hdr[23] & 0xff) << 8);
                int sampleRate = (hdr[24] & 0xff) | ((hdr[25] & 0xff) << 8)
                        | ((hdr[26] & 0xff) << 16) | ((hdr[27] & 0xff) << 24);
                int bitsPerSample = (hdr[34] & 0xff) | ((hdr[35] & 0xff) << 8);
                int blockAlign = Math.max(1, channels * bitsPerSample / 8);
                long byteRate = (long) sampleRate * blockAlign;

                long totalPcm = Math.max(0L, srcFile.length() - 44L);
                long startByte = ((startMs * byteRate) / 1000L);
                startByte -= (startByte % blockAlign);
                long endByte = ((endMs * byteRate) / 1000L);
                endByte -= (endByte % blockAlign);
                if (startByte < 0) startByte = 0;
                if (endByte > totalPcm) endByte = totalPcm;
                long copyLen = endByte - startByte;
                if (copyLen <= 0) return false;

                FileOutputStream fos = new FileOutputStream(dstFile);
                try {
                    fos.write(new byte[44]);
                    long skipped = 0;
                    while (skipped < startByte) {
                        long s = fis.skip(startByte - skipped);
                        if (s <= 0) break;
                        skipped += s;
                    }
                    byte[] buf = new byte[16384];
                    long remaining = copyLen;
                    while (remaining > 0) {
                        int toRead = (int) Math.min(buf.length, remaining);
                        int r = fis.read(buf, 0, toRead);
                        if (r <= 0) break;
                        fos.write(buf, 0, r);
                        remaining -= r;
                    }
                    fos.flush();
                } finally {
                    fos.close();
                }
                writeWavHeader(dstFile, sampleRate, channels, bitsPerSample, copyLen);
                return dstFile.exists() && dstFile.length() > 44;
            } finally {
                fis.close();
            }
        } catch (Exception e) {
            if (dstFile.exists()) dstFile.delete();
            return false;
        }
    }

    private static boolean trimM4a(File srcFile, File dstFile, long startMs, long endMs) {
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            extractor.setDataSource(srcFile.getAbsolutePath());
            int audioTrack = findAudioTrack(extractor);
            if (audioTrack < 0) return false;
            extractor.selectTrack(audioTrack);
            MediaFormat format = extractor.getTrackFormat(audioTrack);

            muxer = new MediaMuxer(dstFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int muxTrack = muxer.addTrack(format);
            muxer.start();

            long startUs = startMs * 1000L;
            long endUs = endMs * 1000L;
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);

            ByteBuffer buffer = ByteBuffer.allocateDirect(256 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long firstPts = -1L;
            int written = 0;

            while (true) {
                buffer.clear();
                int size = extractor.readSampleData(buffer, 0);
                if (size < 0) break;
                long sampleTime = extractor.getSampleTime();
                if (sampleTime < startUs) {
                    extractor.advance();
                    continue;
                }
                if (sampleTime > endUs) break;
                if (firstPts < 0) firstPts = sampleTime;
                info.offset = 0;
                info.size = size;
                info.presentationTimeUs = Math.max(0L, sampleTime - firstPts);
                info.flags = extractor.getSampleFlags();
                muxer.writeSampleData(muxTrack, buffer, info);
                written++;
                extractor.advance();
            }
            muxer.stop();
            if (written == 0) {
                dstFile.delete();
                return false;
            }
            return dstFile.exists() && dstFile.length() > 0;
        } catch (Exception e) {
            if (dstFile.exists()) dstFile.delete();
            return false;
        } finally {
            try { extractor.release(); } catch (Exception ignored) {}
            if (muxer != null) {
                try { muxer.release(); } catch (Exception ignored) {}
            }
        }
    }

    private static int findAudioTrack(MediaExtractor extractor) {
        int count = extractor.getTrackCount();
        for (int i = 0; i < count; i++) {
            MediaFormat fmt = extractor.getTrackFormat(i);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                return i;
            }
        }
        return -1;
    }

    private static boolean copyFile(File src, File dst) {
        try {
            FileInputStream fis = new FileInputStream(src);
            try {
                FileOutputStream fos = new FileOutputStream(dst);
                try {
                    byte[] buf = new byte[16384];
                    int r;
                    while ((r = fis.read(buf)) != -1) {
                        fos.write(buf, 0, r);
                    }
                    fos.flush();
                } finally {
                    fos.close();
                }
            } finally {
                fis.close();
            }
            return dst.exists() && dst.length() > 0;
        } catch (Exception e) {
            return false;
        }
    }
}
