package imfile;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 한 폴더의 목록. 커서와 별개인 Total Commander 방식의 "선택 표시"도 관리한다. */
final class FileList {
    enum Column { NAME, EXTENSION, SIZE, MODIFIED, ATTRIBUTES }

    /** parent는 ".." 항목. path는 전체 경로. */
    record Entry(Path path, String name, String suffix, long size, long modified, String attributes,
                 boolean directory, boolean parent) {}

    private Path path;
    private Path archiveFile;
    private final List<Entry> entries = new ArrayList<>();
    private final Set<Path> marked = new HashSet<>();
    private Column sortColumn = Column.NAME;
    private boolean ascending = true;

    Path path() {
        return path;
    }

    /** 압축파일 안을 보고 있으면 그 압축파일, 아니면 null */
    Path archiveFile() {
        return archiveFile;
    }

    int size() {
        return entries.size();
    }

    Entry get(int row) {
        return entries.get(row);
    }

    Column sortColumn() {
        return sortColumn;
    }

    boolean ascending() {
        return ascending;
    }

    /** 폴더를 읽을 수 없으면 예외를 던지고 지금 목록을 그대로 둔다. */
    void load(Path directory, boolean showHidden) throws IOException {
        List<Entry> loaded = new ArrayList<>();
        if (directory.getParent() != null)
            loaded.add(new Entry(directory.getParent(), "..", "", 0, 0, "", true, true));
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path child : stream) {
                Entry entry = read(child, showHidden);
                if (entry != null)
                    loaded.add(entry);
            }
        } catch (DirectoryIteratorException e) {
            throw e.getCause();
        }
        show(directory, null, loaded);
    }

    /** 미리 읽은 목록(압축파일의 내용)을 보여 준다. */
    void show(Path directory, Path archive, List<Entry> loaded) {
        path = directory;
        archiveFile = archive;
        entries.clear();
        entries.addAll(loaded);
        Set<Path> present = new HashSet<>();
        for (Entry entry : entries)
            present.add(entry.path);
        marked.retainAll(present); // 다른 폴더로 옮기면 모두 풀린다.
        sort(sortColumn, ascending);
    }

    private static Entry read(Path path, boolean showHidden) {
        String name = path.getFileName().toString();
        boolean hidden = !PathUtil.WINDOWS && name.startsWith(".");
        if (hidden && !showHidden)
            return null;
        boolean directory = false;
        long size = 0;
        long modified = 0;
        String attributesText = "";
        try {
            BasicFileAttributes own = PathUtil.WINDOWS
                    ? Files.readAttributes(path, DosFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                    : Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (own instanceof DosFileAttributes dos && dos.isHidden() && !showHidden)
                return null;
            BasicFileAttributes target = own;
            if (own.isSymbolicLink()) {
                try {
                    target = Files.readAttributes(path, BasicFileAttributes.class);
                } catch (IOException e) {
                    // 끊어진 링크는 링크 자체의 정보를 보여 준다.
                }
            }
            directory = target.isDirectory();
            size = directory ? 0 : target.size();
            modified = target.lastModifiedTime().toMillis();
            attributesText = attributesText(own, directory);
        } catch (IOException | UnsupportedOperationException e) {
            // 정보를 읽을 수 없어도 이름은 보여 준다.
        }
        return new Entry(path, name, suffix(name, directory), size, modified, attributesText, directory, false);
    }

    /** ".bashrc" 같은 숨김 파일의 이름은 확장자로 보지 않는다. */
    static String suffix(String name, boolean directory) {
        int dot = name.lastIndexOf('.');
        return !directory && dot > 0 ? name.substring(dot + 1) : "";
    }

    private static String attributesText(BasicFileAttributes attributes, boolean directory) {
        if (attributes instanceof DosFileAttributes dos) {
            return (dos.isReadOnly() ? "R" : "") + (dos.isHidden() ? "H" : "")
                    + (dos.isSymbolicLink() || dos.isOther() && dos.isDirectory() ? "L" : "");
        }
        String permissions = PosixFilePermissions.toString(((PosixFileAttributes) attributes).permissions());
        return (attributes.isSymbolicLink() ? "l" : directory ? "d" : "-") + permissions;
    }

    /** 없으면 -1 */
    int indexOf(Path entryPath) {
        for (int i = 0; i < entries.size(); i++) {
            if (!entries.get(i).parent && entries.get(i).path.equals(entryPath))
                return i;
        }
        return -1;
    }

    // ---- 선택 표시 ----

    boolean isMarked(int row) {
        return marked.contains(entries.get(row).path) && !entries.get(row).parent;
    }

    void setMarked(int first, int last, boolean on) {
        int end = Math.min(Math.max(first, last), entries.size() - 1);
        for (int row = Math.max(Math.min(first, last), 0); row <= end; row++) {
            Entry entry = entries.get(row);
            if (entry.parent)
                continue;
            if (on)
                marked.add(entry.path);
            else
                marked.remove(entry.path);
        }
    }

    void markAll(boolean on) {
        setMarked(0, entries.size() - 1, on);
    }

    void toggle(int row) {
        setMarked(row, row, !isMarked(row));
    }

    void invertMarks() {
        for (int row = 0; row < entries.size(); row++)
            toggle(row);
    }

    void unmark(Collection<Path> paths) {
        paths.forEach(marked::remove);
    }

    Set<Path> marks() {
        return Set.copyOf(marked);
    }

    void setMarks(Set<Path> paths) {
        marked.clear();
        marked.addAll(paths);
    }

    /** 화면에 보이는 순서 */
    List<Entry> markedEntries() {
        List<Entry> result = new ArrayList<>();
        for (int row = 0; row < entries.size(); row++) {
            if (isMarked(row))
                result.add(entries.get(row));
        }
        return result;
    }

    // ---- 정렬 ----

    void sort(Column column, boolean ascendingOrder) {
        sortColumn = column;
        ascending = ascendingOrder;
        Comparator<Entry> byName = Comparator.comparing(Entry::name, FileList::compareNatural);
        Comparator<Entry> order = switch (column) {
            case NAME -> byName;
            case EXTENSION -> Comparator.comparing(Entry::suffix, FileList::compareNatural).thenComparing(byName);
            case SIZE -> Comparator.comparingLong(Entry::size).thenComparing(byName);
            case MODIFIED -> Comparator.comparingLong(Entry::modified).thenComparing(byName);
            case ATTRIBUTES -> Comparator.comparing(Entry::attributes).thenComparing(byName);
        };
        // 정렬 방향과 관계없이 "..", 폴더, 파일 순서를 지킨다.
        entries.sort(Comparator.comparing((Entry e) -> !e.parent).thenComparing(e -> !e.directory)
                .thenComparing(ascending ? order : order.reversed()));
    }

    /** 대소문자를 구분하지 않고 숫자는 값으로 비교한다(file2 &lt; file10). 같으면 원래 글자로 순서를 정한다. */
    static int compareNatural(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            if (isDigit(a.charAt(i)) && isDigit(b.charAt(j))) {
                int endA = digitsEnd(a, i);
                int endB = digitsEnd(b, j);
                while (i < endA - 1 && a.charAt(i) == '0')
                    i++;
                while (j < endB - 1 && b.charAt(j) == '0')
                    j++;
                int c = Integer.compare(endA - i, endB - j);
                if (c == 0)
                    c = a.substring(i, endA).compareTo(b.substring(j, endB));
                if (c != 0)
                    return c;
                i = endA;
                j = endB;
            } else {
                int c = Character.compare(fold(a.charAt(i++)), fold(b.charAt(j++)));
                if (c != 0)
                    return c;
            }
        }
        int c = Integer.compare(a.length() - i, b.length() - j);
        return c != 0 ? c : a.compareTo(b);
    }

    private static char fold(char c) {
        return Character.toLowerCase(Character.toUpperCase(c));
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static int digitsEnd(String s, int from) {
        int end = from;
        while (end < s.length() && isDigit(s.charAt(end)))
            end++;
        return end;
    }
}
