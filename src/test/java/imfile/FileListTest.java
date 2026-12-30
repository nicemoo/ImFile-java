package imfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class FileListTest {
    @TempDir
    Path directory;

    private final FileList list = new FileList();

    private List<String> names() {
        return IntStream.range(0, list.size()).mapToObj(row -> list.get(row).name()).toList();
    }

    @Test
    void sortsNaturallyWithFoldersFirst() throws IOException {
        for (String name : List.of("file10.txt", "file2.txt", "B.md", "a.md", "가.txt"))
            Files.writeString(directory.resolve(name), name);
        Files.createDirectory(directory.resolve("z"));
        list.load(directory, false);
        assertEquals(List.of("..", "z", "a.md", "B.md", "file2.txt", "file10.txt", "가.txt"), names());
        list.sort(FileList.Column.NAME, false);
        assertEquals(List.of("..", "z", "가.txt", "file10.txt", "file2.txt", "B.md", "a.md"), names());
        list.sort(FileList.Column.EXTENSION, true);
        assertEquals("a.md", list.get(2).name());
    }

    @Test
    void comparesNumbersByValue() {
        assertTrue(FileList.compareNatural("a2", "a10") < 0);
        assertTrue(FileList.compareNatural("a002", "a10") < 0);
        assertTrue(FileList.compareNatural("a99999999999999999999", "a100000000000000000000") < 0);
        assertTrue(FileList.compareNatural("a", "a1") < 0);
        assertTrue(FileList.compareNatural("A", "a") != 0);
        assertEquals(0, FileList.compareNatural("x1", "x1"));
    }

    @Test
    void marksSurviveReloadButNotLeaving() throws IOException {
        Path a = Files.writeString(directory.resolve("a"), "12345");
        Files.writeString(directory.resolve("b"), "");
        Path sub = Files.createDirectory(directory.resolve("sub"));
        list.load(directory, false);
        list.markAll(true);
        assertEquals(3, list.markedEntries().size()); // ".."은 표시되지 않는다.
        Files.delete(directory.resolve("b"));
        list.load(directory, false);
        assertEquals(List.of(sub, a), list.markedEntries().stream().map(FileList.Entry::path).toList());
        list.invertMarks();
        assertEquals(List.of(), list.markedEntries());
        list.toggle(list.indexOf(a));
        list.load(sub, false);
        list.load(directory, false);
        assertEquals(List.of(), list.markedEntries());
    }

    @Test
    void failedLoadKeepsTheList() throws IOException {
        list.load(directory, false);
        assertThrows(IOException.class, () -> list.load(directory.resolve("none"), false));
        assertEquals(directory, list.path());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void showsHiddenFilesAndLinks() throws IOException {
        Files.writeString(directory.resolve(".hidden"), "");
        Files.createDirectory(directory.resolve("real"));
        Files.createSymbolicLink(directory.resolve("link"), Path.of("real"));
        Files.createSymbolicLink(directory.resolve("broken"), Path.of("none"));
        list.load(directory, false);
        assertEquals(List.of("..", "link", "real", "broken"), names());
        assertTrue(list.get(1).attributes().startsWith("l"));
        list.load(directory, true);
        assertEquals("", list.get(list.indexOf(directory.resolve(".hidden"))).suffix());
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void showsWindowsAttributes() throws IOException {
        Path file = Files.writeString(directory.resolve("a"), "");
        Files.setAttribute(file, "dos:hidden", true);
        list.load(directory, false);
        assertEquals(-1, list.indexOf(file));
        Files.setAttribute(file, "dos:readonly", true);
        list.load(directory, true);
        assertEquals("RH", list.get(list.indexOf(file)).attributes());
        Files.setAttribute(file, "dos:readonly", false); // 임시 폴더를 지울 수 있게 한다.
    }
}
