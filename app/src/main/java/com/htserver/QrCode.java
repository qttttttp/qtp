package com.htserver;

import android.graphics.Bitmap;

/**
 * 纯 Java 二维码生成器（QR Code 版本 1..10，纠错等级 M，Byte 模式）。
 * 不依赖任何第三方库，用于服务端生成「下载 ht遥控」二维码。
 * 算法与 python qrcode 库逐位对拍通过。
 */
public final class QrCode {
    // 版本 1..10，纠错等级 M 的分块表（每条为 {块数, 总码字, 数据码字} 若干组）
    private static final int[][] BLOCKS = {
        {1, 26, 16},
        {1, 44, 28},
        {1, 70, 44},
        {2, 50, 32},
        {2, 67, 43},
        {4, 43, 27},
        {4, 49, 31},
        {2, 60, 38, 2, 61, 39},
        {3, 58, 36, 2, 59, 37},
        {4, 69, 43, 1, 70, 44}
    };
    // 版本 1..10 的对齐图形中心坐标
    private static final int[][] ALIGN = {
        {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34},
        {6, 22, 38}, {6, 24, 42}, {6, 26, 46}, {6, 28, 50}
    };

    private final int version;
    private final boolean[][] m;

    private QrCode(int version, boolean[][] m) {
        this.version = version;
        this.m = m;
    }

    public int size() { return m.length; }
    public boolean dark(int r, int c) { return r >= 0 && c >= 0 && r < m.length && c < m.length && m[r][c]; }

    public static QrCode encode(String text) {
        return encode(text, 0);
    }

    public static QrCode encode(String text, int minVersion) {
        initGf();
        byte[] data = (text == null ? "" : text).getBytes(utf8());
        int v = Math.max(1, minVersion);
        while (v <= 10) {
            byte[] cw = encodeData(data, v);
            if (cw != null) return encodeVersion(cw, v);
            v++;
        }
        throw new IllegalArgumentException("QR text too long");
    }

    private static java.nio.charset.Charset utf8() {
        try { return java.nio.charset.Charset.forName("UTF-8"); }
        catch (Throwable t) { return java.nio.charset.Charset.defaultCharset(); }
    }

    private static int[][] groupSpec(int v) {
        int[] b = BLOCKS[v - 1];
        int n = b.length / 3;
        int[][] out = new int[n][3];
        for (int i = 0; i < n; i++) {
            out[i][0] = b[i * 3];
            out[i][1] = b[i * 3 + 1];
            out[i][2] = b[i * 3 + 2];
        }
        return out;
    }

    private static int dataCodewords(int v) {
        int[][] g = groupSpec(v);
        int s = 0;
        for (int i = 0; i < g.length; i++) s += g[i][0] * g[i][2];
        return s;
    }

    private static byte[] encodeData(byte[] data, int v) {
        int totalBits = dataCodewords(v) * 8;
        int countBits = v <= 9 ? 8 : 16;
        int need = 4 + countBits + data.length * 8;
        if (need > totalBits) return null;
        BitBuf bb = new BitBuf();
        bb.put(4, 4);
        bb.put(data.length, countBits);
        for (int i = 0; i < data.length; i++) bb.put(data[i] & 0xFF, 8);
        int pad = totalBits - bb.len();
        bb.put(0, Math.min(4, pad));
        if (bb.len() % 8 != 0) bb.put(0, 8 - (bb.len() % 8));
        pad = (totalBits - bb.len()) / 8;
        for (int i = 0; i < pad; i++) bb.put(i % 2 == 0 ? 0xEC : 0x11, 8);
        return bb.toBytes();
    }

    private static final class BitBuf {
        final java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        int cur = 0, nbits = 0, total = 0;
        void put(int value, int bits) {
            for (int i = bits - 1; i >= 0; i--) {
                cur = (cur << 1) | ((value >>> i) & 1);
                nbits++;
                if (nbits == 8) { bo.write(cur & 0xFF); cur = 0; nbits = 0; }
                total++;
            }
        }
        int len() { return total; }
        byte[] toBytes() {
            if (nbits > 0) bo.write((cur << (8 - nbits)) & 0xFF);
            return bo.toByteArray();
        }
    }

    // ---------------------------------------------------------------- GF(256)

    private static int[] gfExp, gfLog;
    private static void initGf() {
        if (gfExp != null) return;
        gfExp = new int[512]; gfLog = new int[256];
        int x = 1;
        for (int i = 0; i < 255; i++) {
            gfExp[i] = x; gfLog[x] = i;
            x <<= 1;
            if (x >= 256) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) gfExp[i] = gfExp[i - 255];
    }

    private static int gmul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return gfExp[gfLog[a] + gfLog[b]];
    }

    private static int[] rsGenerator(int degree) {
        int[] poly = new int[]{1};
        for (int i = 0; i < degree; i++) {
            int[] next = new int[poly.length + 1];
            for (int j = 0; j < poly.length; j++) {
                next[j] ^= poly[j];
                next[j + 1] ^= gmul(poly[j], gfExp[i]);
            }
            poly = next;
        }
        return poly;
    }

    private static byte[] rsEncode(byte[] data, int ecLen) {
        int[] gen = rsGenerator(ecLen);
        int[] res = new int[ecLen];
        for (int i = 0; i < data.length; i++) {
            int factor = (data[i] & 0xFF) ^ res[0];
            System.arraycopy(res, 1, res, 0, ecLen - 1);
            res[ecLen - 1] = 0;
            if (factor != 0) {
                int lf = gfLog[factor];
                for (int j = 0; j < ecLen; j++) {
                    res[j] ^= gfExp[lf + gfLog[gen[j + 1]]];
                }
            }
        }
        byte[] out = new byte[ecLen];
        for (int i = 0; i < ecLen; i++) out[i] = (byte) res[i];
        return out;
    }

    private static byte[] addEcInterleave(byte[] data, int v) {
        int[][] g = groupSpec(v);
        int totalBlocks = 0;
        for (int i = 0; i < g.length; i++) totalBlocks += g[i][0];
        byte[][] dblocks = new byte[totalBlocks][];
        byte[][] eblocks = new byte[totalBlocks][];
        int off = 0, bi = 0;
        for (int i = 0; i < g.length; i++) {
            int cnt = g[i][0], total = g[i][1], datac = g[i][2];
            int ec = total - datac;
            for (int k = 0; k < cnt; k++) {
                byte[] db = new byte[datac];
                System.arraycopy(data, off, db, 0, datac);
                off += datac;
                dblocks[bi] = db;
                eblocks[bi] = rsEncode(db, ec);
                bi++;
            }
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int maxD = 0, maxE = 0;
        for (int i = 0; i < totalBlocks; i++) {
            if (dblocks[i].length > maxD) maxD = dblocks[i].length;
            if (eblocks[i].length > maxE) maxE = eblocks[i].length;
        }
        for (int i = 0; i < maxD; i++) {
            for (int b = 0; b < totalBlocks; b++) if (i < dblocks[b].length) out.write(dblocks[b][i] & 0xFF);
        }
        for (int i = 0; i < maxE; i++) {
            for (int b = 0; b < totalBlocks; b++) if (i < eblocks[b].length) out.write(eblocks[b][i] & 0xFF);
        }
        return out.toByteArray();
    }

    private static int formatBits(int mask) {
        int data = mask; // 纠错等级 M = 00
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ (((rem >> 9) & 1) != 0 ? 0x537 : 0);
        return ((data << 10) | rem) ^ 0x5412;
    }

    private static int versionBits(int v) {
        int rem = v;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ (((rem >> 11) & 1) != 0 ? 0x1F25 : 0);
        return (v << 12) | rem;
    }

    private static QrCode encodeVersion(byte[] dataCw, int v) {
        int size = 17 + 4 * v;
        boolean[][] m = new boolean[size][size];
        boolean[][] res = new boolean[size][size];

        // 定位图形 + 分隔符
        finder(m, res, 0, 0);
        finder(m, res, 0, size - 7);
        finder(m, res, size - 7, 0);
        // 定时图形
        for (int i = 8; i < size - 8; i++) {
            m[6][i] = (i % 2 == 0); res[6][i] = true;
            m[i][6] = (i % 2 == 0); res[i][6] = true;
        }
        // 对齐图形
        int[] ac = ALIGN[v - 1];
        int na = ac.length;
        for (int i = 0; i < na; i++) {
            for (int j = 0; j < na; j++) {
                if ((i == 0 && j == 0) || (i == 0 && j == na - 1) || (i == na - 1 && j == 0)) continue;
                int cy = ac[i], cx = ac[j];
                for (int dr = -2; dr <= 2; dr++) {
                    for (int dc = -2; dc <= 2; dc++) {
                        boolean dark = Math.abs(dr) == 2 || Math.abs(dc) == 2 || (dr == 0 && dc == 0);
                        m[cy + dr][cx + dc] = dark;
                        res[cy + dr][cx + dc] = true;
                    }
                }
            }
        }
        // 预留格式信息区
        for (int i = 0; i <= 8; i++) { res[8][i] = true; res[i][8] = true; }
        for (int i = 0; i < 8; i++) { res[8][size - 1 - i] = true; res[size - 1 - i][8] = true; }
        m[8][6] = true; m[6][8] = true;
        if (v >= 7) {
            int vb = versionBits(v);
            for (int i = 0; i < 18; i++) {
                boolean bit = ((vb >>> i) & 1) != 0;
                int a = size - 11 + (i % 3), b = i / 3;
                m[a][b] = bit; res[a][b] = true;
                m[b][a] = bit; res[b][a] = true;
            }
        }
        // 数据位（之字形）
        byte[] cw = addEcInterleave(dataCw, v);
        int totalBits = cw.length * 8;
        int bitIdx = 0;
        boolean up = true;
        int col = size - 1;
        while (col > 0) {
            if (col == 6) col--;
            for (int k = 0; k < size; k++) {
                int row = up ? (size - 1 - k) : k;
                for (int j = 0; j < 2; j++) {
                    int cc = col - j;
                    if (res[row][cc]) continue;
                    int bit = 0;
                    if (bitIdx < totalBits) {
                        bit = ((cw[bitIdx >> 3] & 0xFF) >>> (7 - (bitIdx & 7))) & 1;
                        bitIdx++;
                    }
                    m[row][cc] = (bit == 1);
                }
            }
            up = !up;
            col -= 2;
        }

        // 选惩罚分最低的 mask
        boolean[][] best = null;
        int bestScore = Integer.MAX_VALUE;
        boolean[][] base = copy(m);
        boolean[][] baseRes = copy(res);
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] cand = copy(base);
            applyMask(cand, baseRes, mask);
            writeFormat(cand, size, formatBits(mask));
            int sc = penalty(cand);
            if (sc < bestScore) { bestScore = sc; best = cand; }
        }
        return new QrCode(v, best);
    }

    private static boolean[][] copy(boolean[][] a) {
        boolean[][] b = new boolean[a.length][];
        for (int i = 0; i < a.length; i++) b[i] = a[i].clone();
        return b;
    }

    private static void finder(boolean[][] m, boolean[][] res, int r0, int c0) {
        int n = m.length;
        for (int dr = -1; dr <= 7; dr++) {
            for (int dc = -1; dc <= 7; dc++) {
                int r = r0 + dr, c = c0 + dc;
                if (r < 0 || c < 0 || r >= n || c >= n) continue;
                boolean dark;
                if (dr < 0 || dc < 0 || dr > 6 || dc > 6) dark = false;
                else if (dr == 0 || dr == 6 || dc == 0 || dc == 6) dark = true;
                else if (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4) dark = true;
                else dark = false;
                m[r][c] = dark; res[r][c] = true;
            }
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] res, int mask) {
        int n = m.length;
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (res[r][c]) continue;
                boolean inv;
                switch (mask) {
                    case 0: inv = ((r + c) % 2) == 0; break;
                    case 1: inv = (r % 2) == 0; break;
                    case 2: inv = (c % 3) == 0; break;
                    case 3: inv = ((r + c) % 3) == 0; break;
                    case 4: inv = (((r / 2) + (c / 3)) % 2) == 0; break;
                    case 5: inv = (((r * c) % 2) + ((r * c) % 3)) == 0; break;
                    case 6: inv = ((((r * c) % 2) + ((r * c) % 3)) % 2) == 0; break;
                    default: inv = ((((r * c) % 3) + ((r + c) % 2)) % 2) == 0; break;
                }
                if (inv) m[r][c] = !m[r][c];
            }
        }
    }

    private static void writeFormat(boolean[][] m, int size, int bits) {
        for (int i = 0; i < 15; i++) {
            boolean mod = ((bits >>> i) & 1) != 0;
            if (i < 6) m[i][8] = mod;
            else if (i < 8) m[i + 1][8] = mod;
            else m[size - 15 + i][8] = mod;
        }
        for (int i = 0; i < 15; i++) {
            boolean mod = ((bits >>> i) & 1) != 0;
            if (i < 8) m[8][size - i - 1] = mod;
            else if (i == 8) m[8][7] = mod;
            else m[8][15 - i - 1] = mod;
        }
        m[size - 8][8] = true;
        m[8][6] = true;
        m[6][8] = true;
    }

    private static int penalty(boolean[][] m) {
        int n = m.length, score = 0;
        for (int r = 0; r < n; r++) {
            int run = 1;
            for (int c = 1; c < n; c++) {
                if (m[r][c] == m[r][c - 1]) run++;
                else { if (run >= 5) score += 3 + (run - 5); run = 1; }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        for (int c = 0; c < n; c++) {
            int run = 1;
            for (int r = 1; r < n; r++) {
                if (m[r][c] == m[r - 1][c]) run++;
                else { if (run >= 5) score += 3 + (run - 5); run = 1; }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        for (int r = 0; r + 1 < n; r++) {
            for (int c = 0; c + 1 < n; c++) {
                boolean v = m[r][c];
                if (m[r][c + 1] == v && m[r + 1][c] == v && m[r + 1][c + 1] == v) score += 3;
            }
        }
        int dark = 0;
        for (int r = 0; r < n; r++) for (int c = 0; c < n; c++) if (m[r][c]) dark++;
        int percent = dark * 100 / (n * n);
        score += Math.abs(percent - 50) / 5 * 10;
        return score;
    }

    // ---------------------------------------------------------------- 渲染

    /** 返回 ARGB 位图，sizePx 为输出边长（含 quiet 白边）。 */
    public Bitmap toBitmap(int sizePx, int quiet, int fg, int bg) {
        int n = m.length;
        int total = n + quiet * 2;
        int scale = Math.max(1, sizePx / total);
        int w = total * scale;
        int[] px = new int[w * w];
        for (int y = 0; y < w; y++) {
            int qy = y / scale - quiet;
            for (int x = 0; x < w; x++) {
                int qx = x / scale - quiet;
                boolean d = qy >= 0 && qx >= 0 && qy < n && qx < n && m[qy][qx];
                px[y * w + x] = d ? fg : bg;
            }
        }
        return Bitmap.createBitmap(px, w, w, Bitmap.Config.ARGB_8888);
    }
}
