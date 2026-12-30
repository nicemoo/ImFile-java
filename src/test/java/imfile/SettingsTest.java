package imfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsTest {
    @TempDir
    Path directory;

    private Path file;

    @BeforeEach
    void setFile() {
        file = directory.resolve("imfile.ini");
    }

    @Test
    void createsDefaultsOnce() throws IOException {
        new Settings(file).createIfMissing();
        Settings settings = new Settings(file);
        assertEquals("", settings.get(Settings.EDITOR, "program", "?"));
        assertEquals(0x8E44AD, settings.colors().get("zip"));
        assertEquals(List.of(), settings.getTabs(Settings.LEFT_TABS));
        Files.writeString(file, "[Editor]\nprogram=vim\n");
        new Settings(file).createIfMissing();
        assertEquals("[Editor]\nprogram=vim\n", Files.readString(file));
    }

    @Test
    void readsHandWrittenFile() throws IOException {
        Files.writeString(file, """
                \uFEFF; 주석
                [editor]
                Program = C:\\Program Files\\n;=x\\edit.exe
                [COLORS]
                JPG, .png ,*.gif = #0A0b0C
                txt=ff0000
                bad=blue
                # c=#111111
                """);
        Settings settings = new Settings(file);
        assertEquals("C:\\Program Files\\n;=x\\edit.exe", settings.get(Settings.EDITOR, "program", ""));
        assertEquals(Map.of("jpg", 0x0A0B0C, "png", 0x0A0B0C, "gif", 0x0A0B0C, "txt", 0xFF0000), settings.colors());
    }

    @Test
    void readsOldKoreanEncoding() throws IOException {
        Files.write(file, "[LeftTabs]\ntab1=D:\\작업\n".getBytes(Charset.forName("MS949")));
        assertEquals(List.of("D:\\작업"), new Settings(file).getTabs(Settings.LEFT_TABS));
    }

    @Test
    void savingKeepsEverythingElse() throws IOException {
        Files.writeString(file, """
                ; 내 설정
                [LeftTabs]
                active=1
                tab1=/a
                tab2=/b
                tab3=/c

                [Mine]
                x=1
                """);
        Settings settings = new Settings(file);
        // 실행 중에 사람이 고친 내용
        Files.writeString(file, Files.readString(file).replace("x=1", "x=2") + "[Editor]\nprogram=vim\n");
        settings.setTabs(Settings.LEFT_TABS, List.of("/한글 폴더", "/끝 공백 "), 1);
        settings.set(Settings.WINDOW, "width", 900);
        assertTrue(settings.save());
        assertEquals("""
                ; 내 설정
                [LeftTabs]
                active=2
                tab1=/한글 폴더
                tab2="/끝 공백 "

                [Mine]
                x=2
                [Editor]
                program=vim

                [Window]
                width=900
                """, Files.readString(file).replace("\r\n", "\n"));
        assertEquals(List.of("/한글 폴더", "/끝 공백 "), new Settings(file).getTabs(Settings.LEFT_TABS));
    }

    @Test
    void reportsFailureToSave() throws IOException {
        Files.writeString(directory.resolve("file"), "");
        Settings settings = new Settings(directory.resolve("file/imfile.ini"));
        assertFalse(settings.save());
    }
}
