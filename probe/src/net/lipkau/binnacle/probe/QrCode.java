package net.lipkau.binnacle.probe;

import java.nio.charset.StandardCharsets;

/**
 * Makes the QR code for the pairing link on the unit itself, so that no other service sees the link. Only what a link
 * needs of ISO/IEC 18004: byte mode, error correction level M, versions 1 to 10. Free of Android classes so it can be
 * tested on a JVM.
 */
final class QrCode {
    /** The light border a scanner needs around the code, in modules. The matrix doesn't contain it. */
    static final int QUIET_ZONE = 4;

    private static final int MAX_VERSION = 10;
    /** For level M, by version from 1: error correction codewords per block, and the number of blocks. */
    private static final int[] ECC_PER_BLOCK = {10, 16, 26, 18, 24, 16, 18, 22, 22, 26};
    private static final int[] BLOCKS = {1, 1, 1, 2, 2, 4, 4, 4, 5, 5};
    /** The two bits that stand for level M in the format information. */
    private static final int LEVEL_M = 0;

    private final int version;
    private final int size;
    private final boolean[][] dark;
    /** Finder, timing and alignment patterns, and the format and version information: no data goes there. */
    private final boolean[][] reserved;

    private QrCode(int version) {
        this.version = version;
        size = 17 + 4 * version;
        dark = new boolean[size][size];
        reserved = new boolean[size][size];
    }

    /** The code for this text as rows of modules, true for dark. */
    static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int version = 1;
        while (headerBits(version) + 8 * bytes.length > 8 * dataCodewords(version)) {
            if (++version > MAX_VERSION) throw new IllegalArgumentException("Too long for a QR code: " + bytes.length + " bytes");
        }
        QrCode code = new QrCode(version);
        code.drawPatterns();
        code.drawData(withErrorCorrection(version, data(version, bytes)));
        code.applyBestMask();
        return code.dark;
    }

    // Codewords

    /** Four bits for the mode and the number of bytes, whose length depends on the version. */
    private static int headerBits(int version) {
        return version < 10 ? 12 : 20;
    }

    private static int totalCodewords(int version) {
        int modules = (16 * version + 128) * version + 64;
        if (version >= 2) {
            int alignments = version / 7 + 2;
            modules -= (25 * alignments - 10) * alignments - 55;
            if (version >= 7) modules -= 36;
        }
        return modules / 8;
    }

    private static int dataCodewords(int version) {
        return totalCodewords(version) - ECC_PER_BLOCK[version - 1] * BLOCKS[version - 1];
    }

    private static byte[] data(int version, byte[] bytes) {
        byte[] out = new byte[dataCodewords(version)];
        int at = append(out, 0, 0b0100, 4);
        at = append(out, at, bytes.length, headerBits(version) - 4);
        for (byte b : bytes) at = append(out, at, b & 0xFF, 8);
        // Up to four zero bits end the data. They, and the rest of that byte, are zero already.
        at = Math.min(at + 4, 8 * out.length);
        boolean first = true;
        for (int i = (at + 7) / 8; i < out.length; i++) {
            out[i] = (byte) (first ? 0xEC : 0x11);
            first = !first;
        }
        return out;
    }

    private static int append(byte[] out, int at, int value, int bits) {
        for (int i = bits - 1; i >= 0; i--, at++) {
            if ((value >> i & 1) != 0) out[at / 8] |= 0x80 >> at % 8;
        }
        return at;
    }

    /** Splits the data into blocks, adds each block's error correction and interleaves them. */
    private static byte[] withErrorCorrection(int version, byte[] data) {
        int blocks = BLOCKS[version - 1];
        int ecc = ECC_PER_BLOCK[version - 1];
        // The first blocks are one byte shorter when the data doesn't divide evenly.
        int shortLength = data.length / blocks;
        int shortBlocks = blocks - data.length % blocks;
        byte[] generator = generator(ecc);
        byte[] out = new byte[data.length + ecc * blocks];
        int start = 0;
        for (int b = 0; b < blocks; b++) {
            int length = shortLength + (b < shortBlocks ? 0 : 1);
            for (int i = 0; i < length; i++) {
                // Only the longer blocks have a byte in the last column.
                int column = i < shortLength ? i * blocks + b : shortLength * blocks + b - shortBlocks;
                out[column] = data[start + i];
            }
            byte[] correction = remainder(data, start, length, generator);
            for (int i = 0; i < ecc; i++) out[data.length + i * blocks + b] = correction[i];
            start += length;
        }
        return out;
    }

    /** The Reed-Solomon generator polynomial of this degree, without its leading 1. */
    private static byte[] generator(int degree) {
        byte[] g = new byte[degree];
        g[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                g[j] = (byte) multiply(g[j] & 0xFF, root);
                if (j + 1 < degree) g[j] ^= g[j + 1];
            }
            root = multiply(root, 2);
        }
        return g;
    }

    private static byte[] remainder(byte[] data, int start, int length, byte[] generator) {
        byte[] r = new byte[generator.length];
        for (int i = start; i < start + length; i++) {
            int factor = (data[i] ^ r[0]) & 0xFF;
            System.arraycopy(r, 1, r, 0, r.length - 1);
            r[r.length - 1] = 0;
            for (int j = 0; j < r.length; j++) r[j] ^= multiply(generator[j] & 0xFF, factor);
        }
        return r;
    }

    /** Multiplies in the field with 256 elements that QR codes use. */
    private static int multiply(int a, int b) {
        int product = 0;
        for (int i = 7; i >= 0; i--) {
            product = product << 1 ^ (product >> 7) * 0x11D;
            product ^= (b >> i & 1) * a;
        }
        return product;
    }

    // Drawing

    private void reserve(int row, int column, boolean isDark) {
        dark[row][column] = isDark;
        reserved[row][column] = true;
    }

    private void drawPatterns() {
        for (int i = 0; i < size; i++) {
            reserve(6, i, i % 2 == 0);
            reserve(i, 6, i % 2 == 0);
        }
        drawFinder(3, 3);
        drawFinder(3, size - 4);
        drawFinder(size - 4, 3);
        int[] centers = alignmentCenters();
        for (int row : centers) {
            for (int column : centers) {
                boolean onFinder = row == 6 && column == 6 || row == 6 && column == size - 7 || row == size - 7 && column == 6;
                if (!onFinder) drawAlignment(row, column);
            }
        }
        drawFormat(0); // Reserves the place. The mask isn't known yet.
        drawVersion();
    }

    /** A finder pattern with its light border, which is cut off at the edges of the code. */
    private void drawFinder(int row, int column) {
        for (int y = -4; y <= 4; y++) {
            for (int x = -4; x <= 4; x++) {
                int r = row + y;
                int c = column + x;
                int ring = Math.max(Math.abs(x), Math.abs(y));
                if (r >= 0 && r < size && c >= 0 && c < size) reserve(r, c, ring != 2 && ring != 4);
            }
        }
    }

    private void drawAlignment(int row, int column) {
        for (int y = -2; y <= 2; y++) {
            for (int x = -2; x <= 2; x++) reserve(row + y, column + x, Math.max(Math.abs(x), Math.abs(y)) != 1);
        }
    }

    /** Where alignment patterns are centered, in rows and columns alike. Evenly spaced up to version 10. */
    private int[] alignmentCenters() {
        if (version == 1) return new int[0];
        if (version < 7) return new int[] {6, size - 7};
        return new int[] {6, (size - 1) / 2, size - 7};
    }

    /** The level and the mask, twice, each with its own error correction. */
    private void drawFormat(int mask) {
        int data = LEVEL_M << 3 | mask;
        int bits = (data << 10 | bch(data, 10, 0x537)) ^ 0x5412;
        for (int i = 0; i < 15; i++) {
            boolean bit = (bits >> i & 1) != 0;
            // Around the top left finder, skipping the timing patterns.
            if (i < 8) reserve(i < 6 ? i : i + 1, 8, bit);
            else reserve(8, i == 8 ? 7 : 14 - i, bit);
            // Below the top right finder and next to the bottom left one.
            if (i < 8) reserve(8, size - 1 - i, bit);
            else reserve(size - 15 + i, 8, bit);
        }
        reserve(size - 8, 8, true);
    }

    private void drawVersion() {
        if (version < 7) return;
        int bits = version << 12 | bch(version, 12, 0x1F25);
        for (int i = 0; i < 18; i++) {
            boolean bit = (bits >> i & 1) != 0;
            reserve(size - 11 + i % 3, i / 3, bit);
            reserve(i / 3, size - 11 + i % 3, bit);
        }
    }

    private static int bch(int value, int degree, int generator) {
        int r = value;
        for (int i = 0; i < degree; i++) r = r << 1 ^ (r >> degree - 1) * generator;
        return r;
    }

    /** Fills the free modules in two-module columns from the right, alternately upwards and downwards. */
    private void drawData(byte[] codewords) {
        int bit = 0;
        boolean up = true;
        for (int right = size - 1; right > 0; right -= 2) {
            if (right == 6) right--; // The timing pattern has this column.
            for (int i = 0; i < size; i++) {
                int row = up ? size - 1 - i : i;
                for (int column = right; column > right - 2; column--) {
                    // The few modules left over at the end stay light.
                    if (reserved[row][column] || bit >= 8 * codewords.length) continue;
                    dark[row][column] = (codewords[bit / 8] >> 7 - bit % 8 & 1) != 0;
                    bit++;
                }
            }
            up = !up;
        }
    }

    // Masks

    private void applyBestMask() {
        int best = 0;
        int lowest = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            applyMask(mask);
            drawFormat(mask);
            int penalty = penalty();
            if (penalty < lowest) {
                lowest = penalty;
                best = mask;
            }
            applyMask(mask); // Applying it again undoes it.
        }
        applyMask(best);
        drawFormat(best);
    }

    private void applyMask(int mask) {
        for (int row = 0; row < size; row++) {
            for (int column = 0; column < size; column++) {
                if (!reserved[row][column] && flips(mask, row, column)) dark[row][column] ^= true;
            }
        }
    }

    private static boolean flips(int mask, int row, int column) {
        int product = row * column;
        switch (mask) {
            case 0: return (row + column) % 2 == 0;
            case 1: return row % 2 == 0;
            case 2: return column % 3 == 0;
            case 3: return (row + column) % 3 == 0;
            case 4: return (row / 2 + column / 3) % 2 == 0;
            case 5: return product % 2 + product % 3 == 0;
            case 6: return (product % 2 + product % 3) % 2 == 0;
            default: return ((row + column) % 2 + product % 3) % 2 == 0;
        }
    }

    /** How hard the code is to scan, by the standard's four rules. */
    private int penalty() {
        int total = 0;
        int darkModules = 0;
        for (int i = 0; i < size; i++) {
            total += linePenalty(i, true) + linePenalty(i, false);
            for (int j = 0; j < size; j++) {
                if (dark[i][j]) darkModules++;
                if (i > 0 && j > 0 && dark[i][j] == dark[i - 1][j] && dark[i][j] == dark[i][j - 1] && dark[i][j] == dark[i - 1][j - 1]) total += 3;
            }
        }
        int percent = 100 * darkModules / (size * size);
        return total + Math.abs(percent - 50) / 5 * 10;
    }

    private int linePenalty(int line, boolean row) {
        int total = 0;
        int run = 0;
        int last = 0; // The latest eleven modules as bits.
        for (int i = 0; i < size; i++) {
            boolean module = row ? dark[line][i] : dark[i][line];
            run = i > 0 && module == ((last & 1) != 0) ? run + 1 : 1;
            if (run == 5) total += 3;
            else if (run > 5) total++;
            last = (last << 1 | (module ? 1 : 0)) & 0x7FF;
            // What looks like a finder pattern, with four light modules on one side.
            if (i >= 10 && (last == 0b10111010000 || last == 0b00001011101)) total += 40;
        }
        return total;
    }
}
