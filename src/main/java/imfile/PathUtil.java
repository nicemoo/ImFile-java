package imfile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.regex.Pattern;

/** 운영체제마다 다른 경로 규칙을 모아 둔 곳 */
final class PathUtil {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    private static final Pattern FORBIDDEN = Pattern.compile("[\\x01-\\x1f<>:\"\\\\|?*]");
    private static final Pattern RESERVED =
            Pattern.compile("^(con|prn|aux|nul|com[1-9]|lpt[1-9])\\s*(\\.|$)", Pattern.CASE_INSENSITIVE);

    private PathUtil() {}

    static boolean isValidName(String name) {
        return isValidName(name, WINDOWS);
    }

    /** 파일/폴더 이름 하나로 쓸 수 있는지. 규칙을 어느 OS에서나 시험할 수 있게 인자로 받는다. */
    static boolean isValidName(String name, boolean windowsRules) {
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0 || name.indexOf('\0') >= 0)
            return false;
        if (!windowsRules)
            return true;
        // 끝의 점과 공백은 Windows가 말없이 잘라 내서 다른 이름이 된다.
        return !FORBIDDEN.matcher(name).find() && !RESERVED.matcher(name).find()
                && !name.endsWith(".") && !name.endsWith(" ");
    }

    /** 압축파일에 든 이름을 이 운영체제에서 쓸 수 있게 고친다. 이름 하나이며 "."과 ".."은 아니어야 한다. */
    static String validName(String name) {
        return validName(name, WINDOWS);
    }

    static String validName(String name, boolean windowsRules) {
        String valid = name.replace('\0', '_');
        if (windowsRules) {
            valid = FORBIDDEN.matcher(valid).replaceAll("_").replaceAll("[. ]$", "_");
            if (RESERVED.matcher(valid).find())
                valid = "_" + valid;
        }
        return valid;
    }

    /** "~"와 상대 경로를 처리한 절대 경로. 경로로 쓸 수 없는 글자가 있으면 null. */
    static Path resolve(String text, Path base) {
        try {
            if (text.equals("~") || text.startsWith("~/") || WINDOWS && text.startsWith("~\\"))
                return home().resolve(text.substring(Math.min(2, text.length()))).normalize();
            // "D:"는 그 드라이브의 현재 폴더라는 뜻이라서 최상위 폴더로 바꾼다.
            if (WINDOWS && text.matches("[A-Za-z]:"))
                text += "\\";
            return base.resolve(text).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    static boolean endsWithSeparator(String text) {
        return text.endsWith("/") || WINDOWS && text.endsWith("\\");
    }

    static Path home() {
        return Path.of(System.getProperty("user.home"));
    }

    /** 화면에 보일 이름. 최상위 폴더는 이름이 없으므로 경로 전체를 쓴다. */
    static String displayName(Path path) {
        return path.getFileName() == null ? path.toString() : path.getFileName().toString();
    }

    /** 폴더를 열어 목록을 볼 수 있는지. 권한 값만으로는 알 수 없어서 실제로 열어 본다. */
    static boolean canOpenDirectory(Path path) {
        if (path == null || !Files.isDirectory(path) || !WINDOWS && !Files.isExecutable(path))
            return false;
        try {
            Files.newDirectoryStream(path).close();
            return true;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    /** 링크를 따라가지 않으므로 끊어진 심볼릭 링크도 "있음"으로 본다. */
    static boolean exists(Path path) {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
    }
}
