package net.lipkau.binnacle.probe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.DecoderResult;
import com.google.zxing.qrcode.decoder.Decoder;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

/** Reads the codes back with ZXing, which shares no code with {@link QrCode}. */
public class QrCodeTest {
    @Test
    public void everyLengthReadsBack() throws Exception {
        Set<Integer> versions = new HashSet<>();
        StringBuilder text = new StringBuilder();
        // 213 bytes fill the largest version. Its length needs 16 bits instead of 8, and from version 7 on the code
        // names its version, so every version counts.
        for (int length = 1; length <= 213; length++) {
            text.append((char) ('!' + length * 7 % 90));
            boolean[][] code = QrCode.encode(text.toString());
            versions.add((code.length - 17) / 4);
            assertEquals(text.toString(), read(code));
        }
        assertEquals("versions 1 to 10", 10, versions.size());
    }

    @Test
    public void pairingLinkReadsBack() throws Exception {
        String link = "https://auth.services.lipkau.net/device?code=123456789";
        assertEquals(link, read(QrCode.encode(link)));
        assertEquals("https://example.org/ä€", read(QrCode.encode("https://example.org/ä€")));
    }

    @Test
    public void tooLongIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> QrCode.encode(new String(new char[214]).replace('\0', 'x')));
    }

    private static String read(boolean[][] code) throws Exception {
        BitMatrix bits = new BitMatrix(code.length);
        for (int row = 0; row < code.length; row++) {
            for (int column = 0; column < code.length; column++) if (code[row][column]) bits.set(column, row);
        }
        DecoderResult result = new Decoder().decode(bits);
        assertEquals("M", result.getECLevel());
        assertTrue("no errors to correct", result.getErrorsCorrected() == 0);
        return result.getText();
    }
}
