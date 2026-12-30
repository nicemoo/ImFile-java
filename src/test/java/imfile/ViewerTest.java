package imfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ViewerTest {
    @Test
    void decodesKoreanEncodings() {
        String text = "한글 파일\n";
        assertEquals(text, Viewer.decode(text.getBytes(StandardCharsets.UTF_8)));
        assertEquals(text, Viewer.decode(("\uFEFF" + text).getBytes(StandardCharsets.UTF_8)));
        assertEquals(text, Viewer.decode(text.getBytes(Charset.forName("MS949"))));
        byte[] cut = Arrays.copyOf("한글".getBytes(StandardCharsets.UTF_8), 5); // 글자 중간에서 잘림
        assertEquals("한", Viewer.decode(cut));
    }

    @Test
    void dumpsBinary() {
        byte[] data = {0, 'A', (byte) 0xFF};
        assertTrue(Viewer.isBinary(data));
        assertTrue(Viewer.hexDump(data).startsWith("00000000  00 41 ff "));
        assertTrue(Viewer.hexDump(data).endsWith(" .A.\n"));
    }
}
