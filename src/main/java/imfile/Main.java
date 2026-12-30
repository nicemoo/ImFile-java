package imfile;

import org.eclipse.swt.widgets.Display;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        Display.setAppName("ImFile");
        Display display = new Display();
        display.setRuntimeExceptionHandler(e -> {
            // 한 번의 오류로 창이 닫히지 않게 한다.
            e.printStackTrace();
        });
        Settings settings = new Settings(Settings.defaultFile());
        settings.createIfMissing();
        MainWindow window = new MainWindow(display, settings);
        window.open();
        while (!window.shell().isDisposed()) {
            if (!display.readAndDispatch())
                display.sleep();
        }
        display.dispose();
    }
}
