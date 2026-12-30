package imfile;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.ProgressBar;
import org.eclipse.swt.widgets.Shell;

/** 얼마나 걸릴지 모르는 읽기 작업을 다른 스레드에서 실행하고, 오래 걸리면 취소할 수 있는 창을 띄운다. */
final class BusyDialog {
    private static final int SHOW_DELAY = 200;
    private static boolean active;

    interface Task<T> {
        T run() throws IOException;
    }

    private BusyDialog() {}

    /** 창이 떠 있는 동안에도 예약된 새로 고침 등은 실행되므로, 그런 곳에서 확인하고 미룬다. */
    static boolean isActive() {
        return active;
    }

    /** 취소하면 null */
    static <T> T run(Shell parent, String title, Task<T> task) throws IOException {
        Display display = parent.getDisplay();
        FutureTask<T> future = new FutureTask<>(task::run) {
            @Override
            protected void done() {
                if (!display.isDisposed())
                    display.wake();
            }
        };
        Thread worker = new Thread(future, "archive-reader");
        worker.setDaemon(true); // 취소했을 때 읽기가 곧바로 멈추지 않아도 기다리지 않는다.
        worker.start();
        try {
            try {
                return future.get(SHOW_DELAY, TimeUnit.MILLISECONDS); // 대부분은 창 없이 끝난다.
            } catch (TimeoutException e) {
                wait(parent, title, future);
            }
            return future.get();
        } catch (CancellationException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io)
                throw io;
            throw new IOException(e.getCause());
        }
    }

    private static void wait(Shell parent, String title, FutureTask<?> future) {
        Display display = parent.getDisplay();
        Shell shell = Dialogs.create(parent, title, 1);
        ProgressBar bar = new ProgressBar(shell, SWT.HORIZONTAL | SWT.INDETERMINATE);
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        data.widthHint = 360;
        bar.setLayoutData(data);
        Dialogs.button(Dialogs.buttonBar(shell, 1), "취소", shell::close);
        shell.addListener(SWT.Dispose, event -> future.cancel(true));
        shell.pack();
        Dialogs.center(shell, parent);
        boolean before = active;
        active = true;
        try {
            shell.open();
            while (!future.isDone() && !shell.isDisposed()) {
                if (!display.readAndDispatch())
                    display.sleep();
            }
        } finally {
            active = before;
            if (!shell.isDisposed())
                shell.dispose();
        }
    }
}
