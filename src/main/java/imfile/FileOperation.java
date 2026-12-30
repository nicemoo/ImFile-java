package imfile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 복사/이동/삭제/압축 풀기 엔진. run()은 작업 스레드에서 호출하며 UI에 의존하지 않는다. */
final class FileOperation {
    enum Type { COPY, MOVE, TRASH, DELETE, EXTRACT }

    enum Decision { OVERWRITE, OVERWRITE_ALL, SKIP, SKIP_ALL, CANCEL }

    /** destination은 최종 경로(대상 폴더가 아님). 삭제 작업에서는 null. */
    record Item(Path source, Path destination) {}

    interface ProgressListener {
        void progress(Path current, long done, long total);
    }

    /** 대상 파일이 이미 있을 때 작업 스레드에서 호출된다. */
    interface ConflictHandler {
        Decision resolve(Path source, Path destination);
    }

    private enum Kind { DIRECTORY, FILE, SYMLINK, OTHER }

    private static final AtomicInteger TEMPORARY_COUNTER = new AtomicInteger();

    private final Type type;
    private final List<Item> items;
    private final Archive archive; // EXTRACT가 아니면 null
    private final List<String> errors = new ArrayList<>();
    private ProgressListener progressListener = (current, done, total) -> {};
    private ConflictHandler conflictHandler = (source, destination) -> Decision.SKIP; // 없으면 덮어쓰지 않는 쪽이 안전하다.
    private volatile boolean canceled;
    private volatile Thread extractor; // 압축을 푸는 스레드
    private boolean overwriteAll;
    private boolean skipAll;
    private long done; // 복사/이동은 바이트, 삭제는 항목 수
    private long total;
    private long lastReport;
    private ByteBuffer buffer;

    FileOperation(Type type, List<Item> items) {
        this(type, items, null);
    }

    /** EXTRACT이면 items의 원본은 archive 안의 경로이다. */
    FileOperation(Type type, List<Item> items, Archive archive) {
        this.type = type;
        this.items = List.copyOf(items);
        this.archive = archive;
    }

    Type type() {
        return type;
    }

    Archive archive() {
        return archive;
    }

    void setProgressListener(ProgressListener listener) {
        progressListener = listener;
    }

    void setConflictHandler(ConflictHandler handler) {
        conflictHandler = handler;
    }

    /** 어느 스레드에서나 호출할 수 있다. */
    void cancel() {
        canceled = true;
        // 필요 없는 부분을 건너뛰느라 오래 읽고 있을 수 있으므로 깨운다.
        Thread thread = extractor;
        if (thread != null)
            thread.interrupt();
    }

    boolean isCanceled() {
        return canceled;
    }

    /** run()이 끝난 뒤에만 읽을 것 */
    List<String> errors() {
        return errors;
    }

    void run() {
        if (type == Type.EXTRACT) {
            extractor = Thread.currentThread();
            try {
                new Extraction().run();
            } finally {
                extractor = null;
            }
            return;
        }
        if (type == Type.TRASH) {
            total = items.size();
            for (Item item : items) {
                if (canceled)
                    return;
                report(item.source, true);
                try {
                    Trash.move(item.source);
                } catch (IOException e) {
                    fail(item.source, "휴지통으로 옮길 수 없습니다: " + message(e));
                }
                done++;
            }
            return;
        }

        List<Item> pending = new ArrayList<>();
        for (Item item : items) {
            if (canceled)
                return;
            if (type == Type.DELETE || !finishedEarly(item))
                pending.add(item);
        }
        for (Item item : pending)
            scan(item.source);
        for (Item item : pending) {
            if (canceled)
                return;
            if (type == Type.DELETE)
                removeTree(item.source);
            else
                transfer(item.source, item.destination);
        }
    }

    /** 크기를 세기 전에 끝낼 수 있는 항목(할 수 없는 작업, 같은 파일 시스템 안의 이동)을 처리한다. */
    private boolean finishedEarly(Item item) {
        try {
            if (kind(item.source) == Kind.DIRECTORY && !item.source.equals(item.destination)
                    && isInside(item.destination, item.source)) {
                fail(item.source, "폴더를 자기 자신 안으로 복사하거나 이동할 수 없습니다");
                return true;
            }
            if (type != Type.MOVE || PathUtil.exists(item.destination))
                return false;
            report(item.source, false);
            return rename(item.source, item.destination);
        } catch (IOException e) {
            fail(item.source, message(e));
            return true;
        }
    }

    private void scan(Path path) {
        if (canceled)
            return;
        // 읽기 오류는 실제 작업 단계에서 보고한다.
        try {
            BasicFileAttributes attributes = attributes(path);
            Kind kind = kind(attributes);
            if (type == Type.DELETE)
                total++;
            else if (kind == Kind.FILE)
                total += attributes.size();
            if (kind == Kind.DIRECTORY) {
                for (Path child : children(path))
                    scan(child);
            }
        } catch (IOException e) {
            // 위 설명 참고
        }
    }

    /** 원본 전체가 처리되면 true. 건너뜀, 오류, 취소가 하나라도 있으면 false. */
    private boolean transfer(Path source, Path destination) {
        if (canceled)
            return false;
        report(source, false);
        try {
            BasicFileAttributes attributes = attributes(source);
            Kind kind = kind(attributes);
            boolean destinationExists = PathUtil.exists(destination);
            if (destinationExists && isSame(source, destination))
                return fail(source, "원본과 대상이 같습니다");
            if (kind == Kind.DIRECTORY)
                return transferDirectory(source, destination, destinationExists);

            long size = kind == Kind.FILE ? attributes.size() : 0;
            if (destinationExists) {
                if (Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS))
                    return fail(source, "대상에 같은 이름의 폴더가 있습니다");
                if (!mayOverwrite(source, destination)) {
                    done += size;
                    return false;
                }
            }
            if (type == Type.MOVE && rename(source, destination)) {
                done += size;
                return true;
            }
            switch (kind) {
                case FILE -> {
                    if (!copyFile(source, destination))
                        return false;
                }
                case SYMLINK -> copySymlink(source, destination);
                // FIFO, 소켓, 장치 파일은 열기만 해도 멈출 수 있다.
                default -> {
                    return fail(source, "일반 파일이 아니어서 복사할 수 없습니다");
                }
            }
        } catch (IOException e) {
            return fail(source, message(e));
        }
        if (type == Type.MOVE) {
            try {
                removeEntry(source);
            } catch (IOException e) {
                return fail(source, "복사했지만 원본을 지울 수 없습니다: " + message(e));
            }
        }
        return true;
    }

    private boolean transferDirectory(Path source, Path destination, boolean destinationExists) throws IOException {
        if (destinationExists && !Files.isDirectory(destination))
            return fail(source, "대상에 같은 이름의 파일이 있습니다");
        if (!destinationExists) {
            if (type == Type.MOVE && rename(source, destination))
                return true;
            Files.createDirectory(destination);
        }

        boolean complete = true;
        for (Path child : children(source)) {
            if (!transfer(child, destination.resolve(child.getFileName())))
                complete = false;
            if (canceled)
                return false;
        }
        if (!destinationExists)
            copyAttributes(source, destination);

        // 빠진 항목이 있으면 원본 폴더를 남긴다. 삭제는 빈 폴더만 지운다.
        if (complete && type == Type.MOVE) {
            try {
                removeEntry(source);
            } catch (IOException e) {
                return fail(source, "원본 폴더를 지울 수 없습니다: " + message(e));
            }
        }
        return complete;
    }

    private boolean copyFile(Path source, Path destination) throws IOException {
        try (FileChannel in = FileChannel.open(source, StandardOpenOption.READ)) {
            return writeFile(in, source, destination, true, temporary -> copyAttributes(source, temporary));
        }
    }

    /**
     * 취소되면 false. 완성되기 전의 내용이 대상 이름으로 보이지 않도록 임시 파일에 쓴 뒤 이름을 바꾼다.
     * restricted이면 finish가 권한을 정할 때까지 소유자만 읽을 수 있다.
     */
    private boolean writeFile(ReadableByteChannel in, Path source, Path destination, boolean restricted,
                              Consumer<Path> finish) throws IOException {
        if (buffer == null)
            buffer = ByteBuffer.allocateDirect(1024 * 1024);
        Path temporary = temporaryPath(destination);
        boolean finished = false;
        try {
            FileAttribute<?>[] ownerOnly = PathUtil.WINDOWS || !restricted ? new FileAttribute<?>[0]
                    : new FileAttribute<?>[] {
                            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))};
            try (FileChannel out = FileChannel.open(temporary,
                    Set.of(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW), ownerOnly)) {
                while (true) {
                    if (canceled)
                        return false;
                    buffer.clear();
                    int count = in.read(buffer);
                    if (count < 0)
                        break;
                    buffer.flip();
                    while (buffer.hasRemaining())
                        out.write(buffer);
                    done += count;
                    report(source, false);
                }
            }
            finish.accept(temporary);
            replace(temporary, destination);
            finished = true;
            return true;
        } finally {
            if (!finished)
                discard(temporary);
        }
    }

    private void copySymlink(Path source, Path destination) throws IOException {
        createSymlink(Files.readSymbolicLink(source), destination);
    }

    private void createSymlink(Path target, Path destination) throws IOException {
        Path temporary = temporaryPath(destination);
        boolean finished = false;
        try {
            Files.createSymbolicLink(temporary, target);
            replace(temporary, destination);
            finished = true;
        } finally {
            if (!finished)
                discard(temporary);
        }
    }

    /** 압축파일은 앞에서부터 한 번만 읽도록, 무엇을 어디에 풀지 먼저 정한 뒤 들어 있는 순서대로 푼다. */
    private final class Extraction {
        private record Target(Archive.Item item, Path source, Path destination, Path root) {}

        private final Map<Integer, List<Target>> targets = new HashMap<>(); // 하드 링크는 한 내용을 함께 쓴다.
        private final List<Target> directories = new ArrayList<>(); // 새로 만든 폴더
        private final Map<Target, String> links = new LinkedHashMap<>();

        void run() {
            for (Item item : items) {
                if (canceled)
                    return;
                Archive.Item content = archive.item(item.source);
                if (content == null)
                    fail(item.source, "압축파일에 없습니다");
                else
                    plan(new Target(content, item.source, item.destination, item.destination.getParent()));
            }
            try {
                archive.read(targets.keySet(), (ordinal, in) -> {
                    if (canceled)
                        throw new ClosedByInterruptException();
                    extract(targets.remove(ordinal), in);
                });
            } catch (IOException e) {
                if (!canceled) {
                    int count = targets.values().stream().mapToInt(List::size).sum();
                    fail(archive.file(), message(e) + " (풀지 못한 파일 " + count + "개)");
                }
            }
            // 링크를 거쳐 다른 곳에 쓰는 일이 없도록 링크는 파일을 모두 푼 뒤에 만든다.
            links.forEach(this::link);
            // 권한이나 수정 시각은 안에 파일을 만든 뒤에, 안쪽 폴더부터 정한다.
            for (Target target : directories.reversed())
                setAttributes(target.item, target.destination, 0700);
        }

        private void plan(Target target) {
            if (canceled)
                return;
            switch (target.item.kind()) {
                case DIRECTORY -> {
                    try {
                        if (!PathUtil.exists(target.destination)) {
                            Files.createDirectory(target.destination);
                            directories.add(target);
                        } else if (!Files.isDirectory(target.destination)) {
                            fail(target.source, "대상에 같은 이름의 파일이 있습니다");
                            return;
                        }
                    } catch (IOException e) {
                        fail(target.source, message(e));
                        return;
                    }
                    for (Archive.Item child : archive.children(target.item))
                        plan(new Target(child, target.source.resolve(child.name()),
                                target.destination.resolve(child.name()), target.root));
                }
                case OTHER -> fail(target.source, "일반 파일이 아니어서 풀 수 없습니다");
                default -> {
                    if (target.item.link() != null) {
                        links.put(target, target.item.link());
                        return;
                    }
                    total += target.item.size();
                    targets.computeIfAbsent(target.item.ordinal(), key -> new ArrayList<>()).add(target);
                }
            }
        }

        private void extract(List<Target> sameContent, InputStream in) {
            Path written = null; // 내용은 한 번만 읽을 수 있으므로 두 번째부터는 푼 파일을 복사한다.
            for (Target target : sameContent) {
                if (canceled)
                    return;
                report(target.source, false);
                long before = done;
                try {
                    if (target.item.kind() == Archive.Kind.LINK) {
                        links.put(target, Archive.readLink(in));
                    } else if (mayWrite(target)) {
                        if (written != null)
                            copyFile(written, target.destination);
                        else if (writeFile(Channels.newChannel(in), target.source, target.destination,
                                target.item.mode() != 0, temporary -> setAttributes(target.item, temporary, 0)))
                            written = target.destination;
                    }
                } catch (IOException e) {
                    if (canceled)
                        return;
                    fail(target.source, message(e));
                    if (written == null) { // 내용을 일부 읽었을 수 있으므로 이어서 쓰면 앞부분이 빠진 파일이 된다.
                        for (Target rest : sameContent.subList(sameContent.indexOf(target) + 1, sameContent.size()))
                            fail(rest.source, message(e));
                        return;
                    }
                }
                done = before + target.item.size();
            }
        }

        private boolean mayWrite(Target target) {
            if (!PathUtil.exists(target.destination))
                return true;
            if (isSame(archive.file(), target.destination))
                return fail(target.source, "풀고 있는 압축파일 자신은 덮어쓸 수 없습니다");
            if (Files.isDirectory(target.destination, LinkOption.NOFOLLOW_LINKS))
                return fail(target.source, "대상에 같은 이름의 폴더가 있습니다");
            return mayOverwrite(target.source, target.destination);
        }

        private void link(Target target, String text) {
            if (canceled)
                return;
            try {
                if (!staysInside(target.destination.getParent(), text, target.root))
                    fail(target.source, "폴더 밖을 가리키는 링크라서 만들지 않았습니다: " + text);
                else if (mayWrite(target))
                    createSymlink(Path.of(text), target.destination);
            } catch (IOException e) {
                fail(target.source, "링크를 만들 수 없습니다: " + message(e));
            } catch (InvalidPathException | UnsupportedOperationException e) {
                fail(target.source, "링크를 만들 수 없습니다");
            }
        }

        /** 유닉스 권한은 남이 고칠 수 있는 권한과 setuid를 빼고 적용한다. */
        private void setAttributes(Archive.Item item, Path path, int required) {
            if (item.modified() != 0) {
                try {
                    Files.setLastModifiedTime(path, FileTime.fromMillis(item.modified()));
                } catch (IOException e) {
                    // 지원하지 않는 파일 시스템
                }
            }
            if (item.mode() != 0 && !PathUtil.WINDOWS) {
                try {
                    Files.setPosixFilePermissions(path, Archive.permissions(item.mode() & 0755 | required));
                } catch (IOException | UnsupportedOperationException e) {
                    // 지원하지 않는 파일 시스템
                }
            }
        }
    }

    /**
     * directory에 만들 링크가 root 안을 가리키는지. "a/../.."처럼 중간에 있는 ".."은 a가 링크이면 다른 곳을
     * 가리키므로 맨 앞에 있는 것만 허용한다.
     */
    static boolean staysInside(Path directory, String link, Path root) {
        Path target = Path.of(link);
        if (link.isEmpty() || target.isAbsolute() || target.getRoot() != null)
            return false;
        boolean named = false;
        for (Path part : target) {
            if (!part.toString().equals(".."))
                named |= !part.toString().equals(".");
            else if (named)
                return false;
        }
        return directory.resolve(target).normalize().startsWith(root.normalize());
    }

    private boolean removeTree(Path path) {
        if (canceled)
            return false;
        report(path, false);
        try {
            // 심볼릭 링크와 폴더 연결(junction)은 링크만 지우고 가리키는 폴더 안으로 들어가지 않는다.
            if (kind(path) == Kind.DIRECTORY) {
                boolean complete = true;
                for (Path child : children(path)) {
                    if (!removeTree(child))
                        complete = false;
                }
                if (!complete || canceled)
                    return false;
            }
            removeEntry(path);
        } catch (IOException e) {
            return fail(path, message(e));
        }
        done++;
        return true;
    }

    private boolean mayOverwrite(Path source, Path destination) {
        if (overwriteAll)
            return true;
        if (skipAll)
            return false;
        switch (conflictHandler.resolve(source, destination)) {
            case OVERWRITE:
                return true;
            case OVERWRITE_ALL:
                overwriteAll = true;
                return true;
            case SKIP_ALL:
                skipAll = true;
                return false;
            case CANCEL:
                canceled = true;
                return false;
            default:
                return false;
        }
    }

    private void report(Path current, boolean force) {
        long now = System.nanoTime();
        if (!force && lastReport != 0 && now - lastReport < 50_000_000)
            return;
        lastReport = now;
        progressListener.progress(current, done, total);
    }

    private boolean fail(Path path, String reason) {
        errors.add(path + ": " + reason);
        return false;
    }

    // ---- 파일 시스템 도우미 ----

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static Kind kind(Path path) throws IOException {
        return kind(attributes(path));
    }

    private static Kind kind(BasicFileAttributes attributes) {
        if (attributes.isSymbolicLink())
            return Kind.SYMLINK;
        // Windows의 폴더 연결(junction)은 폴더이면서 isOther()이다. 폴더로 다루면 삭제할 때
        // 가리키는 폴더의 내용까지 지우게 된다.
        if (attributes.isDirectory())
            return attributes.isOther() ? Kind.OTHER : Kind.DIRECTORY;
        // Windows에서는 OneDrive 파일 등도 isOther()일 수 있지만 보통 파일처럼 읽을 수 있다.
        return attributes.isRegularFile() || PathUtil.WINDOWS ? Kind.FILE : Kind.OTHER;
    }

    private static boolean isSame(Path a, Path b) {
        try {
            return a.equals(b) || Files.isSameFile(a, b);
        } catch (IOException e) { // 끊어진 링크
            return false;
        }
    }

    private static List<Path> children(Path directory) throws IOException {
        List<Path> result = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path child : stream)
                result.add(child);
        } catch (DirectoryIteratorException e) {
            throw e.getCause();
        }
        return result;
    }

    /** 대상 파일이 있으면 덮어쓴다. 다른 드라이브라서 이름만 바꿀 수 없으면 false. */
    private static boolean rename(Path from, Path to) throws IOException {
        try {
            replace(from, to);
            return true;
        } catch (AtomicMoveNotSupportedException e) {
            return false;
        }
    }

    private static void replace(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
    }

    /** 파일이나 빈 폴더 하나를 지운다. */
    private static void removeEntry(Path path) throws IOException {
        try {
            Files.delete(path);
        } catch (AccessDeniedException e) {
            // Windows는 읽기 전용이면 삭제를 거부한다. 삭제는 이미 확인받았으므로 속성을 풀고 다시 한다.
            DosFileAttributeView view = PathUtil.WINDOWS
                    ? Files.getFileAttributeView(path, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS) : null;
            if (view == null || !view.readAttributes().isReadOnly())
                throw e;
            view.setReadOnly(false);
            try {
                Files.delete(path);
            } catch (IOException again) {
                view.setReadOnly(true);
                throw again;
            }
        }
    }

    private static void discard(Path temporary) {
        try {
            if (PathUtil.exists(temporary))
                removeEntry(temporary);
        } catch (IOException e) {
            // 원래 오류를 알리는 것이 더 중요하다.
        }
    }

    /** 수정 시각과 권한(Windows는 속성). 지원하지 않는 파일 시스템도 있으므로 실패는 무시한다. */
    private static void copyAttributes(Path source, Path destination) {
        try {
            Files.setLastModifiedTime(destination, Files.getLastModifiedTime(source));
        } catch (IOException e) {
            // 무시
        }
        try {
            if (PathUtil.WINDOWS) {
                DosFileAttributes from = Files.readAttributes(source, DosFileAttributes.class);
                DosFileAttributeView to = Files.getFileAttributeView(destination, DosFileAttributeView.class);
                to.setHidden(from.isHidden());
                to.setSystem(from.isSystem());
                to.setArchive(from.isArchive());
                to.setReadOnly(from.isReadOnly());
            } else {
                Files.getFileAttributeView(destination, PosixFileAttributeView.class)
                        .setPermissions(Files.getPosixFilePermissions(source));
            }
        } catch (IOException | UnsupportedOperationException e) {
            // 무시
        }
    }

    private static Path temporaryPath(Path destination) {
        Path path;
        do {
            path = destination.resolveSibling(".imfile-" + ProcessHandle.current().pid() + "-"
                    + TEMPORARY_COUNTER.incrementAndGet() + ".part");
        } while (PathUtil.exists(path));
        return path;
    }

    /** path가 실제로 directory 안에 생기는지. 링크를 거쳐 들어가는 경우도 찾는다. */
    private static boolean isInside(Path path, Path directory) throws IOException {
        Path real = directory.toRealPath();
        for (Path p = path; p != null; p = p.getParent()) {
            if (Files.exists(p))
                return p.toRealPath().startsWith(real);
        }
        return false;
    }

    static String message(IOException e) {
        if (e instanceof AccessDeniedException)
            return "권한이 없거나 사용 중입니다";
        if (e instanceof NoSuchFileException)
            return "파일이나 폴더가 없습니다";
        if (e instanceof FileAlreadyExistsException)
            return "같은 이름이 이미 있습니다";
        if (e instanceof DirectoryNotEmptyException)
            return "폴더가 비어 있지 않습니다";
        if (e instanceof FileSystemException f && f.getReason() != null)
            return f.getReason();
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }
}
