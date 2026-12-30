package imfile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ArchiveTest {
    private static final long TIME = 1_600_000_000_000L;
    private static final byte[] BIG = new byte[3_000_000];

    static {
        new Random(1).nextBytes(BIG);
    }

    @TempDir
    Path root;

    private Path out;

    @BeforeEach
    void setUp() throws IOException {
        out = Files.createDirectory(root.resolve("out"));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static TarArchiveEntry tarEntry(String name, byte type, String link, int size) {
        TarArchiveEntry entry = new TarArchiveEntry(name, type);
        entry.setModTime(TIME);
        entry.setSize(size);
        if (link != null)
            entry.setLinkName(link);
        return entry;
    }

    private static void put(TarArchiveOutputStream tar, String name, byte[] data) throws IOException {
        tar.putArchiveEntry(tarEntry(name, TarConstants.LF_NORMAL, null, data.length));
        tar.write(data);
        tar.closeArchiveEntry();
    }

    private static void put(TarArchiveOutputStream tar, TarArchiveEntry entry) throws IOException {
        tar.putArchiveEntry(entry);
        tar.closeArchiveEntry();
    }

    private static TarArchiveOutputStream tar(OutputStream stream, String encoding) {
        TarArchiveOutputStream tar = new TarArchiveOutputStream(stream, encoding);
        tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
        return tar;
    }

    /** 한글.txt, 폴더/안쪽/big.bin, empty, .hidden (폴더 항목은 넣지 않는다) */
    private Path create(String name) throws IOException {
        Path file = root.resolve(name);
        String[] names = {"한글.txt", "폴더/안쪽/big.bin", "empty", ".hidden"};
        byte[][] data = {bytes("내용"), BIG, {}, bytes("h")};
        if (name.endsWith(".7z")) {
            try (SevenZOutputFile sevenZ = new SevenZOutputFile(file.toFile())) {
                for (int i = 0; i < names.length; i++) {
                    SevenZArchiveEntry entry = new SevenZArchiveEntry();
                    entry.setName(names[i]);
                    entry.setLastModifiedTime(FileTime.fromMillis(TIME));
                    sevenZ.putArchiveEntry(entry);
                    sevenZ.write(data[i]);
                    sevenZ.closeArchiveEntry();
                }
            }
        } else if (name.contains(".tar")) {
            OutputStream stream = Files.newOutputStream(file);
            try (TarArchiveOutputStream tar = tar(name.endsWith(".gz") ? new GZIPOutputStream(stream) : stream, "UTF-8")) {
                for (int i = 0; i < names.length; i++)
                    put(tar, names[i], data[i]);
            }
        } else {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
                for (int i = 0; i < names.length; i++) {
                    ZipEntry entry = new ZipEntry(names[i]);
                    entry.setTime(TIME);
                    zip.putNextEntry(entry);
                    zip.write(data[i]);
                }
            }
        }
        return file;
    }

    private static List<String> names(Archive archive, Path directory) {
        return archive.entries(directory).stream().map(FileList.Entry::name).sorted().toList();
    }

    private List<String> extract(Archive archive, FileOperation.Decision decision, String... inner) {
        List<FileOperation.Item> items = new ArrayList<>();
        for (String path : inner) {
            Path source = archive.file().resolve(path);
            items.add(new FileOperation.Item(source, out.resolve(source.getFileName())));
        }
        FileOperation operation = new FileOperation(FileOperation.Type.EXTRACT, items, archive);
        operation.setConflictHandler((source, destination) -> decision);
        operation.run();
        return operation.errors();
    }

    private List<String> extractAll(Archive archive) {
        return extract(archive, FileOperation.Decision.OVERWRITE, archive.entries(archive.file()).stream()
                .filter(entry -> !entry.parent()).map(FileList.Entry::name).toArray(String[]::new));
    }

    /** 만들어진 것을 모두 찾는다. 임시 파일이 남았으면 함께 나온다. */
    private List<String> tree() throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(path -> !Files.isDirectory(path) && !path.getParent().equals(root))
                    .map(path -> out.relativize(path).toString().replace('\\', '/')).sorted().toList();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"a.zip", "a.JAR", "a.tar", "a.tar.gz", "a.7z"})
    void readsAndExtractsEachFormat(String name) throws IOException {
        Path file = create(name);
        assertEquals(file, Archive.locate(file.resolve("폴더/안쪽")));
        Archive archive = Archive.open(file);
        assertEquals(List.of("..", ".hidden", "empty", "폴더", "한글.txt"), names(archive, file));
        assertEquals(List.of("..", "big.bin"), names(archive, file.resolve("폴더/안쪽")));
        assertNull(archive.entries(file.resolve("empty")));
        assertNull(archive.entries(file.resolve("없음")));
        Archive.Item big = archive.item(file.resolve("폴더/안쪽/big.bin"));
        assertEquals(BIG.length, big.size());
        assertEquals(TIME, big.modified());
        assertArrayEquals(Arrays.copyOf(BIG, 1000), archive.head(big, 1000));
        assertArrayEquals(BIG, archive.head(big, BIG.length + 1));

        assertEquals(List.of(), extract(archive, FileOperation.Decision.SKIP, "폴더", "empty"));
        assertEquals(List.of("empty", "폴더/안쪽/big.bin"), tree()); // 고른 것만 풀린다.
        assertArrayEquals(BIG, Files.readAllBytes(out.resolve("폴더/안쪽/big.bin")));
        assertEquals(TIME, Files.getLastModifiedTime(out.resolve("폴더/안쪽/big.bin")).toMillis());
        assertEquals(List.of(), extractAll(archive));
        assertEquals("내용", Files.readString(out.resolve("한글.txt")));
        Files.delete(file); // 파일을 열어 두지 않는다.
        assertTrue(archive.isChanged());
    }

    @Test
    void acceptsOnlyTheRequestedFormats() throws IOException {
        for (String name : List.of("a.tgz", "a.rar", "a.gz", "a.tar.bz2", "zip"))
            assertNull(Archive.locate(Files.createFile(root.resolve(name))), name);
        assertNull(Archive.locate(Files.createDirectory(root.resolve("folder.zip"))));
    }

    @Test
    void keepsPathsInsideTheDestination() throws IOException {
        Path file = root.resolve("evil.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (String name : List.of("../up", "a/../../up2", "..\\win", "/abs/x", "./dot/y", "ok")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(1);
            }
        }
        Archive archive = Archive.open(file);
        assertEquals(3, archive.excluded());
        assertEquals(List.of(), extractAll(archive));
        assertEquals(List.of("abs/x", "dot/y", "ok"), tree());
        assertFalse(Files.exists(root.resolve("up")));
    }

    @Test
    void decodesKoreanNames() throws IOException {
        // "짙"의 CP949 표기는 UTF-8로도 읽히는 짧은 이름의 예이다.
        for (String name : List.of("k.zip", "k.tar")) {
            Path file = root.resolve(name);
            if (name.endsWith(".zip")) {
                try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file), Charset.forName("MS949"))) {
                    zip.putNextEntry(new ZipEntry("보고서/한글 문서.txt"));
                    zip.putNextEntry(new ZipEntry("짙"));
                }
            } else {
                try (TarArchiveOutputStream tar = tar(Files.newOutputStream(file), "MS949")) {
                    put(tar, "보고서/한글 문서.txt", bytes("x"));
                    put(tar, "짙", bytes("x"));
                }
            }
            Archive archive = Archive.open(file);
            assertEquals(List.of("..", "보고서", "짙"), names(archive, file), name);
            assertEquals(List.of("..", "한글 문서.txt"), names(archive, file.resolve("보고서")), name);
            assertEquals(List.of(), extractAll(archive));
        }
        Path file = root.resolve("latin.tar");
        try (TarArchiveOutputStream tar = tar(Files.newOutputStream(file), "UTF-8")) {
            put(tar, "é", bytes("x"));
            put(tar, "정말?!", bytes("x"));
        }
        Archive archive = Archive.open(file);
        assertEquals(2, archive.entries(file).stream().filter(entry -> entry.name().equals("é")
                || entry.name().equals("정말" + (PathUtil.WINDOWS ? "_" : "?") + "!")).count());
    }

    @Test
    void extractsHardLinksAndRefusesSpecialFiles() throws IOException {
        Path file = root.resolve("links.tar");
        try (TarArchiveOutputStream tar = tar(Files.newOutputStream(file), "UTF-8")) {
            put(tar, "first", bytes("same"));
            put(tar, tarEntry("dir/second", TarConstants.LF_LINK, "first", 0));
            put(tar, tarEntry("missing", TarConstants.LF_LINK, "nowhere", 0));
            put(tar, tarEntry("fifo", TarConstants.LF_FIFO, null, 0));
        }
        Archive archive = Archive.open(file);
        assertArrayEquals(bytes("same"), archive.head(archive.item(file.resolve("dir/second")), 100));
        assertEquals(List.of(), extract(archive, FileOperation.Decision.SKIP, "dir")); // 원래 파일을 고르지 않아도 된다.
        assertEquals("same", Files.readString(out.resolve("dir/second")));
        Files.delete(out.resolve("dir/second"));
        assertEquals(2, extractAll(archive).size());
        assertEquals("same", Files.readString(out.resolve("dir/second")));
        assertEquals(List.of("dir/second", "first"), tree());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void createsOnlyLinksThatStayInside() throws IOException {
        Path outside = Files.createDirectory(root.resolve("outside"));
        Path file = root.resolve("links.tar");
        try (TarArchiveOutputStream tar = tar(Files.newOutputStream(file), "UTF-8")) {
            put(tar, tarEntry("good", TarConstants.LF_SYMLINK, "dir/f", 0));
            put(tar, tarEntry("up", TarConstants.LF_SYMLINK, "../outside", 0));
            put(tar, tarEntry("abs", TarConstants.LF_SYMLINK, outside.toString(), 0));
            put(tar, tarEntry("trick", TarConstants.LF_SYMLINK, "dir/loop/..", 0));
            // 링크를 거쳐 밖에 쓰려는 파일. 폴더로 바뀐다.
            put(tar, tarEntry("through", TarConstants.LF_SYMLINK, outside.toString(), 0));
            put(tar, "through/pwned", bytes("x"));
            put(tar, tarEntry("dir/loop", TarConstants.LF_SYMLINK, "..", 0));
            put(tar, "dir/f", bytes("f"));
        }
        assertEquals(3, extractAll(Archive.open(file)).size());
        assertEquals("f", Files.readString(out.resolve("good")));
        assertTrue(Files.isSymbolicLink(out.resolve("dir/loop")));
        assertFalse(Files.exists(outside.resolve("pwned")));
        assertTrue(Files.exists(out.resolve("through/pwned")));
        for (String name : List.of("up", "abs", "trick"))
            assertFalse(PathUtil.exists(out.resolve(name)), name);
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void appliesPermissionsWithoutDangerousBits() throws IOException {
        Path file = root.resolve("mode.zip");
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(file)) {
            int[] modes = {0104777, 0040555, 0100640, 0120777};
            String[] names = {"run", "ro/", "ro/f", "ln"};
            for (int i = 0; i < names.length; i++) {
                ZipArchiveEntry entry = new ZipArchiveEntry(names[i]);
                entry.setUnixMode(modes[i]);
                zip.putArchiveEntry(entry);
                if (names[i].equals("ln"))
                    zip.write(bytes("ro/f"));
                zip.closeArchiveEntry();
            }
        }
        Archive archive = Archive.open(file);
        assertEquals("-rwxrwxrwx", archive.entries(file).stream().filter(entry -> entry.name().equals("run"))
                .findFirst().orElseThrow().attributes());
        assertEquals(List.of(), extractAll(archive));
        assertEquals("rwxr-xr-x", PosixFilePermissions.toString(Files.getPosixFilePermissions(out.resolve("run"))));
        assertEquals("rwxr-xr-x", PosixFilePermissions.toString(Files.getPosixFilePermissions(out.resolve("ro"))));
        assertEquals("rw-r-----", PosixFilePermissions.toString(Files.getPosixFilePermissions(out.resolve("ro/f"))));
        assertEquals(Path.of("ro/f"), Files.readSymbolicLink(out.resolve("ln")));
    }

    @Test
    void asksBeforeOverwritingAndProtectsTheArchive() throws IOException {
        Path file = out.resolve("self.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (String name : List.of("self.zip", "f", "d")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(bytes("new"));
            }
        }
        long size = Files.size(file);
        Files.writeString(out.resolve("f"), "old");
        Files.createDirectory(out.resolve("d"));
        Archive archive = Archive.open(file);
        assertEquals(List.of(), extract(archive, FileOperation.Decision.SKIP, "f"));
        assertEquals("old", Files.readString(out.resolve("f")));
        assertEquals(2, extractAll(archive).size());
        assertEquals("new", Files.readString(out.resolve("f")));
        assertEquals(size, Files.size(file));
    }

    @Test
    void cancelsWithoutLeavingPartialFiles() throws IOException {
        Archive archive = Archive.open(create("a.tar.gz"));
        Path source = archive.file().resolve("폴더");
        FileOperation operation = new FileOperation(FileOperation.Type.EXTRACT,
                List.of(new FileOperation.Item(source, out.resolve("폴더"))), archive);
        operation.setProgressListener((current, done, total) -> operation.cancel());
        operation.run();
        assertTrue(Thread.interrupted());
        assertEquals(List.of(), operation.errors());
        assertEquals(List.of(), tree());
    }

    @Test
    void reportsDamagedArchives() throws IOException {
        for (String name : List.of("x.zip", "x.tar", "x.tar.gz", "x.7z")) {
            Path junk = Files.writeString(root.resolve(name), "압축파일이 아닌 내용 ".repeat(100));
            assertThrows(IOException.class, () -> Archive.open(junk), name);
            byte[] good = Files.readAllBytes(create("good" + name.substring(1)));
            Path cut = Files.write(root.resolve("cut" + name.substring(1)), Arrays.copyOf(good, good.length / 2));
            assertThrows(IOException.class, () -> Archive.open(cut), "잘린 " + name);
        }
        Files.write(root.resolve("empty.tar"), new byte[10240]);
        assertEquals(1, Archive.open(root.resolve("empty.tar")).entries(root.resolve("empty.tar")).size());
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void closesTheFileAfterAFailure() throws IOException {
        for (String name : List.of("x.zip", "x.tar", "x.tar.gz", "x.7z")) {
            Path junk = Files.writeString(root.resolve(name), "압축파일이 아닌 내용 ".repeat(100));
            assertThrows(IOException.class, () -> Archive.open(junk), name);
            try (Stream<Path> open = Files.list(Path.of("/proc/self/fd"))) {
                for (Path descriptor : open.toList()) {
                    if (Files.isSymbolicLink(descriptor))
                        assertFalse(Files.readSymbolicLink(descriptor).equals(junk), name);
                }
            }
        }
    }

    @Test
    void detectsWrongContents() throws IOException {
        for (String name : List.of("a.zip", "a.7z", "a.tar.gz")) {
            Path file = create(name);
            byte[] data = Files.readAllBytes(file);
            data[data.length / 2] ^= 0x55; // 난수로 채운 파일의 한가운데
            Files.write(file, data);
            List<String> errors;
            try {
                errors = extractAll(Archive.open(file));
            } catch (IOException e) { // tar.gz는 열 때 끝까지 읽으므로 바로 알 수 있다.
                errors = List.of(e.getMessage());
            }
            assertEquals(1, errors.size(), name);
            assertFalse(Files.exists(out.resolve("폴더/안쪽/big.bin")), name);
            assertFalse(tree().stream().anyMatch(path -> path.endsWith(".part")));
        }
    }

    @Test
    void refusesToReadAChangedArchive() throws IOException {
        Archive archive = Archive.open(create("a.zip"));
        Files.write(archive.file(), new byte[] {1});
        assertEquals(1, extract(archive, FileOperation.Decision.OVERWRITE, "empty").size());
        assertEquals(List.of(), tree());
    }

    @Test
    void lastDuplicateWins() throws IOException {
        Path file = root.resolve("dup.tar");
        try (TarArchiveOutputStream tar = tar(Files.newOutputStream(file), "UTF-8")) {
            put(tar, "f", bytes("1"));
            put(tar, "f", bytes("22"));
        }
        assertEquals(List.of(), extractAll(Archive.open(file)));
        assertEquals("22", Files.readString(out.resolve("f")));
    }

    @Test
    void repairsNamesForWindows() {
        assertEquals("a_b_", PathUtil.validName("a:b.", true));
        assertEquals("_nul.txt", PathUtil.validName("nul.txt", true));
        assertEquals("a:b.", PathUtil.validName("a:b.", false));
        assertEquals("_.._x", PathUtil.validName("\\..\\x", true));
    }

    @Test
    void checksLinkTargets() {
        Path base = root.resolve("d");
        assertTrue(FileOperation.staysInside(base, "../x", root));
        assertFalse(FileOperation.staysInside(base, "../../x", root));
        assertFalse(FileOperation.staysInside(base, "x/../y", root));
        assertFalse(FileOperation.staysInside(base, root.toString(), root));
        assertFalse(FileOperation.staysInside(base, "", root));
    }
}
