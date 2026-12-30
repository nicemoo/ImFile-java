package imfile;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/**
 * 휴지통으로 옮기기. java.awt.Desktop.moveToTrash()는 Linux에서 지원되지 않고, Windows에서는
 * 휴지통에 넣을 수 없는 파일을 묻지 않고 완전히 지울 수 있어서 쓰지 않는다.
 */
final class Trash {
    private Trash() {}

    static void move(Path path) throws IOException {
        if (!PathUtil.exists(path))
            throw new NoSuchFileException(path.toString());
        if (PathUtil.WINDOWS)
            moveOnWindows(path);
        else
            moveOnLinux(path);
        if (PathUtil.exists(path))
            throw new IOException("파일이 그대로 남아 있습니다");
    }

    private static void moveOnLinux(Path path) throws IOException {
        Process process = new ProcessBuilder("gio", "trash", "--", path.toString()).redirectErrorStream(true).start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        try {
            if (process.waitFor() != 0)
                throw new IOException(output.isEmpty() ? "gio trash 실패" : output);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private static void moveOnWindows(Path path) throws IOException {
        final int FO_DELETE = 3;
        // NOCONFIRMATION | ALLOWUNDO | NOERRORUI | WANTNUKEWARNING(완전히 지워지게 되면 물어본다)
        final short flags = (short) (0x0010 | 0x0040 | 0x0400 | 0x4000);
        int result;
        boolean aborted;
        try (Arena arena = Arena.ofConfined()) {
            // 64비트 SHFILEOPSTRUCTW: hwnd 0, wFunc 8, pFrom 16, pTo 24, fFlags 32, fAnyOperationsAborted 36
            MemorySegment operation = arena.allocate(56, 8);
            // 목록은 널 문자 두 개로 끝난다.
            MemorySegment from = arena.allocateFrom(path + "\0", StandardCharsets.UTF_16LE);
            operation.set(ValueLayout.JAVA_INT, 8, FO_DELETE);
            operation.set(ValueLayout.ADDRESS, 16, from);
            operation.set(ValueLayout.JAVA_SHORT, 32, flags);
            result = (int) Linker.nativeLinker().downcallHandle(
                    SymbolLookup.libraryLookup("shell32", arena).findOrThrow("SHFileOperationW"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)).invokeExact(operation);
            aborted = operation.get(ValueLayout.JAVA_INT, 36) != 0;
        } catch (Throwable e) {
            throw new IOException("Windows 휴지통 기능을 부를 수 없습니다", e);
        }
        if (aborted)
            throw new IOException("취소했습니다");
        if (result != 0)
            throw new IOException("Windows 오류 코드 0x" + Integer.toHexString(result));
    }
}
