package imfile;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.CRC32;
import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.compress.PasswordRequiredException;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.archivers.zip.UnsupportedZipFeatureException;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

/**
 * 압축파일 하나의 내용(읽기 전용). 안에 있는 항목은 "/폴더/a.zip/안쪽/파일"처럼 압축파일의 경로 뒤에
 * 이어 붙인 경로로 나타낸다. 목록만 기억하고 파일은 열어 두지 않으므로 압축파일을 지우거나 옮길 수 있다.
 */
final class Archive {
    enum Kind { DIRECTORY, FILE, LINK, OTHER }

    /**
     * path는 안쪽 경로("a/b.txt"), mode는 유닉스 권한(모르면 0). ordinal은 내용이 들어 있는 항목의 순서이고
     * 폴더는 -1. link는 링크가 가리키는 곳이며, 내용을 읽어야 알 수 있으면 null.
     */
    record Item(String path, Kind kind, long size, long modified, int mode, int ordinal, String link) {
        String name() {
            return path.substring(path.lastIndexOf('/') + 1);
        }
    }

    /** 압축파일에 적힌 그대로의 항목. hardLink이면 link의 내용을 함께 쓴다. */
    private record Raw(String name, Kind kind, long size, long modified, int mode, String link, boolean hardLink) {}

    interface Reader {
        void read(int ordinal, InputStream in) throws IOException;
    }

    /** 사용자에게 그대로 보여 줄 수 있는 설명이 든 오류 */
    private static final class ArchiveException extends IOException {
        private static final long serialVersionUID = 1;

        ArchiveException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final List<String> EXTENSIONS = List.of(".zip", ".jar", ".tar", ".tar.gz", ".7z");
    private static final int TYPE_MASK = 0170000;
    private static final int MAX_LINK = 4096;

    private final Path file;
    private final long fileSize;
    private final FileTime fileModified;
    private final Map<String, Item> items = new HashMap<>();
    private final Map<String, List<Item>> children = new HashMap<>();
    private final Map<String, String> safePaths = new HashMap<>();
    private final Set<String> usedPaths = new HashSet<>();
    private int excluded;

    private Archive(Path file) throws IOException {
        this.file = file;
        fileSize = Files.size(file);
        fileModified = Files.getLastModifiedTime(file);
    }

    static boolean isSupported(Path path) {
        String name = PathUtil.displayName(path).toLowerCase(Locale.ROOT);
        return EXTENSIONS.stream().anyMatch(name::endsWith) && Files.isRegularFile(path);
    }

    /** path가 압축파일이거나 그 안의 경로이면 그 압축파일, 아니면 null */
    static Path locate(Path path) {
        for (Path p = path; p != null; p = p.getParent()) {
            if (isSupported(p))
                return p;
        }
        return null;
    }

    /** 목록을 읽는다. tar.gz는 끝까지 풀어 봐야 하므로 오래 걸릴 수 있다. */
    static Archive open(Path file) throws IOException {
        Archive archive = new Archive(file);
        guard(() -> {
            archive.index(archive.list());
            return null;
        });
        return archive;
    }

    Path file() {
        return file;
    }

    /** 폴더 밖을 가리키는 경로("../")라서 목록에서 뺀 항목 수 */
    int excluded() {
        return excluded;
    }

    /** 목록을 읽은 뒤에 압축파일이 바뀌었거나 없어졌는지 */
    boolean isChanged() {
        try {
            return Files.size(file) != fileSize || !Files.getLastModifiedTime(file).equals(fileModified);
        } catch (IOException e) {
            return true;
        }
    }

    // ---- 목록 ----

    /** 전체 경로로 찾는다. 없으면 null. 압축파일 자신은 최상위 폴더이다. */
    Item item(Path path) {
        return items.get(inner(path));
    }

    List<Item> children(Item directory) {
        return children.getOrDefault(directory.path, List.of());
    }

    private String inner(Path path) {
        if (path.equals(file))
            return "";
        String inner = file.relativize(path).toString();
        return PathUtil.WINDOWS ? inner.replace('\\', '/') : inner;
    }

    /** 목록에 보일 내용. 폴더가 아니면 null. */
    List<FileList.Entry> entries(Path directory) {
        Item parent = item(directory);
        if (parent == null || parent.kind != Kind.DIRECTORY)
            return null;
        List<FileList.Entry> result = new ArrayList<>();
        result.add(new FileList.Entry(directory.getParent(), "..", "", 0, 0, "", true, true));
        for (Item item : children(parent)) {
            boolean isDirectory = item.kind == Kind.DIRECTORY;
            result.add(new FileList.Entry(directory.resolve(item.name()), item.name(),
                    FileList.suffix(item.name(), isDirectory), item.size, item.modified, attributes(item),
                    isDirectory, false));
        }
        return result;
    }

    private static String attributes(Item item) {
        String type = switch (item.kind) {
            case DIRECTORY -> "d";
            case LINK -> "l";
            case FILE, OTHER -> "-";
        };
        if (PathUtil.WINDOWS)
            return item.kind == Kind.LINK ? "L" : "";
        return item.mode == 0 ? "" : type + PosixFilePermissions.toString(permissions(item.mode));
    }

    static Set<PosixFilePermission> permissions(int mode) {
        Set<PosixFilePermission> result = EnumSet.noneOf(PosixFilePermission.class);
        PosixFilePermission[] all = PosixFilePermission.values(); // 소유자 읽기부터 그 밖의 실행까지의 순서
        for (int i = 0; i < all.length; i++) {
            if ((mode & 0400 >> i) != 0)
                result.add(all[i]);
        }
        return result;
    }

    private void index(List<Raw> raws) {
        items.put("", new Item("", Kind.DIRECTORY, 0, fileModified.toMillis(), 0, -1, null));
        for (int ordinal = 0; ordinal < raws.size(); ordinal++) {
            Raw raw = raws.get(ordinal);
            String path = safePath(raw.name);
            if (path == null)
                excluded++;
            else if (!path.isEmpty())
                add(path, raw, ordinal);
        }
        for (Item item : items.values()) {
            if (!item.path.isEmpty())
                children.computeIfAbsent(parent(item.path), key -> new ArrayList<>()).add(item);
        }
        safePaths.clear();
        usedPaths.clear();
    }

    private void add(String path, Raw raw, int ordinal) {
        // 폴더 항목이 따로 없는 압축파일도 많다. 파일이나 링크와 이름이 같으면 폴더가 우선이다.
        for (String p = parent(path); !p.isEmpty(); p = parent(p)) {
            Item item = items.get(p);
            if (item == null || item.kind != Kind.DIRECTORY)
                items.put(p, new Item(p, Kind.DIRECTORY, 0, 0, 0, -1, null));
        }
        Item old = items.get(path);
        if (raw.kind == Kind.DIRECTORY) {
            items.put(path, new Item(path, Kind.DIRECTORY, 0, raw.modified, raw.mode, -1, null));
        } else if (old != null && old.kind == Kind.DIRECTORY) {
            excluded++;
        } else if (raw.hardLink) {
            String target = safePath(raw.link);
            Item source = target == null ? null : items.get(target);
            items.put(path, source == null || source.kind != Kind.FILE
                    ? new Item(path, Kind.OTHER, 0, raw.modified, raw.mode, ordinal, null)
                    : new Item(path, Kind.FILE, source.size, raw.modified, raw.mode, source.ordinal, null));
        } else { // 같은 이름이 또 나오면 나중에 추가한 것이 최신이다.
            items.put(path, new Item(path, raw.kind, Math.max(0, raw.size), raw.modified, raw.mode, ordinal, raw.link));
        }
    }

    private static String parent(String path) {
        return path.substring(0, Math.max(0, path.lastIndexOf('/')));
    }

    /**
     * 풀 폴더 밖으로 나갈 수 없는 상대 경로로 바꾼다. ".."이 있으면 null. 이 운영체제에서 쓸 수 없는
     * 이름은 고치고, 고친 이름이 겹치면 번호를 붙인다.
     */
    private String safePath(String name) {
        String original = "";
        String safe = "";
        for (String part : name.split("/")) {
            if (part.isEmpty() || part.equals("."))
                continue;
            if (part.equals(".."))
                return null;
            original += "/" + part;
            String known = safePaths.get(original);
            if (known == null) {
                String base = (safe.isEmpty() ? "" : safe + "/") + PathUtil.validName(part);
                known = base;
                for (int i = 2; !usedPaths.add(known); i++)
                    known = base + "_" + i;
                safePaths.put(original, known);
            }
            safe = known;
        }
        return safe;
    }

    // ---- 형식별 처리 ----

    private boolean is(String... extensions) {
        String name = PathUtil.displayName(file).toLowerCase(Locale.ROOT);
        for (String extension : extensions) {
            if (name.endsWith(extension))
                return true;
        }
        return false;
    }

    private List<Raw> list() throws IOException {
        if (is(".zip", ".jar")) {
            try (ZipFile zip = openZip()) {
                return listZip(Collections.list(zip.getEntries()));
            }
        }
        if (is(".7z")) {
            try (SevenZFile sevenZ = open7z()) {
                return list7z(sevenZ);
            }
        }
        List<Raw> raws = listTar("UTF-8");
        // UTF-8로 읽을 수 없는 바이트는 '?'가 된다. 이름에 원래 '?'가 있을 수도 있으므로 바이트를 그대로
        // 읽어서 확인한다. PAX 형식의 이름은 언제나 UTF-8이라서 두 번 모두 같게 읽힌다.
        if (!Charset.isSupported("MS949") || raws.stream().noneMatch(raw -> raw.name.indexOf('?') >= 0))
            return raws;
        List<Raw> bytes = listTar("ISO-8859-1");
        for (int i = 0; i < raws.size(); i++) {
            String name = bytes.get(i).name;
            if (!name.equals(raws.get(i).name)
                    && decode(name.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8) == null)
                return koreanNames(raws, bytes);
        }
        return raws;
    }

    /** 예전 Windows에서 만든 tar의 한글 이름은 CP949이다. */
    private static List<Raw> koreanNames(List<Raw> raws, List<Raw> bytes) {
        List<Raw> result = new ArrayList<>();
        for (int i = 0; i < raws.size(); i++) {
            Raw raw = raws.get(i);
            result.add(new Raw(koreanName(raw.name, bytes.get(i).name), raw.kind, raw.size, raw.modified, raw.mode,
                    raw.link == null ? null : koreanName(raw.link, bytes.get(i).link), raw.hardLink));
        }
        return result;
    }

    private static String koreanName(String utf8, String bytes) {
        String korean = utf8.equals(bytes) ? null
                : decode(bytes.getBytes(StandardCharsets.ISO_8859_1), Charset.forName("MS949"));
        return korean == null ? utf8 : korean;
    }

    /** 고른 항목의 내용을 압축파일에 들어 있는 순서대로 한 번에 읽는다. */
    void read(Set<Integer> ordinals, Reader reader) throws IOException {
        if (isChanged())
            throw new ArchiveException("압축파일이 바뀌었습니다. 새로 고친(Ctrl+R) 뒤에 다시 하세요", null);
        NavigableSet<Integer> wanted = new TreeSet<>(ordinals);
        if (wanted.isEmpty())
            return;
        guard(() -> {
            if (is(".zip", ".jar"))
                readZip(wanted, reader);
            else if (is(".7z"))
                read7z(wanted, reader);
            else
                readTar(wanted, reader);
            return null;
        });
    }

    /** 파일의 앞부분 */
    byte[] head(Item item, int maximum) throws IOException {
        byte[][] result = {new byte[0]};
        read(Set.of(item.ordinal), (ordinal, in) -> result[0] = in.readNBytes(maximum));
        return result[0];
    }

    /** zip과 7z에서 링크가 가리키는 곳은 링크의 내용이다. */
    static String readLink(InputStream in) throws IOException {
        byte[] data = in.readNBytes(MAX_LINK + 1);
        if (data.length > MAX_LINK)
            throw new ArchiveException("링크가 올바르지 않습니다", null);
        return Viewer.decode(data);
    }

    private ZipFile openZip() throws IOException {
        return ZipFile.builder().setPath(file).get();
    }

    private static List<Raw> listZip(List<ZipArchiveEntry> entries) {
        // UTF-8이라는 표시가 없으면 압축한 프로그램의 언어로 적혀 있다. 짧은 CP949 이름은 우연히 UTF-8로도
        // 읽힐 수 있으므로 압축파일 전체를 보고 정한다.
        boolean utf8 = entries.stream().filter(Archive::isUnmarked)
                .allMatch(entry -> decode(entry.getRawName(), StandardCharsets.UTF_8) != null);
        List<Raw> raws = new ArrayList<>();
        for (ZipArchiveEntry entry : entries) {
            String name = entry.getName();
            if (isUnmarked(entry)) {
                String decoded = decode(entry.getRawName(),
                        utf8 || !Charset.isSupported("MS949") ? StandardCharsets.UTF_8 : Charset.forName("MS949"));
                name = decoded != null ? decoded : Viewer.decode(entry.getRawName());
            }
            if (entry.getPlatform() != ZipArchiveEntry.PLATFORM_UNIX)
                name = name.replace('\\', '/');
            int mode = entry.getUnixMode();
            raws.add(new Raw(name, kind(mode, name.endsWith("/")), entry.getSize(), Math.max(0, entry.getTime()),
                    mode & 0777, null, false));
        }
        return raws;
    }

    private static boolean isUnmarked(ZipArchiveEntry entry) {
        return entry.getNameSource() == ZipArchiveEntry.NameSource.NAME && entry.getRawName() != null;
    }

    private static String decode(byte[] name, Charset charset) {
        try {
            return charset.newDecoder().decode(ByteBuffer.wrap(name)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static Kind kind(int mode, boolean directory) {
        if (directory)
            return Kind.DIRECTORY;
        return switch (mode & TYPE_MASK) {
            case 0, 0100000 -> Kind.FILE;
            case 0040000 -> Kind.DIRECTORY;
            case 0120000 -> Kind.LINK;
            default -> Kind.OTHER;
        };
    }

    private void readZip(NavigableSet<Integer> wanted, Reader reader) throws IOException {
        try (ZipFile zip = openZip()) {
            List<ZipArchiveEntry> entries = Collections.list(zip.getEntries());
            for (int ordinal : wanted) {
                ZipArchiveEntry entry = entries.get(ordinal);
                reader.read(ordinal, new EntryStream(() -> {
                    if (entry.getGeneralPurposeBit().usesEncryption())
                        throw new PasswordRequiredException(entry.getName());
                    return zip.getInputStream(entry);
                }, entry.getSize(), entry.getCrc()));
            }
        }
    }

    private SevenZFile open7z() throws IOException {
        // 압축을 풀 때 쓰는 사전의 크기는 압축파일이 정하므로 쓸 수 있는 메모리 안으로 제한한다.
        long limit = Math.min(Integer.MAX_VALUE, Runtime.getRuntime().maxMemory() / 1024 * 3 / 4);
        SeekableByteChannel channel = Files.newByteChannel(file);
        try {
            return SevenZFile.builder().setSeekableByteChannel(channel).setMaxMemoryLimitKiB((int) limit).get();
        } catch (Throwable e) {
            channel.close(); // 라이브러리는 열지 못했을 때 닫지 않는다. 그러면 Windows에서 지울 수 없게 된다.
            throw e;
        }
    }

    private static List<SevenZArchiveEntry> entries7z(SevenZFile sevenZ) {
        List<SevenZArchiveEntry> entries = new ArrayList<>();
        sevenZ.getEntries().forEach(entries::add);
        return entries;
    }

    private static List<Raw> list7z(SevenZFile sevenZ) {
        List<Raw> raws = new ArrayList<>();
        for (SevenZArchiveEntry entry : entries7z(sevenZ)) {
            int attributes = entry.getHasWindowsAttributes() ? entry.getWindowsAttributes() : 0;
            int mode = (attributes & 0x8000) != 0 ? attributes >>> 16 : 0; // 유닉스에서 만든 7z의 확장
            Kind kind = entry.isAntiItem() ? Kind.OTHER : kind(mode, entry.isDirectory());
            String name = entry.getName() == null ? "" : entry.getName();
            raws.add(new Raw(name, kind, entry.getSize(),
                    entry.getHasLastModifiedDate() ? Math.max(0, entry.getLastModifiedTime().toMillis()) : 0,
                    mode & 0777, null, false));
        }
        return raws;
    }

    private void read7z(NavigableSet<Integer> wanted, Reader reader) throws IOException {
        try (SevenZFile sevenZ = open7z()) {
            List<SevenZArchiveEntry> entries = entries7z(sevenZ);
            IOException[] failure = {null};
            for (int ordinal : wanted) { // 앞에서부터 차례로 읽으면 함께 압축된 파일을 한 번만 푼다.
                SevenZArchiveEntry entry = entries.get(ordinal);
                reader.read(ordinal, new EntryStream(() -> {
                    if (!entry.hasStream())
                        return new ByteArrayInputStream(new byte[0]);
                    try {
                        return sevenZ.getInputStream(entry);
                    } catch (IOException e) {
                        failure[0] = e;
                        throw e;
                    } catch (RuntimeException e) {
                        // 묶음의 첫 파일을 열지 못하면 나머지에서는 엉뚱한 예외가 나므로 처음 이유를 알린다.
                        if (failure[0] != null)
                            throw failure[0];
                        throw e;
                    }
                }, entry.getSize(), -1));
            }
        }
    }

    private InputStream openTar() throws IOException {
        InputStream in = new BufferedInputStream(Files.newInputStream(file), 64 * 1024);
        if (!is(".gz"))
            return in;
        try {
            return new BufferedInputStream(GzipCompressorInputStream.builder().setInputStream(in)
                    .setDecompressConcatenated(true).get(), 64 * 1024);
        } catch (IOException | RuntimeException e) {
            in.close();
            throw e;
        }
    }

    private List<Raw> listTar(String encoding) throws IOException {
        List<Raw> raws = new ArrayList<>();
        try (InputStream in = openTar()) {
            in.mark(1);
            int first = in.read();
            in.reset();
            TarArchiveInputStream tar = new TarArchiveInputStream(in, encoding);
            for (TarArchiveEntry entry; (entry = tar.getNextEntry()) != null; )
                raws.add(raw(entry));
            if (raws.isEmpty() && first != 0) // 빈 tar는 0으로 채워져 있다.
                throw new ArchiveException("올바른 압축파일이 아닙니다", null);
            in.transferTo(java.io.OutputStream.nullOutputStream()); // 끝까지 읽어야 gzip이 손상을 알려 준다.
        }
        return raws;
    }

    private static Raw raw(TarArchiveEntry entry) {
        Kind kind = entry.isDirectory() ? Kind.DIRECTORY : entry.isSymbolicLink() ? Kind.LINK
                : entry.isLink() || isTarFile(entry) ? Kind.FILE : Kind.OTHER;
        return new Raw(entry.getName(), kind, entry.isSparse() ? entry.getRealSize() : entry.getSize(),
                Math.max(0, entry.getLastModifiedTime().toMillis()), entry.getMode() & 0777,
                entry.isLink() || entry.isSymbolicLink() ? entry.getLinkName() : null, entry.isLink());
    }

    /** 장치 파일이나 FIFO가 아닌 보통 파일인지 */
    private static boolean isTarFile(TarArchiveEntry entry) {
        return switch (entry.getLinkFlag()) {
            case TarConstants.LF_OLDNORM, TarConstants.LF_NORMAL, TarConstants.LF_CONTIG,
                 TarConstants.LF_GNUTYPE_SPARSE -> true;
            default -> false;
        };
    }

    private void readTar(NavigableSet<Integer> wanted, Reader reader) throws IOException {
        try (InputStream in = openTar()) {
            TarArchiveInputStream tar = new TarArchiveInputStream(in, "UTF-8");
            for (int ordinal = 0; ordinal <= wanted.last(); ordinal++) {
                TarArchiveEntry entry = tar.getNextEntry();
                if (entry == null)
                    throw new ArchiveException("압축파일이 중간에 끝났습니다", null);
                if (wanted.contains(ordinal))
                    reader.read(ordinal, new EntryStream(() -> tar, raw(entry).size, -1));
            }
        }
    }

    // ---- 오류와 손상 검사 ----

    private interface Action<T> {
        T run() throws IOException;
    }

    /** 잘못 만들어진 압축파일은 라이브러리 안에서 여러 가지 예외를 일으키므로 모두 읽기 오류로 바꾼다. */
    private static <T> T guard(Action<T> action) throws IOException {
        try {
            return action.run();
        } catch (ArchiveException | FileSystemException | ClosedByInterruptException e) {
            throw e;
        } catch (PasswordRequiredException e) {
            throw new ArchiveException("암호가 걸린 압축파일은 지원하지 않습니다", e);
        } catch (MemoryLimitException | OutOfMemoryError e) {
            throw new ArchiveException("압축을 푸는 데 필요한 메모리가 부족합니다", e);
        } catch (UnsupportedZipFeatureException | LinkageError e) {
            throw new ArchiveException("지원하지 않는 압축 방식입니다", e);
        } catch (IOException | RuntimeException e) {
            String message = String.valueOf(e.getMessage());
            // 7z 라이브러리는 압축 방식을 모를 때도 보통의 IOException을 던진다.
            if (message.startsWith("Unsupported compression method") || message.startsWith("Multi input/output"))
                throw new ArchiveException("지원하지 않는 압축 방식입니다", e);
            throw new ArchiveException("압축파일이 손상되었거나 형식이 올바르지 않습니다", e);
        }
    }

    /** 항목 하나의 내용. 크기와 CRC(모르면 -1)가 목록과 다르면 오류로 알린다. */
    private static final class EntryStream extends InputStream {
        private final Action<InputStream> opener;
        private final long size;
        private final long expectedCrc;
        private final CRC32 crc = new CRC32();
        private InputStream in;
        private long count;

        EntryStream(Action<InputStream> opener, long size, long expectedCrc) {
            this.opener = opener;
            this.size = size;
            this.expectedCrc = expectedCrc;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] data, int offset, int length) throws IOException {
            if (length == 0)
                return 0;
            return guard(() -> {
                if (in == null)
                    in = opener.run();
                int n = in.read(data, offset, length);
                if (n > 0) {
                    count += n;
                    crc.update(data, offset, n);
                }
                // 적힌 것보다 끝없이 큰 파일로 디스크를 채우지 못하게 한다.
                if (size >= 0 && (count > size || n < 0 && count < size)
                        || n < 0 && expectedCrc >= 0 && crc.getValue() != expectedCrc)
                    throw new ArchiveException("압축파일이 손상되었습니다", null);
                return n;
            });
        }
    }
}
