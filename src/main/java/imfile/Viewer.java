package imfile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

/** F3 보기. 글자 파일은 내용을, 그 밖의 파일은 16진수로 보여 준다. */
final class Viewer {
    private static final int MAX_TEXT = 4 * 1024 * 1024;
    private static final int MAX_HEX = 64 * 1024;

    private Viewer() {}

    static void open(Shell parent, Path path) {
        byte[] data;
        long size;
        // FIFO나 장치 파일은 열면 멈출 수 있으므로 일반 파일만 연다.
        if (!Files.isRegularFile(path)) {
            Dialogs.warn(parent, "보기", "파일을 읽을 수 없습니다.\n" + path);
            return;
        }
        try (InputStream in = Files.newInputStream(path)) {
            data = in.readNBytes(MAX_TEXT);
            size = Files.size(path);
        } catch (IOException e) {
            Dialogs.warn(parent, "보기", "파일을 읽을 수 없습니다.\n" + path + "\n" + FileOperation.message(e));
            return;
        }
        show(parent, PathUtil.displayName(path), data, size);
    }

    /** 압축파일 안의 파일. 디스크에 풀지 않고 읽는다. */
    static void open(Shell parent, Archive archive, Path path) {
        Archive.Item item = archive.item(path);
        if (item == null || item.kind() != Archive.Kind.FILE) {
            Dialogs.warn(parent, "보기", "링크나 특수 파일은 볼 수 없습니다.\n" + path);
            return;
        }
        byte[] data;
        try {
            data = BusyDialog.run(parent, "압축파일 읽는 중", () -> archive.head(item, MAX_TEXT));
        } catch (IOException e) {
            Dialogs.warn(parent, "보기", "파일을 읽을 수 없습니다.\n" + path + "\n" + FileOperation.message(e));
            return;
        }
        if (data != null)
            show(parent, item.name(), data, item.size());
    }

    private static void show(Shell parent, String name, byte[] data, long size) {
        boolean binary = isBinary(data);
        if (binary && data.length > MAX_HEX)
            data = Arrays.copyOf(data, MAX_HEX);

        Shell shell = new Shell(parent, SWT.SHELL_TRIM);
        shell.setText(name + " - 보기");
        GridLayout layout = new GridLayout();
        layout.marginWidth = layout.marginHeight = 0;
        shell.setLayout(layout);
        if (size > data.length) {
            Label note = new Label(shell, SWT.NONE);
            note.setText(" 파일이 커서 앞부분 " + data.length / 1024 + " KB만 표시합니다.");
        }
        StyledText text = new StyledText(shell, SWT.MULTI | SWT.READ_ONLY | SWT.H_SCROLL | SWT.V_SCROLL);
        Font font = new Font(shell.getDisplay(), PathUtil.WINDOWS ? "Consolas" : "Monospace", 10, SWT.NORMAL);
        text.setFont(font);
        text.setMargins(6, 6, 6, 6);
        text.setText(binary ? hexDump(data) : decode(data));
        text.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        text.addListener(SWT.KeyDown, event -> {
            if (event.keyCode == SWT.ESC || event.keyCode == SWT.F3)
                shell.close();
        });
        shell.addDisposeListener(event -> font.dispose());
        shell.setSize(900, 650);
        shell.open();
        text.setFocus();
    }

    static boolean isBinary(byte[] data) {
        for (int i = 0; i < Math.min(data.length, 8192); i++) {
            if (data[i] == 0)
                return true;
        }
        return false;
    }

    /** UTF-8이 아니면 예전 Windows 한글 파일(CP949)로 본다. */
    static String decode(byte[] data) {
        String text = tryDecode(data, StandardCharsets.UTF_8);
        if (text == null && Charset.isSupported("MS949"))
            text = tryDecode(data, Charset.forName("MS949"));
        if (text == null)
            text = new String(data, StandardCharsets.UTF_8);
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    private static String tryDecode(byte[] data, Charset charset) {
        CharsetDecoder decoder = charset.newDecoder(); // 잘못된 글자가 있으면 알려 준다.
        CharBuffer out = CharBuffer.allocate((int) (data.length * (double) decoder.maxCharsPerByte()) + 1);
        // 큰 파일은 글자 중간에서 잘렸을 수 있으므로 끝에 남은 바이트는 오류로 보지 않는다.
        if (decoder.decode(ByteBuffer.wrap(data), out, false).isError())
            return null;
        return out.flip().toString();
    }

    static String hexDump(byte[] data) {
        StringBuilder out = new StringBuilder(data.length * 5);
        for (int offset = 0; offset < data.length; offset += 16) {
            StringBuilder hex = new StringBuilder();
            StringBuilder ascii = new StringBuilder();
            for (int i = offset; i < Math.min(offset + 16, data.length); i++) {
                hex.append("%02x ".formatted(data[i]));
                ascii.append(data[i] >= 32 && data[i] < 127 ? (char) data[i] : '.');
            }
            out.append("%08x  %-48s %s\n".formatted(offset, hex, ascii));
        }
        return out.toString();
    }
}
