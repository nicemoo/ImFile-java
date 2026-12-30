package imfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PathUtilTest {
    @ParameterizedTest
    @ValueSource(strings = {"", ".", "..", "a/b"})
    void namesInvalidEverywhere(String name) {
        assertFalse(PathUtil.isValidName(name, false));
        assertFalse(PathUtil.isValidName(name, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a:b", "a*", "a?", "a\\b", "a|b", "<a>", "\"a\"", "a.", "a ", "CON", "nul.txt", "com1", "a\tb"})
    void namesInvalidOnlyOnWindows(String name) {
        assertTrue(PathUtil.isValidName(name, false));
        assertFalse(PathUtil.isValidName(name, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"한글 이름.txt", ".hidden", "console", "com10", "a.b.c"})
    void validNames(String name) {
        assertTrue(PathUtil.isValidName(name, true));
    }

    @Test
    void resolvesTypedPaths() {
        Path base = Path.of("base").toAbsolutePath();
        assertEquals(base.resolve("a"), PathUtil.resolve("a", base));
        assertEquals(base.getParent(), PathUtil.resolve("..", base));
        assertEquals(base, PathUtil.resolve("a/../.", base));
        assertEquals(PathUtil.home(), PathUtil.resolve("~", base));
        assertEquals(PathUtil.home().resolve("x"), PathUtil.resolve("~/x", base));
        assertEquals(base.resolve("~x"), PathUtil.resolve("~x", base));
        assertNull(PathUtil.resolve("a\0b", base));
    }

    @Test
    void decodesMountPoints() {
        assertEquals("/media/내 디스크", FilePanel.unescapeMount("/media/내\\040디스크"));
        assertEquals("a$b\\c", FilePanel.unescapeMount("a$b\\134c"));
    }
}
