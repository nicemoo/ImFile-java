package imfile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.ProgressBar;
import org.eclipse.swt.widgets.Shell;

/** 파일 작업을 작업 스레드에서 실행하면서 진행률, 취소, 덮어쓰기 확인, 오류를 처리한다. */
final class ProgressDialog {
    private static final int SHOW_DELAY = 200; // 금방 끝나는 작업은 창을 띄우지 않는다.
    private static final int BAR_MAXIMUM = 1000; // 바이트 수는 int 범위를 넘을 수 있다.

    private final Shell parent;
    private final FileOperation operation;
    private final Shell shell;
    private final Label label;
    private final ProgressBar bar;
    private final Button cancel;
    private boolean finished;

    ProgressDialog(Shell parent, FileOperation operation) {
        this.parent = parent;
        this.operation = operation;
        shell = Dialogs.create(parent, switch (operation.type()) {
            case EXTRACT -> "압축 푸는 중";
            case COPY -> "복사 중";
            case MOVE -> "이동 중";
            case TRASH -> "휴지통으로 이동 중";
            case DELETE -> "삭제 중";
        }, 1);
        label = new Label(shell, SWT.NONE);
        label.setText("준비 중...");
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        data.widthHint = 520;
        label.setLayoutData(data);
        bar = new ProgressBar(shell, SWT.HORIZONTAL);
        bar.setMaximum(BAR_MAXIMUM);
        bar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        cancel = Dialogs.button(Dialogs.buttonBar(shell, 1), "취소", this::cancel);
        // 창을 닫아도 취소만 요청하고, 작업이 실제로 멈춘 뒤에 닫는다.
        shell.addListener(SWT.Close, event -> {
            event.doit = false;
            cancel();
        });
        shell.pack();
        Dialogs.center(shell, parent);
    }

    /** 작업이 끝날 때까지 돌아오지 않는다. 취소하지 않고 끝까지 갔으면 true. */
    boolean run() {
        Display display = shell.getDisplay();
        operation.setProgressListener((current, done, total) -> display.asyncExec(() -> show(current, done, total)));
        operation.setConflictHandler((source, destination) -> {
            FileOperation.Decision[] decision = {FileOperation.Decision.CANCEL};
            display.syncExec(() -> decision[0] = askOverwrite(source, destination));
            return decision[0];
        });
        Throwable[] crash = {null};
        Thread worker = new Thread(() -> {
            try {
                operation.run();
            } catch (Throwable e) {
                crash[0] = e;
            } finally {
                display.asyncExec(() -> finished = true);
            }
        }, "file-operation");
        worker.start();
        display.timerExec(SHOW_DELAY, () -> {
            if (!finished && !shell.isDisposed() && !shell.isVisible())
                shell.open();
        });
        while (!finished) {
            if (!display.readAndDispatch())
                display.sleep();
        }
        shell.dispose();

        if (crash[0] != null) {
            crash[0].printStackTrace();
            Dialogs.warn(parent, "파일 작업", "작업이 중간에 멈췄습니다.\n\n" + crash[0]);
            return false;
        }
        List<String> errors = operation.errors();
        if (!errors.isEmpty()) {
            String more = errors.size() > 10 ? "\n... 외 " + (errors.size() - 10) + "개" : "";
            Dialogs.warn(parent, "파일 작업", errors.size() + "개 항목을 처리하지 못했습니다.\n\n"
                    + String.join("\n", errors.subList(0, Math.min(errors.size(), 10))) + more);
        }
        return !operation.isCanceled();
    }

    private void cancel() {
        operation.cancel();
        cancel.setEnabled(false);
        label.setText("취소하는 중...");
    }

    private void show(Path current, long done, long total) {
        if (shell.isDisposed() || operation.isCanceled())
            return;
        String text = current.toString();
        if (text.length() > 70)
            text = text.substring(0, 33) + "..." + text.substring(text.length() - 34);
        label.setText(Dialogs.escape(text));
        if (total > 0)
            bar.setSelection((int) (BAR_MAXIMUM * ((double) done / total)));
    }

    private FileOperation.Decision askOverwrite(Path source, Path destination) {
        if (operation.isCanceled())
            return FileOperation.Decision.CANCEL;
        // 묻는 동안 진행률 창이 뒤늦게 떠서 질문을 가리고 막지 않도록 먼저 띄운다.
        if (!shell.isVisible())
            shell.open();
        int answer = Dialogs.choose(shell, SWT.ICON_QUESTION, "덮어쓰기 확인",
                "대상 파일이 이미 있습니다. 덮어쓸까요?\n\n대상: " + describe(destination)
                        + "\n\n원본: " + describeSource(source),
                2, "덮어쓰기", "모두 덮어쓰기", "건너뛰기", "모두 건너뛰기", "취소");
        return switch (answer) {
            case 0 -> FileOperation.Decision.OVERWRITE;
            case 1 -> FileOperation.Decision.OVERWRITE_ALL;
            case 2 -> FileOperation.Decision.SKIP;
            case 3 -> FileOperation.Decision.SKIP_ALL;
            default -> FileOperation.Decision.CANCEL;
        };
    }

    private String describeSource(Path source) {
        Archive.Item item = operation.archive() == null ? null : operation.archive().item(source);
        return item == null ? describe(source) : describe(source, item.size(), item.modified());
    }

    private static String describe(Path path) {
        try {
            return describe(path, Files.size(path), Files.getLastModifiedTime(path).toMillis());
        } catch (java.io.IOException e) { // 끊어진 링크
            return path.toString();
        }
    }

    private static String describe(Path path, long size, long modified) {
        return "%s\n    %,d 바이트, %s".formatted(path, size, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .format(Instant.ofEpochMilli(modified).atZone(ZoneId.systemDefault())));
    }
}
