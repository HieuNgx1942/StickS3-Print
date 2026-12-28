package com.sticks3.companion;

public class ImaAdpcm {
    public static class DecodedAudio {
        public final short[] pcm;
        public final byte[] wav;

        public DecodedAudio(short[] pcm, byte[] wav) {
            this.pcm = pcm;
            this.wav = wav;
        }
    }

    private static final int[] INDEX_TABLE = {
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    };

    private static final int[] STEP_TABLE = {
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    };

    private static int decodeNibble(int nibble, int[] state) {
        int pred = state[0];
        int idx = state[1];
        int step = STEP_TABLE[idx];
        int diff = step >> 3;
        if ((nibble & 4) != 0) diff += step;
        if ((nibble & 2) != 0) diff += step >> 1;
        if ((nibble & 1) != 0) diff += step >> 2;
        if ((nibble & 8) != 0) pred -= diff;
        else pred += diff;
        if (pred > 32767) pred = 32767;
        if (pred < -32768) pred = -32768;
        idx += INDEX_TABLE[nibble & 0x0F];
        if (idx < 0) idx = 0;
        if (idx > 88) idx = 88;
        state[0] = pred;
        state[1] = idx;
        return pred;
    }

    public static short[] decodeToPcmOnly(byte[] adpcm) {
        if (adpcm == null || adpcm.length == 0) return new short[0];
        int samples = adpcm.length * 2;
        short[] pcm = new short[samples];
        int[] state = new int[]{0, 0};
        int peak = 0;
        int p = 0;
        for (int i = 0; i < adpcm.length; i++) {
            int b = adpcm[i] & 0xFF;
            int s0 = decodeNibble(b & 0x0F, state);
            int s1 = decodeNibble((b >> 4) & 0x0F, state);
            pcm[p++] = (short) s0;
            pcm[p++] = (short) s1;
            int a0 = Math.abs(s0);
            int a1 = Math.abs(s1);
            if (a0 > peak) peak = a0;
            if (a1 > peak) peak = a1;
        }
        if (peak > 80 && peak < 14000) {
            float gain = Math.min(10.0f, 20000.0f / (float) peak);
            for (int i = 0; i < pcm.length; i++) {
                int v = Math.round(pcm[i] * gain);
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                pcm[i] = (short) v;
            }
        }
        return pcm;
    }

    public static DecodedAudio decodeToPcmAndWav(byte[] adpcm, int sampleRate) {
        if (adpcm == null) adpcm = new byte[0];
        int sr = (sampleRate > 0) ? sampleRate : 16000;
        int samples = adpcm.length * 2;
        short[] pcm = new short[samples];
        int[] state = new int[]{0, 0};
        int peak = 0;
        int p = 0;
        for (int i = 0; i < adpcm.length; i++) {
            int b = adpcm[i] & 0xFF;
            int s0 = decodeNibble(b & 0x0F, state);
            int s1 = decodeNibble((b >> 4) & 0x0F, state);
            pcm[p++] = (short) s0;
            pcm[p++] = (short) s1;
            int a0 = Math.abs(s0);
            int a1 = Math.abs(s1);
            if (a0 > peak) peak = a0;
            if (a1 > peak) peak = a1;
        }

        // Gentle peak auto-gain normalization for quiet speech
        if (peak > 80 && peak < 14000) {
            float gain = Math.min(10.0f, 20000.0f / (float) peak);
            for (int i = 0; i < pcm.length; i++) {
                int v = Math.round(pcm[i] * gain);
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                pcm[i] = (short) v;
            }
        }

        int pcmBytes = samples * 2;
        byte[] wav = new byte[44 + pcmBytes];
        writeHeader(wav, pcmBytes, sr);
        int out = 44;
        for (int i = 0; i < pcm.length; i++) {
            short s = pcm[i];
            wav[out++] = (byte) (s & 0xFF);
            wav[out++] = (byte) ((s >> 8) & 0xFF);
        }
        return new DecodedAudio(pcm, wav);
    }

    public static byte[] decodeToWav(byte[] adpcm, int sampleRate) {
        return decodeToPcmAndWav(adpcm, sampleRate).wav;
    }

    private static void writeHeader(byte[] h, int pcmBytes, int sr) {
        int totalData = pcmBytes + 36;
        int byteRate = sr * 2;
        h[0] = 'R'; h[1] = 'I'; h[2] = 'F'; h[3] = 'F';
        putLE32(h, 4, totalData);
        h[8] = 'W'; h[9] = 'A'; h[10] = 'V'; h[11] = 'E';
        h[12] = 'f'; h[13] = 'm'; h[14] = 't'; h[15] = ' ';
        putLE32(h, 16, 16);
        putLE16(h, 20, 1);
        putLE16(h, 22, 1);
        putLE32(h, 24, sr);
        putLE32(h, 28, byteRate);
        putLE16(h, 32, 2);
        putLE16(h, 34, 16);
        h[36] = 'd'; h[37] = 'a'; h[38] = 't'; h[39] = 'a';
        putLE32(h, 40, pcmBytes);
    }

    private static void putLE16(byte[] b, int o, int v) {
        b[o] = (byte) (v & 0xFF);
        b[o + 1] = (byte) ((v >> 8) & 0xFF);
    }

    private static void putLE32(byte[] b, int o, int v) {
        b[o] = (byte) (v & 0xFF);
        b[o + 1] = (byte) ((v >> 8) & 0xFF);
        b[o + 2] = (byte) ((v >> 16) & 0xFF);
        b[o + 3] = (byte) ((v >> 24) & 0xFF);
    }
}
