/*
 * Pure Java DRA (GB/T 22726 / SJ/T 11368) audio software decoder.
 *
 * Ported from the MIT-licensed C reference implementation
 * (Copyright (c) 2021 maliwen2015, ffmpeg_cavs_dra) with fixes for
 * multi-channel (5.1) SumDiff pairing, JIC step indexing, unpaired
 * Center channel reconstruction, and multi-channel PCM16LE output.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 */
package com.tvhtv.app;

import java.util.Arrays;

/**
 * Pure Java DRA audio decoder producing signed 16-bit little-endian interleaved PCM.
 * Zero per-frame heap allocations; not thread-safe (use one instance per audio track).
 */
public final class DraDecoder {

    public static final int SAMPLES_PER_FRAME = 1024;
    public static final int MAX_CHANNELS = 8;
    private static final int MAX_BAND_NUM = 32;
    private static final int MAX_BLOCK_NUM = 8;
    private static final int MAX_CLUSTER_NUM = 4;
    private static final int FACTOR_NUM = 1024;

    private static final int S_BIT = 9;
    private static final int S_BIT_MASK = 511;

    private static final int WIN_LONG_LONG2LONG = 0;
    private static final int WIN_LONG_LONG2SHORT = 1;
    private static final int WIN_LONG_SHORT2LONG = 2;
    private static final int WIN_LONG_SHORT2SHORT = 3;
    private static final int WIN_LONG_LONG2BRIEF = 4;
    private static final int WIN_LONG_BRIEF2LONG = 5;
    private static final int WIN_LONG_BRIEF2BRIEF = 6;
    private static final int WIN_LONG_SHORT2BRIEF = 7;
    private static final int WIN_LONG_BRIEF2SHORT = 8;
    private static final int WIN_SHORT_SHORT2SHORT = 9;
    private static final int WIN_SHORT_SHORT2BRIEF = 10;
    private static final int WIN_SHORT_BRIEF2BRIEF = 11;
    private static final int WIN_SHORT_BRIEF2SHORT = 12;

    // GB/T 22726 Table 3 sample rate table
    public static final int[] SAMPLE_RATE_TABLE = {
            8000, 11025, 12000, 16000,
            22050, 24000, 32000, 44100,
            48000, 88200, 96000, 176400,
            192000
    };

    private static final int[] BIT_MASK = new int[33];
    static {
        for (int i = 1; i <= 31; i++) {
            BIT_MASK[i] = (1 << i) - 1;
        }
        BIT_MASK[32] = -1;
    }

    /** Parsed DRA frame header metadata. */
    public static final class FrameHeader {
        public int frameHeaderType;
        public int numWord;
        public int numBlockPerFrame;
        public int sampleRateIndex;
        public int numNormalChannel;
        public int numLfeChannel;
        public int auxData;
        public int useSumDiff;
        public int useJic;
        public int jicCb;

        public int getFrameSizeBytes() {
            return numWord * 4;
        }

        public int getSampleRate() {
            return (sampleRateIndex >= 0 && sampleRateIndex < SAMPLE_RATE_TABLE.length)
                    ? SAMPLE_RATE_TABLE[sampleRateIndex]
                    : 48000;
        }

        public int getChannelCount() {
            return numNormalChannel + numLfeChannel;
        }

        void copyFrom(FrameHeader other) {
            this.frameHeaderType = other.frameHeaderType;
            this.numWord = other.numWord;
            this.numBlockPerFrame = other.numBlockPerFrame;
            this.sampleRateIndex = other.sampleRateIndex;
            this.numNormalChannel = other.numNormalChannel;
            this.numLfeChannel = other.numLfeChannel;
            this.auxData = other.auxData;
            this.useSumDiff = other.useSumDiff;
            this.useJic = other.useJic;
            this.jicCb = other.jicCb;
        }
    }

    private static final class BitReader {
        private byte[] buf;
        private int pos;
        private int end;
        private int left;

        void init(byte[] data, int offset, int length) {
            this.buf = data;
            this.pos = offset;
            this.end = offset + length;
            this.left = 8;
        }

        int getBits1() {
            if (pos < end) {
                left--;
                int r = ((buf[pos] & 0xFF) >>> left) & 1;
                if (left == 0) {
                    pos++;
                    left = 8;
                }
                return r;
            }
            return 0;
        }

        int getBits(int count) {
            int result = 0;
            while (count > 0) {
                if (pos >= end) {
                    break;
                }
                int shift = left - count;
                if (shift >= 0) {
                    result |= ((buf[pos] & 0xFF) >>> shift) & BIT_MASK[count];
                    left -= count;
                    if (left == 0) {
                        pos++;
                        left = 8;
                    }
                    return result;
                } else {
                    result |= ((buf[pos] & 0xFF) & BIT_MASK[left]) << (-shift);
                    count -= left;
                    pos++;
                    left = 8;
                }
            }
            return result;
        }

        int showBits(int count) {
            int m = 0;
            int result = 0;
            int l = left;
            while (count > 0) {
                if (pos + m >= end) {
                    break;
                }
                int shift = l - count;
                if (shift >= 0) {
                    result |= ((buf[pos + m] & 0xFF) >>> shift) & BIT_MASK[count];
                    return result;
                } else {
                    result |= ((buf[pos + m] & 0xFF) & BIT_MASK[l]) << (-shift);
                    count -= l;
                    m++;
                    l = 8;
                }
            }
            return result;
        }

        void clearBits(int count) {
            while (count > 0) {
                if (pos >= end) {
                    break;
                }
                if (left - count >= 0) {
                    left -= count;
                    if (left == 0) {
                        pos++;
                        left = 8;
                    }
                    break;
                } else {
                    count -= left;
                    pos++;
                    left = 8;
                }
            }
        }
    }

    /** Mixed-radix complex FFT matching reference dradec.c (64-pt and 512-pt). */
    private static final class DraFft {
        final int n;
        final int[] ifac = new int[15];
        final float[] workRe;
        final float[] workIm;
        final float[] tabRe;
        final float[] tabIm;

        DraFft(int n) {
            this.n = n;
            this.workRe = new float[n];
            this.workIm = new float[n];
            this.tabRe = new float[n];
            this.tabIm = new float[n];
            init();
        }

        private void init() {
            final int[] ntryh = {3, 4, 2, 5};
            int nl = n;
            int nf = 0;
            int j = 0;
            int ntry = 0;

            while (nl != 1) {
                j++;
                ntry = (j <= 4) ? ntryh[j - 1] : (ntry + 2);
                while (true) {
                    int nq = nl / ntry;
                    int nr = nl - ntry * nq;
                    if (nr != 0) {
                        break;
                    }
                    nf++;
                    ifac[nf + 1] = ntry;
                    nl = nq;
                    if (ntry == 2 && nf != 1) {
                        for (int i = 2; i <= nf; i++) {
                            int ib = nf - i + 2;
                            ifac[ib + 1] = ifac[ib];
                        }
                        ifac[2] = 2;
                    }
                    if (nl == 1) {
                        break;
                    }
                }
            }
            ifac[0] = n;
            ifac[1] = nf;

            float argh = (float) (2.0 * Math.PI / n);
            int i = 0;
            int l1 = 1;
            for (int k1 = 1; k1 <= nf; k1++) {
                int ip = ifac[k1 + 1];
                int ld = 0;
                int l2 = l1 * ip;
                int ido = n / l2;
                int ipm = ip - 1;
                for (int jj = 0; jj < ipm; jj++) {
                    int i1 = i;
                    tabRe[i] = 1.0f;
                    tabIm[i] = 0.0f;
                    ld += l1;
                    float fi = 0f;
                    float argld = ld * argh;
                    for (int ii = 0; ii < ido; ii++) {
                        i++;
                        fi += 1f;
                        double arg = fi * argld;
                        tabRe[i] = (float) Math.cos(arg);
                        tabIm[i] = (float) Math.sin(arg);
                    }
                    if (ip > 5) {
                        tabRe[i1] = tabRe[i];
                        tabIm[i1] = tabIm[i];
                    }
                }
                l1 = l2;
            }
        }

        void process(float[] cRe, float[] cIm) {
            int nf = ifac[1];
            int na = 0;
            int l1 = 1;
            int iw = 0;
            for (int k1 = 2; k1 <= nf + 1; k1++) {
                int ip = ifac[k1];
                int l2 = ip * l1;
                int ido = n / l2;
                if (ip == 4) {
                    int ix2 = iw + ido;
                    int ix3 = ix2 + ido;
                    if (na == 0) {
                        pass4(ido, l1, cRe, cIm, workRe, workIm, iw, ix2, ix3);
                    } else {
                        pass4(ido, l1, workRe, workIm, cRe, cIm, iw, ix2, ix3);
                    }
                    na = 1 - na;
                } else if (ip == 2) {
                    if (na == 0) {
                        pass2(ido, l1, cRe, cIm, workRe, workIm, iw);
                    } else {
                        pass2(ido, l1, workRe, workIm, cRe, cIm, iw);
                    }
                    na = 1 - na;
                } else if (ip == 3) {
                    int ix2 = iw + ido;
                    if (na == 0) {
                        pass3(ido, l1, cRe, cIm, workRe, workIm, iw, ix2);
                    } else {
                        pass3(ido, l1, workRe, workIm, cRe, cIm, iw, ix2);
                    }
                    na = 1 - na;
                } else if (ip == 5) {
                    int ix2 = iw + ido;
                    int ix3 = ix2 + ido;
                    int ix4 = ix3 + ido;
                    if (na == 0) {
                        pass5(ido, l1, cRe, cIm, workRe, workIm, iw, ix2, ix3, ix4);
                    } else {
                        pass5(ido, l1, workRe, workIm, cRe, cIm, iw, ix2, ix3, ix4);
                    }
                    na = 1 - na;
                }
                l1 = l2;
                iw += (ip - 1) * ido;
            }
            if (na != 0) {
                System.arraycopy(workRe, 0, cRe, 0, n);
                System.arraycopy(workIm, 0, cIm, 0, n);
            }
        }

        private void pass2(int ido, int l1, float[] ccRe, float[] ccIm, float[] chRe, float[] chIm, int wa) {
            if (ido == 1) {
                for (int k = 0; k < l1; k++) {
                    int ah = 2 * k;
                    int ac = 4 * k;
                    chRe[ah] = ccRe[ac] + ccRe[ac + 1];
                    chRe[ah + l1] = ccRe[ac] - ccRe[ac + 1];
                    chIm[ah] = ccIm[ac] + ccIm[ac + 1];
                    chIm[ah + l1] = ccIm[ac] - ccIm[ac + 1];
                }
            } else {
                int l1Ido = l1 * ido;
                for (int k = 0; k < l1; k++) {
                    int ah = k * ido;
                    int ac = 2 * k * ido;
                    for (int i = 0; i < ido; i++) {
                        chRe[ah + i] = ccRe[ac + i] + ccRe[ac + i + ido];
                        float t2Re = ccRe[ac + i] - ccRe[ac + i + ido];
                        chIm[ah + i] = ccIm[ac + i] + ccIm[ac + i + ido];
                        float t2Im = ccIm[ac + i] - ccIm[ac + i + ido];
                        float wRe = tabRe[wa + i];
                        float wIm = tabIm[wa + i];
                        // ComplexMult(&chIm, &chRe, t2Im, t2Re, wRe, wIm)
                        chIm[ah + i + l1Ido] = t2Im * wRe + t2Re * wIm;
                        chRe[ah + i + l1Ido] = t2Re * wRe - t2Im * wIm;
                    }
                }
            }
        }

        private void pass3(int ido, int l1, float[] ccRe, float[] ccIm, float[] chRe, float[] chIm, int wa1, int wa2) {
            final float taur = -0.5f;
            final float taui = 0.866025403784439f;
            if (ido == 1) {
                for (int k = 0; k < l1; k++) {
                    int ac = 3 * k + 1;
                    int ah = k;
                    float t2Re = ccRe[ac] + ccRe[ac + 1];
                    float t2Im = ccIm[ac] + ccIm[ac + 1];
                    float c2Re = ccRe[ac - 1] + t2Re * taur;
                    float c2Im = ccIm[ac - 1] + t2Im * taur;
                    chRe[ah] = ccRe[ac - 1] + t2Re;
                    chIm[ah] = ccIm[ac - 1] + t2Im;
                    float c3Re = (ccRe[ac] - ccRe[ac + 1]) * taui;
                    float c3Im = (ccIm[ac] - ccIm[ac + 1]) * taui;
                    chRe[ah + l1] = c2Re - c3Im;
                    chIm[ah + l1] = c2Im + c3Re;
                    chRe[ah + 2 * l1] = c2Re + c3Im;
                    chIm[ah + 2 * l1] = c2Im - c3Re;
                }
            } else {
                int l1Ido = l1 * ido;
                int l2Ido = 2 * l1Ido;
                for (int k = 0; k < l1; k++) {
                    for (int i = 0; i < ido; i++) {
                        int ac = i + (3 * k + 1) * ido;
                        int ah = i + k * ido;
                        float t2Re = ccRe[ac] + ccRe[ac + ido];
                        float c2Re = ccRe[ac - ido] + t2Re * taur;
                        float t2Im = ccIm[ac] + ccIm[ac + ido];
                        float c2Im = ccIm[ac - ido] + t2Im * taur;
                        chRe[ah] = ccRe[ac - ido] + t2Re;
                        chIm[ah] = ccIm[ac - ido] + t2Im;
                        float c3Re = (ccRe[ac] - ccRe[ac + ido]) * taui;
                        float c3Im = (ccIm[ac] - ccIm[ac + ido]) * taui;
                        float d2Re = c2Re - c3Im;
                        float d3Im = c2Im - c3Re;
                        float d3Re = c2Re + c3Im;
                        float d2Im = c2Im + c3Re;
                        float w1Re = tabRe[wa1 + i], w1Im = tabIm[wa1 + i];
                        float w2Re = tabRe[wa2 + i], w2Im = tabIm[wa2 + i];
                        chIm[ah + l1Ido] = d2Im * w1Re + d2Re * w1Im;
                        chRe[ah + l1Ido] = d2Re * w1Re - d2Im * w1Im;
                        chIm[ah + l2Ido] = d3Im * w2Re + d3Re * w2Im;
                        chRe[ah + l2Ido] = d3Re * w2Re - d3Im * w2Im;
                    }
                }
            }
        }

        private void pass4(int ido, int l1, float[] ccRe, float[] ccIm, float[] chRe, float[] chIm, int wa1, int wa2, int wa3) {
            if (ido == 1) {
                for (int k = 0; k < l1; k++) {
                    int ac = 4 * k;
                    int ah = k;
                    float t2Re = ccRe[ac] + ccRe[ac + 2];
                    float t1Re = ccRe[ac] - ccRe[ac + 2];
                    float t2Im = ccIm[ac] + ccIm[ac + 2];
                    float t1Im = ccIm[ac] - ccIm[ac + 2];
                    float t3Re = ccRe[ac + 1] + ccRe[ac + 3];
                    float t4Im = ccRe[ac + 1] - ccRe[ac + 3];
                    float t3Im = ccIm[ac + 3] + ccIm[ac + 1];
                    float t4Re = ccIm[ac + 3] - ccIm[ac + 1];

                    chRe[ah] = t2Re + t3Re;
                    chRe[ah + 2 * l1] = t2Re - t3Re;
                    chIm[ah] = t2Im + t3Im;
                    chIm[ah + 2 * l1] = t2Im - t3Im;

                    chRe[ah + l1] = t1Re + t4Re;
                    chRe[ah + 3 * l1] = t1Re - t4Re;
                    chIm[ah + l1] = t1Im + t4Im;
                    chIm[ah + 3 * l1] = t1Im - t4Im;
                }
            } else {
                int l1Ido = l1 * ido;
                int l2Ido = 2 * l1Ido;
                int l3Ido = 3 * l1Ido;
                int ido2 = 2 * ido;
                int ido3 = 3 * ido;
                for (int k = 0; k < l1; k++) {
                    int ac = 4 * k * ido;
                    int ah = k * ido;
                    for (int i = 0; i < ido; i++) {
                        int a0 = ac + i;
                        int a1 = a0 + ido;
                        int a2 = a0 + ido2;
                        int a3 = a0 + ido3;
                        float t2Re = ccRe[a0] + ccRe[a2];
                        float t1Re = ccRe[a0] - ccRe[a2];
                        float t2Im = ccIm[a0] + ccIm[a2];
                        float t1Im = ccIm[a0] - ccIm[a2];
                        float t3Re = ccRe[a1] + ccRe[a3];
                        float t4Im = ccRe[a1] - ccRe[a3];
                        float t3Im = ccIm[a3] + ccIm[a1];
                        float t4Re = ccIm[a3] - ccIm[a1];

                        float c2Re = t1Re + t4Re;
                        float c4Re = t1Re - t4Re;
                        float c2Im = t1Im + t4Im;
                        float c4Im = t1Im - t4Im;

                        chRe[ah + i] = t2Re + t3Re;
                        float c3Re = t2Re - t3Re;
                        chIm[ah + i] = t2Im + t3Im;
                        float c3Im = t2Im - t3Im;

                        float w1Re = tabRe[wa1 + i], w1Im = tabIm[wa1 + i];
                        float w2Re = tabRe[wa2 + i], w2Im = tabIm[wa2 + i];
                        float w3Re = tabRe[wa3 + i], w3Im = tabIm[wa3 + i];
                        chIm[ah + i + l1Ido] = c2Im * w1Re + c2Re * w1Im;
                        chRe[ah + i + l1Ido] = c2Re * w1Re - c2Im * w1Im;
                        chIm[ah + i + l2Ido] = c3Im * w2Re + c3Re * w2Im;
                        chRe[ah + i + l2Ido] = c3Re * w2Re - c3Im * w2Im;
                        chIm[ah + i + l3Ido] = c4Im * w3Re + c4Re * w3Im;
                        chRe[ah + i + l3Ido] = c4Re * w3Re - c4Im * w3Im;
                    }
                }
            }
        }

        private void pass5(int ido, int l1, float[] ccRe, float[] ccIm, float[] chRe, float[] chIm, int wa1, int wa2, int wa3, int wa4) {
            final float tr11 = 0.309016994374947f;
            final float ti11 = 0.951056516295154f;
            final float tr12 = -0.809016994374947f;
            final float ti12 = 0.587785252292473f;
            if (ido == 1) {
                for (int k = 0; k < l1; k++) {
                    int ac = 5 * k + 1;
                    int ah = k;
                    float t2Re = ccRe[ac] + ccRe[ac + 3];
                    float t2Im = ccIm[ac] + ccIm[ac + 3];
                    float t3Re = ccRe[ac + 1] + ccRe[ac + 2];
                    float t3Im = ccIm[ac + 1] + ccIm[ac + 2];
                    float t4Re = ccRe[ac + 1] - ccRe[ac + 2];
                    float t4Im = ccIm[ac + 1] - ccIm[ac + 2];
                    float t5Re = ccRe[ac] - ccRe[ac + 3];
                    float t5Im = ccIm[ac] - ccIm[ac + 3];

                    chRe[ah] = ccRe[ac - 1] + t2Re + t3Re;
                    chIm[ah] = ccIm[ac - 1] + t2Im + t3Im;
                    float c2Re = ccRe[ac - 1] + t2Re * tr11 + t3Re * tr12;
                    float c2Im = ccIm[ac - 1] + t2Im * tr11 + t3Im * tr12;
                    float c3Re = ccRe[ac - 1] + t2Re * tr12 + t3Re * tr11;
                    float c3Im = ccIm[ac - 1] + t2Im * tr12 + t3Im * tr11;

                    float c5Re = ti11 * t5Re + ti12 * t4Re;
                    float c4Re = ti12 * t5Re - ti11 * t4Re;
                    float c5Im = ti11 * t5Im + ti12 * t4Im;
                    float c4Im = ti12 * t5Im - ti11 * t4Im;

                    chRe[ah + l1] = c2Re - c5Im;
                    chIm[ah + l1] = c2Im + c5Re;
                    chRe[ah + 2 * l1] = c3Re - c4Im;
                    chIm[ah + 2 * l1] = c3Im + c4Re;
                    chRe[ah + 3 * l1] = c3Re + c4Im;
                    chIm[ah + 3 * l1] = c3Im - c4Re;
                    chRe[ah + 4 * l1] = c2Re + c5Im;
                    chIm[ah + 4 * l1] = c2Im - c5Re;
                }
            } else {
                int l1Ido = l1 * ido;
                for (int k = 0; k < l1; k++) {
                    for (int i = 0; i < ido; i++) {
                        int ac = i + (k * 5 + 1) * ido;
                        int ah = i + k * ido;
                        float t2Re = ccRe[ac] + ccRe[ac + 3 * ido];
                        float t2Im = ccIm[ac] + ccIm[ac + 3 * ido];
                        float t3Re = ccRe[ac + ido] + ccRe[ac + 2 * ido];
                        float t3Im = ccIm[ac + ido] + ccIm[ac + 2 * ido];
                        float t4Re = ccRe[ac + ido] - ccRe[ac + 2 * ido];
                        float t4Im = ccIm[ac + ido] - ccIm[ac + 2 * ido];
                        float t5Re = ccRe[ac] - ccRe[ac + 3 * ido];
                        float t5Im = ccIm[ac] - ccIm[ac + 3 * ido];

                        chRe[ah] = ccRe[ac - ido] + t2Re + t3Re;
                        chIm[ah] = ccIm[ac - ido] + t2Im + t3Im;
                        float c2Re = ccRe[ac - ido] + t2Re * tr11 + t3Re * tr12;
                        float c2Im = ccIm[ac - ido] + t2Im * tr11 + t3Im * tr12;
                        float c3Re = ccRe[ac - ido] + t2Re * tr12 + t3Re * tr11;
                        float c3Im = ccIm[ac - ido] + t2Im * tr12 + t3Im * tr11;

                        float c5Re = ti11 * t5Re + ti12 * t4Re;
                        float c4Re = ti12 * t5Re - ti11 * t4Re;
                        float c5Im = ti11 * t5Im + ti12 * t4Im;
                        float c4Im = ti12 * t5Im - ti11 * t4Im;

                        float d2Im = c2Im + c5Re, d2Re = c2Re - c5Im;
                        float d3Im = c3Im + c4Re, d3Re = c3Re - c4Im;
                        float d4Im = c3Im - c4Re, d4Re = c3Re + c4Im;
                        float d5Im = c2Im - c5Re, d5Re = c2Re + c5Im;

                        float w1Re = tabRe[wa1 + i], w1Im = tabIm[wa1 + i];
                        float w2Re = tabRe[wa2 + i], w2Im = tabIm[wa2 + i];
                        float w3Re = tabRe[wa3 + i], w3Im = tabIm[wa3 + i];
                        float w4Re = tabRe[wa4 + i], w4Im = tabIm[wa4 + i];

                        chIm[ah + l1Ido] = d2Im * w1Re + d2Re * w1Im;
                        chRe[ah + l1Ido] = d2Re * w1Re - d2Im * w1Im;
                        chIm[ah + 2 * l1Ido] = d3Im * w2Re + d3Re * w2Im;
                        chRe[ah + 2 * l1Ido] = d3Re * w2Re - d3Im * w2Im;
                        chIm[ah + 3 * l1Ido] = d4Im * w3Re + d4Re * w3Im;
                        chRe[ah + 3 * l1Ido] = d4Re * w3Re - d4Im * w3Im;
                        chIm[ah + 4 * l1Ido] = d5Im * w4Re + d5Re * w4Im;
                        chRe[ah + 4 * l1Ido] = d5Re * w4Re - d5Im * w4Im;
                    }
                }
            }
        }
    }

    private static final class DraMdct {
        final int n;
        final DraFft fft;
        final float[] scRe;
        final float[] scIm;
        final float[] z1Re;
        final float[] z1Im;

        DraMdct(int n, float[] scRe, float[] scIm) {
            this.n = n;
            this.fft = new DraFft(n / 4);
            this.scRe = scRe;
            this.scIm = scIm;
            this.z1Re = new float[n / 4];
            this.z1Im = new float[n / 4];
        }

        void imdct(float[] xIn, int inOff, float[] xOut, int outOff) {
            int n2 = n >> 1;
            int n4 = n >> 2;
            int n8 = n >> 3;

            for (int k = 0; k < n4; k++) {
                float x1 = xIn[inOff + 2 * k];
                float x2 = xIn[inOff + n2 - 1 - 2 * k];
                float c1 = scRe[k];
                float c2 = scIm[k];
                z1Im[k] = x1 * c1 + x2 * c2;
                z1Re[k] = x2 * c1 - x1 * c2;
            }

            fft.process(z1Re, z1Im);

            for (int k = 0; k < n4; k++) {
                float xRe = z1Re[k];
                float xIm = z1Im[k];
                float c1 = scRe[k];
                float c2 = scIm[k];
                z1Im[k] = xIm * c1 + xRe * c2;
                z1Re[k] = xRe * c1 - xIm * c2;
            }

            for (int k = 0; k < n8; k += 2) {
                xOut[outOff + 2 * k] = z1Im[n8 + k];
                xOut[outOff + 2 + 2 * k] = z1Im[n8 + 1 + k];

                xOut[outOff + 1 + 2 * k] = -z1Re[n8 - 1 - k];
                xOut[outOff + 3 + 2 * k] = -z1Re[n8 - 2 - k];

                xOut[outOff + n4 + 2 * k] = z1Re[k];
                xOut[outOff + n4 + 2 + 2 * k] = z1Re[1 + k];

                xOut[outOff + n4 + 1 + 2 * k] = -z1Im[n4 - 1 - k];
                xOut[outOff + n4 + 3 + 2 * k] = -z1Im[n4 - 2 - k];

                xOut[outOff + n2 + 2 * k] = z1Re[n8 + k];
                xOut[outOff + n2 + 2 + 2 * k] = z1Re[n8 + 1 + k];

                xOut[outOff + n2 + 1 + 2 * k] = -z1Im[n8 - 1 - k];
                xOut[outOff + n2 + 3 + 2 * k] = -z1Im[n8 - 2 - k];

                xOut[outOff + n2 + n4 + 2 * k] = -z1Im[k];
                xOut[outOff + n2 + n4 + 2 + 2 * k] = -z1Im[1 + k];

                xOut[outOff + n2 + n4 + 1 + 2 * k] = z1Re[n4 - 1 - k];
                xOut[outOff + n2 + n4 + 3 + 2 * k] = z1Re[n4 - 2 - k];
            }
        }
    }

    private static final class Cluster {
        int blockNum;
        int bin0;
        int numBand;
        final int[] bandEdge = new int[MAX_BAND_NUM];
        final int[] bandIndex = new int[MAX_BAND_NUM];
        final int[] bandSumDiffOn = new int[MAX_BAND_NUM];
        final int[] bandJicStepIndex = new int[MAX_BAND_NUM];
        int maxActCb;
        final int[] qStepIndex = new int[MAX_BAND_NUM];
        int sumDiffAllOff;
    }

    private static final class ChannelState {
        int winType;
        int lastWinType;
        int numCluster;
        final int[] blockWinType = new int[MAX_BLOCK_NUM];
        final Cluster[] clusters = new Cluster[MAX_CLUSTER_NUM];
        final float[] overlay = new float[FACTOR_NUM];
        final float[] samples = new float[FACTOR_NUM];
        final float[] factor = new float[FACTOR_NUM];
        final float[] deinterlaceFactor = new float[FACTOR_NUM];

        ChannelState() {
            for (int i = 0; i < MAX_CLUSTER_NUM; i++) {
                clusters[i] = new Cluster();
            }
        }

        void resetOverlap() {
            Arrays.fill(overlay, 0f);
            lastWinType = 0;
        }
    }

    private final DraTables tables;
    private final DraMdct mdct256;
    private final DraMdct mdct2048;
    private final BitReader bs = new BitReader();
    private final FrameHeader header = new FrameHeader();
    private final FrameHeader tempHeader = new FrameHeader();
    private final ChannelState[] channels = new ChannelState[MAX_CHANNELS];
    private final int[] bins = new int[FACTOR_NUM];
    private final float[] fOut = new float[FACTOR_NUM * 2];
    private int frameCount = 0;

    public DraDecoder(DraTables tables) {
        this.tables = tables;
        this.mdct256 = new DraMdct(256, tables.mdct256Re, tables.mdct256Im);
        this.mdct2048 = new DraMdct(2048, tables.mdct2048Re, tables.mdct2048Im);
        for (int i = 0; i < MAX_CHANNELS; i++) {
            channels[i] = new ChannelState();
        }
    }

    public void reset() {
        frameCount = 0;
        for (int i = 0; i < MAX_CHANNELS; i++) {
            channels[i].resetOverlap();
        }
    }

    public int getSampleRate() {
        return header.getSampleRate();
    }

    public int getChannelCount() {
        return header.getChannelCount();
    }

    public int getFrameCount() {
        return frameCount;
    }

    /**
     * Parses a DRA frame header starting at {@code data[offset]} (must begin with sync word 0x7FFF).
     * Returns true if valid and fills {@code out}.
     */
    public static boolean parseHeader(byte[] data, int offset, int length, FrameHeader out) {
        if (data == null || length < 6 || offset < 0 || offset + length > data.length) {
            return false;
        }
        if ((data[offset] & 0xFF) != 0x7F || (data[offset + 1] & 0xFF) != 0xFF) {
            return false;
        }
        BitReader reader = new BitReader();
        reader.init(data, offset + 2, length - 2);
        return parseHeaderBitstream(reader, out);
    }

    private static boolean parseHeaderBitstream(BitReader reader, FrameHeader h) {
        h.frameHeaderType = reader.getBits1();
        h.numWord = reader.getBits(h.frameHeaderType == 0 ? 10 : 13);
        h.numBlockPerFrame = 1 << reader.getBits(2);
        h.sampleRateIndex = reader.getBits(4);
        h.numNormalChannel = reader.getBits(h.frameHeaderType == 0 ? 3 : 6) + 1;
        h.numLfeChannel = reader.getBits(h.frameHeaderType == 0 ? 1 : 2);
        h.auxData = reader.getBits1();
        if (h.frameHeaderType == 0) {
            if (h.numNormalChannel > 1) {
                h.useSumDiff = reader.getBits1();
                h.useJic = reader.getBits1();
            } else {
                h.useSumDiff = 0;
                h.useJic = 0;
            }
            if (h.useJic != 0) {
                h.jicCb = reader.getBits(5) + 1;
            } else {
                h.jicCb = 0;
            }
        } else {
            h.useSumDiff = 0;
            h.useJic = 0;
            h.jicCb = 0;
        }
        if (h.sampleRateIndex < 0 || h.sampleRateIndex >= SAMPLE_RATE_TABLE.length) {
            return false;
        }
        if (h.numWord < 2) {
            return false;
        }
        int totalCh = h.numNormalChannel + h.numLfeChannel;
        if (totalCh < 1 || totalCh > MAX_CHANNELS) {
            return false;
        }
        return h.numBlockPerFrame == MAX_BLOCK_NUM;
    }

    private static boolean isShortWin(int winType) {
        return winType > WIN_LONG_BRIEF2SHORT;
    }

    private int huffmanDecode(DraTables.HuffmanCodebook book) {
        int idx0 = bs.showBits(book.l0);
        if (idx0 < 0 || idx0 >= book.l0Items.length) {
            return -1;
        }
        int res = book.l0Items[idx0];
        if (res == -1) {
            return -1;
        } else if (res < -1) {
            bs.clearBits(book.l0);
            if (book.l1Items == null) {
                return -1;
            }
            int idx1 = bs.showBits(book.l1);
            int subIdx = -(res + 2);
            if (subIdx < 0 || subIdx >= book.l1Items.length) {
                return -1;
            }
            short[] sub = book.l1Items[subIdx];
            if (idx1 < 0 || idx1 >= sub.length) {
                return -1;
            }
            res = sub[idx1];
            if (res == -1) {
                return -1;
            }
        }
        bs.clearBits(res >> S_BIT);
        return res & S_BIT_MASK;
    }

    private int huffmanDecodeDiff(DraTables.HuffmanCodebook book, int prevIndex) {
        int diff = huffmanDecode(book);
        if (diff < 0) {
            return -1;
        }
        return (prevIndex + diff) % book.size;
    }

    private int huffmanDecodeRecursive(DraTables.HuffmanCodebook book) {
        int k = -1;
        int idx;
        int limit = 256; // guard against malformed infinite escape loop
        do {
            if (--limit < 0) {
                return -1;
            }
            k++;
            idx = huffmanDecode(book);
            if (idx < 0) {
                return -1;
            }
        } while (idx == book.size - 1);
        return k * (book.size - 1) + idx;
    }

    private boolean parseWinSequence(int ch) {
        ChannelState channel = channels[ch];
        if (ch == 0 || (header.useSumDiff == 0 && header.useJic == 0)) {
            int winType = bs.getBits(4);
            if (winType < 0 || winType >= tables.winTables.length) {
                return false;
            }
            channel.winType = winType;
            if (isShortWin(winType)) {
                int numCluster = bs.getBits(2) + 1;
                if (numCluster >= MAX_CLUSTER_NUM) {
                    return false;
                }
                channel.numCluster = numCluster;
                int num = 0;
                int cl;
                for (cl = 0; cl < numCluster - 1; cl++) {
                    int k = huffmanDecode(tables.codebooks[1]);
                    if (k < 0) {
                        return false;
                    }
                    k++;
                    channel.clusters[cl].bin0 = num * 128;
                    channel.clusters[cl].blockNum = k;
                    num += k;
                }
                if (num > header.numBlockPerFrame - 1) {
                    return false;
                }
                channel.clusters[cl].bin0 = num * 128;
                channel.clusters[cl].blockNum = header.numBlockPerFrame - num;
            } else {
                channel.numCluster = 1;
                channel.clusters[0].bin0 = 0;
                channel.clusters[0].blockNum = 1;
            }
        } else {
            ChannelState ch0 = channels[0];
            channel.winType = ch0.winType;
            channel.numCluster = ch0.numCluster;
            for (int cl = 0; cl < channel.numCluster; cl++) {
                channel.clusters[cl].bin0 = ch0.clusters[cl].bin0;
                channel.clusters[cl].blockNum = ch0.clusters[cl].blockNum;
            }
        }
        for (int cl = 0; cl < channel.numCluster; cl++) {
            channel.clusters[cl].sumDiffAllOff = 1;
        }
        return true;
    }

    private boolean parseCodeBook(int ch) {
        ChannelState channel = channels[ch];
        boolean shortWin = isShortWin(channel.winType);
        DraTables.HuffmanCodebook edgeBook = shortWin ? tables.codebooks[3] : tables.codebooks[2];
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            int numBand = bs.getBits(5);
            if (numBand > MAX_BAND_NUM) {
                return false;
            }
            cluster.numBand = numBand;
            int last = 0;
            for (int ba = 0; ba < numBand; ba++) {
                int k = huffmanDecodeRecursive(edgeBook);
                if (k < 0) {
                    return false;
                }
                k += last + 1;
                cluster.bandEdge[ba] = k;
                last = k;
            }
        }

        DraTables.HuffmanCodebook idxBook = shortWin ? tables.codebooks[5] : tables.codebooks[4];
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            if (cluster.numBand > 0) {
                int last = bs.getBits(4);
                cluster.bandIndex[0] = last;
                for (int ba = 1; ba < cluster.numBand; ba++) {
                    int k = huffmanDecode(idxBook);
                    if (k < 0) {
                        return false;
                    }
                    k -= (k > 8) ? 8 : 9;
                    k += last;
                    cluster.bandIndex[ba] = k;
                    last = k;
                }
            }
        }
        return true;
    }

    private boolean computeActCb(int ch) {
        ChannelState channel = channels[ch];
        int[] edgeTable = (isShortWin(channel.winType) ? tables.freqBandSEdge : tables.freqBandLEdge)[header.sampleRateIndex];
        int maxNum = edgeTable[edgeTable.length - 1];
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            int numBand = cluster.numBand;
            if (numBand == 0) {
                cluster.maxActCb = 0;
                continue;
            }
            int maxBin = cluster.bandEdge[numBand - 1] * 4;
            int num = (maxBin + cluster.blockNum - 1) / cluster.blockNum;
            if (num > maxNum) {
                return false;
            }
            int cb = 0;
            while (cb + 1 < edgeTable.length && edgeTable[cb + 1] < num) {
                cb++;
            }
            if (cb + 1 > MAX_BAND_NUM) {
                return false;
            }
            cluster.maxActCb = cb + 1;
        }
        return true;
    }

    private boolean parseQIndex(int ch) {
        int huffDiffIndex = 0;
        ChannelState channel = channels[ch];
        boolean shortWin = isShortWin(channel.winType);
        DraTables.HuffmanCodebook[] bookTables = shortWin ? tables.sTables : tables.lTables;
        DraTables.HuffmanCodebook quotientBook = shortWin ? tables.codebooks[9] : tables.codebooks[8];

        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            int start = cluster.bin0;
            for (int ba = 0; ba < cluster.numBand; ba++) {
                int end = cluster.bin0 + cluster.bandEdge[ba] * 4;
                if (start < 0 || end < start || end > FACTOR_NUM) {
                    return false;
                }
                int select = cluster.bandIndex[ba];
                if (select == 0) {
                    for (int bin = start; bin < end; bin++) {
                        bins[bin] = 0;
                    }
                } else {
                    select--;
                    if (select < 0 || select > 8) {
                        return false;
                    }
                    DraTables.HuffmanCodebook book = bookTables[select];
                    if (select == 8) {
                        int maxIndex = book.numCodes - 1;
                        int ctrl = 0;
                        for (int bin = start; bin < end; bin++) {
                            int k = huffmanDecode(book);
                            if (k < 0) {
                                return false;
                            }
                            if (k == maxIndex) {
                                ctrl++;
                            }
                            bins[bin] = k;
                        }
                        if (ctrl > 0) {
                            huffDiffIndex = huffmanDecodeDiff(quotientBook, huffDiffIndex);
                            if (huffDiffIndex < 0) {
                                return false;
                            }
                            int qWidth = huffDiffIndex + 1;
                            for (int bin = start; bin < end; bin++) {
                                if (bins[bin] == maxIndex) {
                                    bins[bin] *= (bs.getBits(qWidth) + 1);
                                    int k = huffmanDecode(book);
                                    if (k < 0) {
                                        return false;
                                    }
                                    bins[bin] += k;
                                }
                            }
                        }
                    } else if (book.dim > 1) {
                        for (int bin = start; bin < end; bin += book.dim) {
                            int qIndex = huffmanDecode(book);
                            if (qIndex < 0) {
                                return false;
                            }
                            for (int k = 0; k < book.dim; k++) {
                                if (bin + k < end) {
                                    bins[bin + k] = qIndex % book.numCodes;
                                }
                                qIndex /= book.numCodes;
                            }
                        }
                    } else {
                        for (int bin = start; bin < end; bin++) {
                            int k = huffmanDecode(book);
                            if (k < 0) {
                                return false;
                            }
                            bins[bin] = k;
                        }
                    }

                    if (book.size != 256) {
                        int half = book.numCodes / 2;
                        for (int bin = start; bin < end; bin++) {
                            bins[bin] -= half;
                        }
                    } else {
                        for (int bin = start; bin < end; bin++) {
                            if (bins[bin] != 0) {
                                int sign = bs.getBits1();
                                if (sign == 0) {
                                    bins[bin] = -bins[bin];
                                }
                            }
                        }
                    }
                }
                start = end;
            }
        }
        return true;
    }

    private boolean parseQStepIndex(int ch) {
        int huffDiffIndex = 0;
        ChannelState channel = channels[ch];
        DraTables.HuffmanCodebook book = isShortWin(channel.winType) ? tables.codebooks[7] : tables.codebooks[6];
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            for (int ba = 0; ba < cluster.maxActCb; ba++) {
                huffDiffIndex = huffmanDecodeDiff(book, huffDiffIndex);
                if (huffDiffIndex < 0 || huffDiffIndex >= tables.qStepTable.length) {
                    return false;
                }
                cluster.qStepIndex[ba] = huffDiffIndex;
            }
        }
        return true;
    }

    private boolean inverseQuant(int ch) {
        ChannelState channel = channels[ch];
        int[] edgeTable = (isShortWin(channel.winType) ? tables.freqBandSEdge : tables.freqBandLEdge)[header.sampleRateIndex];
        float[] qStep = tables.qStepTable;
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            for (int ba = 0; ba < cluster.maxActCb; ba++) {
                if (ba + 1 >= edgeTable.length) {
                    return false;
                }
                int start = cluster.bin0 + cluster.blockNum * edgeTable[ba];
                int end = cluster.bin0 + cluster.blockNum * edgeTable[ba + 1];
                if (start < 0 || start >= FACTOR_NUM || end > FACTOR_NUM) {
                    return false;
                }
                float step = qStep[cluster.qStepIndex[ba]];
                for (int bin = start; bin < end; bin++) {
                    channel.factor[bin] = bins[bin] * step;
                }
            }
        }
        return true;
    }

    private boolean parseSumDiff(int ch) {
        ChannelState channel = channels[ch];
        ChannelState sumChannel = channels[ch - 1];
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            int maxActCbSum = sumChannel.clusters[cl].maxActCb;
            int maxCb = Math.max(maxActCbSum, cluster.maxActCb);
            if (header.jicCb > 0) {
                maxCb = Math.min(maxCb, header.jicCb);
            }
            if (maxCb > MAX_BAND_NUM) {
                maxCb = MAX_BAND_NUM;
            }
            if (maxCb > 0) {
                cluster.sumDiffAllOff = bs.getBits1();
                if (cluster.sumDiffAllOff == 0) {
                    for (int ba = 0; ba < maxCb; ba++) {
                        cluster.bandSumDiffOn[ba] = bs.getBits1();
                    }
                } else {
                    for (int ba = 0; ba < maxCb; ba++) {
                        cluster.bandSumDiffOn[ba] = 0;
                    }
                }
            }
        }
        return true;
    }

    private boolean parseJicScale(int ch) {
        int huffDiffIndex = 57;
        ChannelState channel = channels[ch];
        ChannelState srcChannel = channels[0];
        DraTables.HuffmanCodebook book = isShortWin(channel.winType) ? tables.codebooks[7] : tables.codebooks[6];
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            int maxActCb = Math.min(srcChannel.clusters[cl].maxActCb, MAX_BAND_NUM);
            for (int ba = header.jicCb; ba < maxActCb; ba++) {
                huffDiffIndex = huffmanDecodeDiff(book, huffDiffIndex);
                if (huffDiffIndex < 0 || huffDiffIndex >= tables.qStepTableJic.length) {
                    return false;
                }
                cluster.bandJicStepIndex[ba] = huffDiffIndex;
            }
        }
        return true;
    }

    private void applyJic(int ch) {
        if (ch == 0) {
            return;
        }
        ChannelState channel = channels[ch];
        ChannelState srcChannel = channels[0];
        int[] edgeTable = (isShortWin(channel.winType) ? tables.freqBandSEdge : tables.freqBandLEdge)[header.sampleRateIndex];
        float[] qStepJic = tables.qStepTableJic;
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            int maxActCb = Math.min(srcChannel.clusters[cl].maxActCb, Math.min(MAX_BAND_NUM, edgeTable.length - 1));
            for (int ba = header.jicCb; ba < maxActCb; ba++) {
                int start = cluster.bin0 + cluster.blockNum * edgeTable[ba];
                int end = cluster.bin0 + cluster.blockNum * edgeTable[ba + 1];
                if (start < 0 || end > FACTOR_NUM) {
                    continue;
                }
                int stepIdx = cluster.bandJicStepIndex[ba];
                float step = (stepIdx >= 0 && stepIdx < qStepJic.length) ? qStepJic[stepIdx] : 1.0f;
                for (int bin = start; bin < end; bin++) {
                    channel.factor[bin] = srcChannel.factor[bin] * step;
                }
            }
        }
    }

    private void applySumDiff(int ch) {
        ChannelState channel = channels[ch];
        ChannelState sumChannel = channels[ch - 1];
        int[] edgeTable = (isShortWin(channel.winType) ? tables.freqBandSEdge : tables.freqBandLEdge)[header.sampleRateIndex];
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            int maxActCb = Math.max(sumChannel.clusters[cl].maxActCb, cluster.maxActCb);
            if (header.jicCb > 0) {
                maxActCb = Math.min(maxActCb, header.jicCb);
            }
            maxActCb = Math.min(maxActCb, Math.min(MAX_BAND_NUM, edgeTable.length - 1));
            if (cluster.sumDiffAllOff == 0) {
                for (int ba = 0; ba < maxActCb; ba++) {
                    if (cluster.bandSumDiffOn[ba] != 0) {
                        int start = cluster.bin0 + cluster.blockNum * edgeTable[ba];
                        int end = cluster.bin0 + cluster.blockNum * edgeTable[ba + 1];
                        if (start < 0 || end > FACTOR_NUM) {
                            continue;
                        }
                        for (int bin = start; bin < end; bin++) {
                            float fSum = sumChannel.factor[bin] + channel.factor[bin];
                            float fDiff = sumChannel.factor[bin] - channel.factor[bin];
                            sumChannel.factor[bin] = fSum;
                            channel.factor[bin] = fDiff;
                        }
                    }
                }
            }
        }
    }

    private void deinterlaceFactor(int ch) {
        ChannelState channel = channels[ch];
        if (!isShortWin(channel.winType)) {
            return;
        }
        for (int cl = 0; cl < channel.numCluster; cl++) {
            Cluster cluster = channel.clusters[cl];
            for (int bl = 0; bl < cluster.blockNum; bl++) {
                int q = cluster.bin0 + bl;
                int dst = cluster.bin0 + bl * 128;
                for (int n = 0; n < 128; n++, q += cluster.blockNum) {
                    if (dst + n < FACTOR_NUM && q < FACTOR_NUM) {
                        channel.deinterlaceFactor[dst + n] = channel.factor[q];
                    }
                }
            }
        }
    }

    private void computeShortWindowTypes(int ch) {
        ChannelState channel = channels[ch];
        if (!isShortWin(channel.winType)) {
            channel.blockWinType[0] = channel.winType;
            return;
        }

        if (channel.winType == WIN_SHORT_SHORT2SHORT || channel.winType == WIN_SHORT_SHORT2BRIEF) {
            channel.blockWinType[0] = (channel.lastWinType == WIN_SHORT_BRIEF2BRIEF)
                    ? WIN_SHORT_BRIEF2SHORT
                    : WIN_SHORT_SHORT2SHORT;
        } else {
            channel.blockWinType[0] = WIN_SHORT_BRIEF2BRIEF;
        }

        int nBlocks = header.numBlockPerFrame;
        for (int bl = 1; bl < nBlocks; bl++) {
            channel.blockWinType[bl] = WIN_SHORT_SHORT2SHORT;
        }
        int bl = 0;
        for (int cl = 0; cl < channel.numCluster - 1; cl++) {
            bl += channel.clusters[cl].blockNum;
            if (bl < nBlocks) {
                channel.blockWinType[bl] = WIN_SHORT_BRIEF2BRIEF;
            }
        }

        for (bl = 0; bl < nBlocks; bl++) {
            if (channel.blockWinType[bl] == WIN_SHORT_BRIEF2BRIEF) {
                if (bl > 0) {
                    if (channel.blockWinType[bl - 1] == WIN_SHORT_SHORT2SHORT) {
                        channel.blockWinType[bl - 1] = WIN_SHORT_SHORT2BRIEF;
                    }
                    if (channel.blockWinType[bl - 1] == WIN_SHORT_BRIEF2SHORT) {
                        channel.blockWinType[bl - 1] = WIN_SHORT_BRIEF2BRIEF;
                    }
                }
                if (bl < nBlocks - 1) {
                    if (channel.blockWinType[bl + 1] == WIN_SHORT_SHORT2SHORT) {
                        channel.blockWinType[bl + 1] = WIN_SHORT_BRIEF2SHORT;
                    }
                }
            }
        }

        bl = nBlocks - 1;
        boolean endsBrief = (channel.winType == WIN_SHORT_SHORT2BRIEF || channel.winType == WIN_SHORT_BRIEF2BRIEF);
        if (channel.blockWinType[bl] == WIN_SHORT_SHORT2SHORT && endsBrief) {
            channel.blockWinType[bl] = WIN_SHORT_SHORT2BRIEF;
        } else if (channel.blockWinType[bl] == WIN_SHORT_BRIEF2SHORT && endsBrief) {
            channel.blockWinType[bl] = WIN_SHORT_BRIEF2BRIEF;
        }
    }

    private void reconstructChannel(int ch) {
        ChannelState channel = channels[ch];
        if (!isShortWin(channel.winType)) {
            float[] winTable = tables.winTables[channel.winType];
            mdct2048.imdct(channel.factor, 0, fOut, 0);
            for (int i = 0; i < FACTOR_NUM; i++) {
                channel.samples[i] = fOut[i] * winTable[i] + channel.overlay[i];
            }
            for (int i = 0; i < FACTOR_NUM; i++) {
                channel.overlay[i] = fOut[FACTOR_NUM + i] * winTable[FACTOR_NUM + i];
            }
            channel.lastWinType = channel.winType;
        } else {
            int nBlocks = header.numBlockPerFrame;
            int n2 = nBlocks >> 1;
            int shortLen = FACTOR_NUM / nBlocks; // 128
            int shortLen2 = shortLen >> 1;       // 64
            int pos = (FACTOR_NUM - shortLen) >> 1; // 448

            float[] samples = channel.samples;
            float[] overlay = channel.overlay;
            System.arraycopy(overlay, 0, samples, 0, pos);

            int inOff = 0;
            int outOff = 0;
            int samplesOff = 0;
            int overlayOff = 0;
            float[] winTable = tables.winTables[channel.blockWinType[0]];
            float[] winTableLast;

            for (int i = 0; i < nBlocks; i++) {
                winTableLast = winTable;
                winTable = tables.winTables[channel.blockWinType[i]];

                mdct256.imdct(channel.deinterlaceFactor, inOff, fOut, outOff);
                int outLastOff = outOff - shortLen;

                if (i < n2) {
                    if (i == 0) {
                        samplesOff = pos;
                        overlayOff = pos;
                        for (int j = 0; j < shortLen; j++) {
                            samples[samplesOff + j] = overlay[overlayOff + j] + fOut[outOff + j] * winTable[j];
                        }
                    } else {
                        for (int j = 0; j < shortLen; j++) {
                            samples[samplesOff + j] =
                                    fOut[outLastOff + j] * winTableLast[shortLen + j]
                                            + fOut[outOff + j] * winTable[j];
                        }
                    }
                } else if (i == n2) {
                    for (int j = 0; j < shortLen2; j++) {
                        samples[samplesOff + j] =
                                fOut[outLastOff + j] * winTableLast[shortLen + j]
                                        + fOut[outOff + j] * winTable[j];
                    }
                    overlayOff = -shortLen2;
                    for (int j = shortLen2; j < shortLen; j++) {
                        overlay[overlayOff + j] =
                                fOut[outLastOff + j] * winTableLast[shortLen + j]
                                        + fOut[outOff + j] * winTable[j];
                    }
                } else {
                    for (int j = 0; j < shortLen; j++) {
                        overlay[overlayOff + j] =
                                fOut[outLastOff + j] * winTableLast[shortLen + j]
                                        + fOut[outOff + j] * winTable[j];
                    }
                    if (i == nBlocks - 1) {
                        int tailOutOff = outOff + shortLen;
                        int tailOvOff = overlayOff + shortLen;
                        for (int j = 0; j < shortLen; j++) {
                            overlay[tailOvOff + j] = fOut[tailOutOff + j] * winTable[shortLen + j];
                        }
                        int zeroStart = tailOvOff + shortLen;
                        if (zeroStart < FACTOR_NUM) {
                            Arrays.fill(overlay, zeroStart, FACTOR_NUM, 0f);
                        }
                        channel.lastWinType = channel.blockWinType[i];
                    }
                }

                inOff += shortLen;
                samplesOff += shortLen;
                outOff += (shortLen << 1);
                overlayOff += shortLen;
            }
        }
    }

    /**
     * Decodes a single DRA frame starting with sync word 0x7FFF.
     *
     * @param frame        input buffer containing at least one full DRA frame
     * @param offset       start offset of the DRA frame (must point at 0x7F 0xFF)
     * @param length       available input bytes from offset
     * @param pcmOut       output byte buffer for 16-bit little-endian interleaved PCM
     *                     (must have at least {@code 1024 * channelCount * 2} bytes from pcmOffset)
     * @param pcmOffset    destination offset in pcmOut
     * @param smpte51Order if true, remaps DRA 5.1 (L,R,Ls,Rs,C,LFE) to Android SMPTE 5.1 (L,R,C,LFE,Ls,Rs)
     * @return number of PCM bytes written, or -1 on invalid/corrupted frame
     */
    public int decodeFrame(
            byte[] frame,
            int offset,
            int length,
            byte[] pcmOut,
            int pcmOffset,
            boolean smpte51Order) {
        if (frame == null || length < 6 || offset < 0 || offset + length > frame.length) {
            return -1;
        }
        if ((frame[offset] & 0xFF) != 0x7F || (frame[offset + 1] & 0xFF) != 0xFF) {
            return -1;
        }
        bs.init(frame, offset + 2, length - 2);
        if (!parseHeaderBitstream(bs, tempHeader)) {
            return -1;
        }
        int frameBytes = tempHeader.getFrameSizeBytes();
        if (length < frameBytes) {
            return -1;
        }
        header.copyFrom(tempHeader);

        boolean ok = true;
        int nNorm = header.numNormalChannel;
        for (int ch = 0; ch < nNorm; ch++) {
            Arrays.fill(bins, 0);
            Arrays.fill(channels[ch].factor, 0f);

            if (!parseWinSequence(ch)
                    || !parseCodeBook(ch)
                    || !computeActCb(ch)
                    || !parseQIndex(ch)
                    || !parseQStepIndex(ch)) {
                ok = false;
                break;
            }
            if (header.useSumDiff != 0 && (ch & 1) == 1) {
                if (!parseSumDiff(ch)) {
                    ok = false;
                    break;
                }
            }
            if (!inverseQuant(ch)) {
                ok = false;
                break;
            }
            if (header.useJic != 0 && ch != 0) {
                if (!parseJicScale(ch)) {
                    ok = false;
                    break;
                }
                applyJic(ch);
            }
            if (header.useSumDiff != 0 && (ch & 1) == 1) {
                applySumDiff(ch);
                deinterlaceFactor(ch - 1);
                deinterlaceFactor(ch);
            } else {
                deinterlaceFactor(ch);
            }
            computeShortWindowTypes(ch);

            if (header.useSumDiff != 0) {
                if ((ch & 1) == 1) {
                    reconstructChannel(ch - 1);
                    reconstructChannel(ch);
                } else if (ch == nNorm - 1) {
                    // Unpaired last normal channel (e.g. Center in 5.1)
                    reconstructChannel(ch);
                }
            } else {
                reconstructChannel(ch);
            }
        }

        if (ok) {
            int totalCh = nNorm + header.numLfeChannel;
            for (int ch = nNorm; ch < totalCh; ch++) {
                Arrays.fill(bins, 0);
                Arrays.fill(channels[ch].factor, 0f);
                if (header.numBlockPerFrame == 8) {
                    channels[ch].winType = WIN_LONG_LONG2LONG;
                    channels[ch].numCluster = 1;
                    channels[ch].clusters[0].blockNum = 1;
                    channels[ch].clusters[0].bin0 = 0;
                } else {
                    channels[ch].winType = WIN_SHORT_SHORT2SHORT;
                    channels[ch].numCluster = 1;
                    channels[ch].clusters[0].blockNum = header.numBlockPerFrame;
                    channels[ch].clusters[0].bin0 = 0;
                }

                if (!parseCodeBook(ch)
                        || !computeActCb(ch)
                        || !parseQIndex(ch)
                        || !parseQStepIndex(ch)
                        || !inverseQuant(ch)) {
                    ok = false;
                    break;
                }
                computeShortWindowTypes(ch);
                deinterlaceFactor(ch);
                reconstructChannel(ch);
            }
        }

        if (!ok) {
            int totalCh = Math.min(nNorm + header.numLfeChannel, MAX_CHANNELS);
            for (int ch = 0; ch < totalCh; ch++) {
                channels[ch].resetOverlap();
            }
            return -1;
        }

        frameCount++;
        int totalCh = header.getChannelCount();
        int outBytes = SAMPLES_PER_FRAME * totalCh * 2;
        if (pcmOut == null || pcmOffset + outBytes > pcmOut.length) {
            return -1;
        }

        int p = pcmOffset;
        if (totalCh == 1) {
            float[] s0 = channels[0].samples;
            for (int i = 0; i < SAMPLES_PER_FRAME; i++) {
                int v = clip16(s0[i]);
                pcmOut[p++] = (byte) (v & 0xFF);
                pcmOut[p++] = (byte) ((v >> 8) & 0xFF);
            }
        } else if (totalCh == 2) {
            float[] s0 = channels[0].samples;
            float[] s1 = channels[1].samples;
            for (int i = 0; i < SAMPLES_PER_FRAME; i++) {
                int v0 = clip16(s0[i]);
                int v1 = clip16(s1[i]);
                pcmOut[p++] = (byte) (v0 & 0xFF);
                pcmOut[p++] = (byte) ((v0 >> 8) & 0xFF);
                pcmOut[p++] = (byte) (v1 & 0xFF);
                pcmOut[p++] = (byte) ((v1 >> 8) & 0xFF);
            }
        } else if (smpte51Order && nNorm == 5 && header.numLfeChannel == 1) {
            // DRA 5.1 bitstream order: L(0), R(1), Ls(2), Rs(3), C(4), LFE(5)
            // Android SMPTE 5.1 order: FL, FR, FC, LFE, BL, BR
            float[] sL = channels[0].samples;
            float[] sR = channels[1].samples;
            float[] sC = channels[4].samples;
            float[] sLfe = channels[5].samples;
            float[] sLs = channels[2].samples;
            float[] sRs = channels[3].samples;
            for (int i = 0; i < SAMPLES_PER_FRAME; i++) {
                p = writeSample16(pcmOut, p, clip16(sL[i]));
                p = writeSample16(pcmOut, p, clip16(sR[i]));
                p = writeSample16(pcmOut, p, clip16(sC[i]));
                p = writeSample16(pcmOut, p, clip16(sLfe[i]));
                p = writeSample16(pcmOut, p, clip16(sLs[i]));
                p = writeSample16(pcmOut, p, clip16(sRs[i]));
            }
        } else {
            for (int i = 0; i < SAMPLES_PER_FRAME; i++) {
                for (int ch = 0; ch < totalCh; ch++) {
                    p = writeSample16(pcmOut, p, clip16(channels[ch].samples[i]));
                }
            }
        }
        return outBytes;
    }

    private static int clip16(float sample) {
        if (sample > 32767.0f) return 32767;
        if (sample < -32768.0f) return -32768;
        return (int) sample;
    }

    private static int writeSample16(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >> 8) & 0xFF);
        return off + 2;
    }
}
