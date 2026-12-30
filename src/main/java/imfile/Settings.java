package imfile;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 실행 파일과 같은 폴더의 imfile.ini. 사람이 직접 고치는 파일이므로 주석, 순서, 모르는 항목을
 * 그대로 둔다. 구역과 항목 이름은 대소문자를 구분하지 않는다.
 */
final class Settings {
    static final String EDITOR = "Editor";
    static final String WINDOW = "Window";
    static final String LEFT_TABS = "LeftTabs";
    static final String RIGHT_TABS = "RightTabs";
    static final String COLORS = "Colors";

    private static final String DEFAULTS = """
            ; ImFile 설정. [Editor]와 [Colors]는 직접 고치고 ImFile을 다시 실행하면 적용됩니다.
            ; [Window], [LeftTabs], [RightTabs]는 ImFile을 끝낼 때 저장됩니다.

            [Editor]
            ; F4로 여는 편집기. 비워 두면 설치된 편집기를 찾습니다.
            program=

            [Colors]
            ; 확장자=#RRGGBB. 확장자 여러 개는 쉼표로 구분합니다.
            zip,7z,rar,tar,gz,bz2,xz,zst=#8E44AD
            jpg,jpeg,png,gif,bmp,webp,svg,ico=#1E6B2D
            mp3,wav,flac,ogg,m4a,mp4,mkv,avi,mov,webm=#00838F
            exe,msi,bat,cmd,ps1,sh,jar,appimage,deb=#2E8B3D
            """;

    private final Path file;
    private final List<String> lines = new ArrayList<>();
    /** 저장할 때 파일에 반영할 변경. 그 사이에 사람이 고친 다른 항목을 지키려고 따로 모아 둔다. */
    private final List<Runnable> changes = new ArrayList<>();

    Settings(Path file) {
        this.file = file;
        try {
            read();
        } catch (IOException e) {
            System.err.println("설정을 읽을 수 없습니다: " + e);
            useDefaults();
        }
    }

    /** 실행 파일(배포용 실행 파일 또는 JAR)이 있는 폴더의 imfile.ini */
    static Path defaultFile() {
        String launcher = System.getProperty("jpackage.app-path"); // jpackage로 만든 실행 파일이 알려 준다.
        try {
            Path program = launcher != null ? Path.of(launcher)
                    : Path.of(Settings.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return program.toAbsolutePath().resolveSibling("imfile.ini");
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    Path file() {
        return file;
    }

    private void read() throws IOException {
        if (!Files.exists(file)) {
            useDefaults();
            return;
        }
        // 예전 메모장 등에서 CP949로 저장한 파일도 읽는다. 저장은 늘 UTF-8로 한다.
        List<String> loaded = Viewer.decode(Files.readAllBytes(file)).lines().toList();
        lines.clear();
        lines.addAll(loaded);
    }

    private void useDefaults() {
        lines.clear();
        lines.addAll(DEFAULTS.lines().toList());
    }

    /** 파일이 없으면 기본 설정으로 만든다. 만들 수 없어도 기본값으로 동작한다. */
    void createIfMissing() {
        if (!Files.exists(file))
            save();
    }

    /** 저장하지 못하면 false이고 파일은 이전 그대로 남는다. */
    boolean save() {
        try {
            read(); // 실행 중에 편집기로 고친 내용을 덮어쓰지 않는다.
            changes.forEach(Runnable::run);
            Files.createDirectories(file.getParent());
            // 저장하다 실패해도 이전 설정이 남도록 다른 이름으로 쓴 뒤 바꾼다.
            Path temporary = file.resolveSibling(file.getFileName() + ".new");
            Files.writeString(temporary, String.join(System.lineSeparator(), lines) + System.lineSeparator(),
                    StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            changes.clear();
            return true;
        } catch (IOException e) {
            System.err.println("설정을 저장할 수 없습니다: " + e);
            return false;
        }
    }

    // ---- 읽기 ----

    /** 한 구역의 모든 항목. 이름은 소문자로 바꾼다. */
    Map<String, String> section(String section) {
        Map<String, String> result = new LinkedHashMap<>();
        boolean inside = false;
        for (String line : lines) {
            if (isHeader(line))
                inside = isHeader(line, section);
            else if (inside && key(line) != null)
                result.put(key(line), unquote(line.substring(line.indexOf('=') + 1).strip()));
        }
        return result;
    }

    String get(String section, String key, String fallback) {
        return section(section).getOrDefault(key.toLowerCase(Locale.ROOT), fallback);
    }

    int getInt(String section, String key, int fallback) {
        try {
            return Integer.parseInt(get(section, key, ""));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    boolean getBoolean(String section, String key) {
        return Boolean.parseBoolean(get(section, key, "false"));
    }

    /** tab1, tab2, ... 순서의 폴더 */
    List<String> getTabs(String section) {
        Map<String, String> values = section(section);
        List<String> result = new ArrayList<>();
        for (int i = 1; values.containsKey("tab" + i); i++)
            result.add(values.get("tab" + i));
        return result;
    }

    /** 확장자(소문자)별 색 0xRRGGBB. 잘못 적은 줄은 건너뛴다. */
    Map<String, Integer> colors() {
        Map<String, Integer> result = new LinkedHashMap<>();
        section(COLORS).forEach((extensions, value) -> {
            if (!value.matches("#?[0-9A-Fa-f]{6}")) {
                System.err.println("imfile.ini의 색을 읽을 수 없습니다: " + extensions + "=" + value);
                return;
            }
            for (String extension : extensions.split(","))
                result.put(extension.strip().replaceFirst("^\\*?\\.", ""), Integer.parseInt(value.replace("#", ""), 16));
        });
        return result;
    }

    // ---- 쓰기. save()할 때 파일에 반영된다. ----

    void set(String section, String key, Object value) {
        changes.add(() -> put(section, key, String.valueOf(value)));
    }

    void setTabs(String section, List<String> paths, int active) {
        changes.add(() -> {
            removeKeys(section, key -> key.matches("tab\\d+"));
            put(section, "active", String.valueOf(active + 1));
            int number = 1;
            for (String path : paths) {
                if (path.lines().count() == 1) // 이름에 줄바꿈이 든 폴더는 ini에 적을 수 없다.
                    put(section, "tab" + number++, path);
            }
        });
    }

    private void put(String section, String key, String value) {
        String line = key + "=" + quote(value);
        int end = -1; // 구역의 마지막 내용 다음 줄
        boolean inside = false;
        for (int i = 0; i < lines.size(); i++) {
            if (isHeader(lines.get(i))) {
                inside = isHeader(lines.get(i), section);
                if (inside)
                    end = i + 1;
            } else if (inside && key.equalsIgnoreCase(key(lines.get(i)))) {
                lines.set(i, line);
                return;
            } else if (inside && !lines.get(i).isBlank()) {
                end = i + 1;
            }
        }
        if (end < 0) {
            if (!lines.isEmpty() && !lines.getLast().isBlank())
                lines.add("");
            lines.add("[" + section + "]");
            end = lines.size();
        }
        lines.add(end, line);
    }

    private void removeKeys(String section, Predicate<String> matches) {
        boolean inside = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (isHeader(line))
                inside = isHeader(line, section);
            else if (inside && key(line) != null && matches.test(key(line)))
                lines.remove(i--);
        }
    }

    // ---- 한 줄 해석 ----

    private static boolean isHeader(String line) {
        return line.strip().startsWith("[") && line.strip().endsWith("]");
    }

    private static boolean isHeader(String line, String section) {
        return line.strip().equalsIgnoreCase("[" + section + "]");
    }

    /** 소문자로 바꾼 항목 이름. 주석이나 빈 줄이면 null. */
    private static String key(String line) {
        String text = line.strip();
        int equals = text.indexOf('=');
        return equals <= 0 || text.startsWith(";") || text.startsWith("#") ? null
                : text.substring(0, equals).strip().toLowerCase(Locale.ROOT);
    }

    /** 앞뒤 공백이 있는 값은 따옴표로 감싼다. */
    private static String quote(String value) {
        return value.equals(value.strip()) && !value.startsWith("\"") ? value : "\"" + value + "\"";
    }

    private static String unquote(String value) {
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1) : value;
    }
}
