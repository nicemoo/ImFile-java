package imfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import imfile.FileOperation.Decision;
import imfile.FileOperation.Item;
import imfile.FileOperation.Type;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class FileOperationTest {
    @TempDir
    Path root;

    private Path from;
    private Path to;

    @BeforeEach
    void createFolders() throws IOException {
        from = Files.createDirectory(root.resolve("from"));
        to = Files.createDirectory(root.resolve("to"));
    }

    private static FileOperation run(Type type, Path source, Path destination) {
        return run(type, source, destination, null);
    }

    private static FileOperation run(Type type, Path source, Path destination, Decision decision) {
        FileOperation operation = new FileOperation(type, List.of(new Item(source, destination)));
        if (decision != null)
            operation.setConflictHandler((a, b) -> decision);
        operation.run();
        return operation;
    }

    private static List<String> tree(Path directory) throws IOException {
        try (Stream<Path> stream = Files.walk(directory)) {
            return stream.skip(1).map(path -> directory.relativize(path).toString().replace('\\', '/')).sorted().toList();
        }
    }

    private void createTree() throws IOException {
        Files.createDirectories(from.resolve("d/sub/empty"));
        Files.writeString(from.resolve("d/a.txt"), "a");
        Files.writeString(from.resolve("d/sub/b.txt"), "b");
    }

    @Test
    void copiesTreeWithTimes() throws IOException {
        createTree();
        FileTime time = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(from.resolve("d/a.txt"), time);
        Files.setLastModifiedTime(from.resolve("d"), time);
        assertEquals(List.of(), run(Type.COPY, from.resolve("d"), to.resolve("d")).errors());
        assertEquals(tree(from), tree(to));
        assertEquals("b", Files.readString(to.resolve("d/sub/b.txt")));
        assertEquals(time, Files.getLastModifiedTime(to.resolve("d/a.txt")));
        assertEquals(time, Files.getLastModifiedTime(to.resolve("d")));
    }

    @Test
    void movesTree() throws IOException {
        createTree();
        List<String> before = tree(from);
        assertEquals(List.of(), run(Type.MOVE, from.resolve("d"), to.resolve("d")).errors());
        assertEquals(before, tree(to));
        assertEquals(List.of(), tree(from));
    }

    @Test
    void mergingMoveKeepsSkippedFiles() throws IOException {
        createTree();
        Files.createDirectory(to.resolve("d"));
        Files.writeString(to.resolve("d/a.txt"), "old");
        run(Type.MOVE, from.resolve("d"), to.resolve("d"), Decision.SKIP);
        assertEquals("old", Files.readString(to.resolve("d/a.txt")));
        assertEquals("b", Files.readString(to.resolve("d/sub/b.txt")));
        assertEquals(List.of("d", "d/a.txt"), tree(from));
    }

    @Test
    void conflictDecisions() throws IOException {
        Path source = Files.writeString(from.resolve("f"), "new");
        Path destination = Files.writeString(to.resolve("f"), "old");
        run(Type.COPY, source, destination); // 처리기가 없으면 건너뛴다.
        assertEquals("old", Files.readString(destination));
        assertTrue(run(Type.COPY, source, destination, Decision.CANCEL).isCanceled());
        assertEquals("old", Files.readString(destination));
        run(Type.COPY, source, destination, Decision.OVERWRITE);
        assertEquals("new", Files.readString(destination));
        assertTrue(Files.exists(source));
        assertEquals(List.of("f"), tree(to)); // 임시 파일이 남지 않는다.
    }

    @Test
    void refusesDangerousTargets() throws IOException {
        createTree();
        Path d = from.resolve("d");
        List<String> before = tree(from);
        assertEquals(1, run(Type.COPY, d, d.resolve("sub/d")).errors().size());
        assertEquals(1, run(Type.MOVE, d, d.resolve("sub/d")).errors().size());
        assertEquals(1, run(Type.COPY, d.resolve("a.txt"), d.resolve("a.txt"), Decision.OVERWRITE).errors().size());
        assertEquals(1, run(Type.MOVE, d.resolve("a.txt"), d.resolve("a.txt"), Decision.OVERWRITE).errors().size());
        assertEquals(before, tree(from));
        assertEquals("a", Files.readString(d.resolve("a.txt")));
    }

    @Test
    void cancelRemovesPartialFile() throws IOException {
        Path source = from.resolve("big");
        Files.write(source, new byte[20 * 1024 * 1024]);
        FileOperation operation = new FileOperation(Type.COPY, List.of(new Item(source, to.resolve("big"))));
        operation.setProgressListener((current, done, total) -> {
            if (done > 0)
                operation.cancel();
        });
        // 진행률은 50ms마다 오므로 빠른 디스크에서는 취소하기 전에 끝날 수 있다.
        operation.run();
        assertEquals(operation.isCanceled() ? List.of() : List.of("big"), tree(to));
    }

    @Test
    void deletesTreeIncludingReadOnly() throws IOException {
        createTree();
        from.resolve("d/a.txt").toFile().setReadOnly();
        assertEquals(List.of(), run(Type.DELETE, from.resolve("d"), null).errors());
        assertEquals(List.of(), tree(from));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void linksAreNotFollowed() throws IOException {
        createTree();
        Path precious = Files.writeString(to.resolve("precious"), "x");
        Files.createSymbolicLink(from.resolve("d/link"), to);
        Files.createSymbolicLink(from.resolve("d/broken"), Path.of("none"));
        Path copy = root.resolve("copy");
        assertEquals(List.of(), run(Type.COPY, from.resolve("d"), copy).errors());
        assertEquals(to, Files.readSymbolicLink(copy.resolve("link")));
        assertTrue(Files.isSymbolicLink(copy.resolve("broken")));
        assertEquals(List.of(), run(Type.DELETE, copy, null).errors());
        assertFalse(Files.exists(copy, LinkOption.NOFOLLOW_LINKS));
        assertTrue(Files.exists(precious));
        // 링크를 거쳐 자기 안으로 들어가는 경우
        Files.createSymbolicLink(root.resolve("shortcut"), from.resolve("d/sub"));
        assertEquals(1, run(Type.COPY, from.resolve("d"), root.resolve("shortcut/d")).errors().size());
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void junctionTargetSurvivesDeletion() throws Exception {
        Path precious = Files.writeString(to.resolve("precious"), "x");
        Path junction = from.resolve("junction");
        assertEquals(0, new ProcessBuilder("cmd", "/c", "mklink", "/J", junction.toString(), to.toString())
                .start().waitFor());
        assertEquals(List.of(), run(Type.DELETE, from, null).errors());
        assertTrue(Files.exists(precious));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void keepsPermissionsAndRefusesFifo() throws Exception {
        Path script = Files.writeString(from.resolve("run.sh"), "");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-x--x"));
        run(Type.COPY, script, to.resolve("run.sh"));
        assertEquals("rwxr-x--x", PosixFilePermissions.toString(Files.getPosixFilePermissions(to.resolve("run.sh"))));
        Path fifo = from.resolve("fifo");
        assertEquals(0, new ProcessBuilder("mkfifo", fifo.toString()).start().waitFor());
        assertEquals(1, run(Type.COPY, fifo, to.resolve("fifo")).errors().size());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void unreadableFolderKeepsTheRest() throws IOException {
        createTree();
        Path locked = from.resolve("d/sub");
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));
        try {
            assumeTrue(!Files.isReadable(locked)); // root는 무엇이든 읽는다.
            assertEquals(1, run(Type.COPY, from.resolve("d"), to.resolve("d")).errors().size());
            assertTrue(Files.exists(to.resolve("d/a.txt")));
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void movesAcrossFileSystems() throws IOException {
        Path shm = Path.of("/dev/shm");
        assumeTrue(Files.isWritable(shm) && !Files.getFileStore(shm).equals(Files.getFileStore(root)));
        createTree();
        Files.createSymbolicLink(from.resolve("d/link"), Path.of("a.txt"));
        List<String> before = tree(from.resolve("d"));
        Path other = Files.createTempDirectory(shm, "imfile");
        try {
            assertEquals(List.of(), run(Type.MOVE, from.resolve("d"), other.resolve("d")).errors());
            assertEquals(before, tree(other.resolve("d")));
            assertEquals(List.of(), tree(from));
        } finally {
            run(Type.DELETE, other, null);
        }
    }
}
