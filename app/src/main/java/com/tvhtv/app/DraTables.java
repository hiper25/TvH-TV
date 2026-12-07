/*
 * Pure Java DRA (GB/T 22726 / SJ/T 11368) static lookup table loader.
 *
 * Table data in assets/dra_tables.bin is derived from the MIT-licensed
 * reference DRA decoder (Copyright (c) 2021 maliwen2015, ffmpeg_cavs_dra).
 */
package com.tvhtv.app;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Immutable lookup tables for {@link DraDecoder}, loaded lazily once from
 * {@code assets/dra_tables.bin}.
 */
public final class DraTables {

    public static final class HuffmanCodebook {
        public final int index;
        public final int numCodes;
        public final int dim;
        public final int size;
        public final int l0;
        public final int l1;
        public final short[] l0Items;
        public final short[][] l1Items; // null when l1 == 0

        HuffmanCodebook(
                int index,
                int numCodes,
                int dim,
                int size,
                int l0,
                int l1,
                short[] l0Items,
                short[][] l1Items) {
            this.index = index;
            this.numCodes = numCodes;
            this.dim = dim;
            this.size = size;
            this.l0 = l0;
            this.l1 = l1;
            this.l0Items = l0Items;
            this.l1Items = l1Items;
        }
    }

    private static volatile DraTables cachedInstance;

    // 1-indexed [1..27] to match DRA spec / reference codebook numbering
    public final HuffmanCodebook[] codebooks;
    public final HuffmanCodebook[] lTables; // codebooks 10..18
    public final HuffmanCodebook[] sTables; // codebooks 19..27

    public final int[][] freqBandLEdge; // [13][]
    public final int[][] freqBandSEdge; // [13][]

    public final float[] qStepTable;    // [116]
    public final float[] qStepTableJic; // [116]

    public final float[] mdct2048Re;    // [512]
    public final float[] mdct2048Im;    // [512]
    public final float[] mdct256Re;     // [64]
    public final float[] mdct256Im;     // [64]

    public final float[][] winTables;   // [13][] (0..8: 2048, 9..12: 256)

    private DraTables(
            HuffmanCodebook[] codebooks,
            int[][] freqBandLEdge,
            int[][] freqBandSEdge,
            float[] qStepTable,
            float[] qStepTableJic,
            float[] mdct2048Re,
            float[] mdct2048Im,
            float[] mdct256Re,
            float[] mdct256Im,
            float[][] winTables) {
        this.codebooks = codebooks;
        this.lTables = new HuffmanCodebook[9];
        this.sTables = new HuffmanCodebook[9];
        for (int i = 0; i < 9; i++) {
            this.lTables[i] = codebooks[10 + i];
            this.sTables[i] = codebooks[19 + i];
        }
        this.freqBandLEdge = freqBandLEdge;
        this.freqBandSEdge = freqBandSEdge;
        this.qStepTable = qStepTable;
        this.qStepTableJic = qStepTableJic;
        this.mdct2048Re = mdct2048Re;
        this.mdct2048Im = mdct2048Im;
        this.mdct256Re = mdct256Re;
        this.mdct256Im = mdct256Im;
        this.winTables = winTables;
    }

    public static DraTables getCached() {
        return cachedInstance;
    }

    public static DraTables getOrLoad(InputStream rawStream) throws IOException {
        DraTables existing = cachedInstance;
        if (existing != null) {
            return existing;
        }
        synchronized (DraTables.class) {
            if (cachedInstance != null) {
                return cachedInstance;
            }
            DraTables loaded = load(rawStream);
            cachedInstance = loaded;
            return loaded;
        }
    }

    public static DraTables load(InputStream rawStream) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(rawStream, 16384));
        byte[] magic = new byte[4];
        in.readFully(magic);
        if (magic[0] != 'D' || magic[1] != 'R' || magic[2] != 'A' || magic[3] != 'T') {
            throw new IOException("Invalid dra_tables.bin magic");
        }
        int version = in.readUnsignedShort();
        if (version != 1) {
            throw new IOException("Unsupported dra_tables.bin version: " + version);
        }

        int numCodebooks = in.readUnsignedShort();
        if (numCodebooks != 27) {
            throw new IOException("Unexpected DRA codebook count: " + numCodebooks);
        }
        HuffmanCodebook[] codebooks = new HuffmanCodebook[numCodebooks + 1];
        for (int i = 1; i <= numCodebooks; i++) {
            int index = in.readShort();
            int numCodes = in.readShort();
            int dim = in.readShort();
            int size = in.readShort();
            int l0 = in.readShort();
            int l1 = in.readShort();
            int l0Len = in.readUnsignedShort();
            short[] l0Items = new short[l0Len];
            for (int k = 0; k < l0Len; k++) {
                l0Items[k] = in.readShort();
            }
            int l1Count = in.readUnsignedShort();
            int l1Inner = in.readUnsignedShort();
            short[][] l1Items = null;
            if (l1Count > 0) {
                l1Items = new short[l1Count][l1Inner];
                for (int r = 0; r < l1Count; r++) {
                    short[] row = l1Items[r];
                    for (int c = 0; c < l1Inner; c++) {
                        row[c] = in.readShort();
                    }
                }
            }
            codebooks[index] = new HuffmanCodebook(index, numCodes, dim, size, l0, l1, l0Items, l1Items);
        }

        int numFreqL = in.readUnsignedShort();
        int[][] freqL = new int[numFreqL][];
        for (int i = 0; i < numFreqL; i++) {
            int len = in.readUnsignedShort();
            int[] arr = new int[len];
            for (int k = 0; k < len; k++) {
                arr[k] = in.readUnsignedShort();
            }
            freqL[i] = arr;
        }

        int numFreqS = in.readUnsignedShort();
        int[][] freqS = new int[numFreqS][];
        for (int i = 0; i < numFreqS; i++) {
            int len = in.readUnsignedShort();
            int[] arr = new int[len];
            for (int k = 0; k < len; k++) {
                arr[k] = in.readUnsignedShort();
            }
            freqS[i] = arr;
        }

        int qStepLen = in.readUnsignedShort();
        float[] qStep = new float[qStepLen];
        for (int i = 0; i < qStepLen; i++) {
            qStep[i] = in.readFloat();
        }

        int qStepJicLen = in.readUnsignedShort();
        float[] qStepJic = new float[qStepJicLen];
        for (int i = 0; i < qStepJicLen; i++) {
            qStepJic[i] = in.readFloat();
        }

        int mdct2048Pairs = in.readUnsignedShort();
        float[] mdct2048Re = new float[mdct2048Pairs];
        float[] mdct2048Im = new float[mdct2048Pairs];
        for (int i = 0; i < mdct2048Pairs; i++) {
            mdct2048Re[i] = in.readFloat();
            mdct2048Im[i] = in.readFloat();
        }

        int mdct256Pairs = in.readUnsignedShort();
        float[] mdct256Re = new float[mdct256Pairs];
        float[] mdct256Im = new float[mdct256Pairs];
        for (int i = 0; i < mdct256Pairs; i++) {
            mdct256Re[i] = in.readFloat();
            mdct256Im[i] = in.readFloat();
        }

        int numWin = in.readUnsignedShort();
        float[][] winTables = new float[numWin][];
        for (int i = 0; i < numWin; i++) {
            int len = in.readUnsignedShort();
            float[] arr = new float[len];
            for (int k = 0; k < len; k++) {
                arr[k] = in.readFloat();
            }
            winTables[i] = arr;
        }

        return new DraTables(
                codebooks,
                freqL,
                freqS,
                qStep,
                qStepJic,
                mdct2048Re,
                mdct2048Im,
                mdct256Re,
                mdct256Im,
                winTables);
    }
}
