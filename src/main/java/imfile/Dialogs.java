package imfile;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/** 간단한 대화 상자. 닫힐 때까지 돌아오지 않는다. */
final class Dialogs {
    private Dialogs() {}

    static void warn(Shell parent, String title, String message) {
        choose(parent, SWT.ICON_WARNING, title, message, 0, "확인");
    }

    /** 누른 버튼의 번호. 그냥 닫으면 -1. */
    static int choose(Shell parent, int icon, String title, String message, int defaultButton, String... buttons) {
        Shell shell = create(parent, title, 2);
        Label image = new Label(shell, SWT.NONE);
        image.setImage(shell.getDisplay().getSystemImage(icon));
        image.setLayoutData(new GridData(SWT.CENTER, SWT.BEGINNING, false, false));
        Label label = new Label(shell, SWT.WRAP);
        label.setText(escape(message));
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, true);
        data.widthHint = Math.clamp(label.computeSize(SWT.DEFAULT, SWT.DEFAULT).x, 260, 640);
        label.setLayoutData(data);

        int[] result = {-1};
        Composite bar = buttonBar(shell, 2);
        for (int i = 0; i < buttons.length; i++) {
            int index = i;
            Button button = button(bar, buttons[i], () -> {
                result[0] = index;
                shell.dispose();
            });
            if (i == defaultButton) {
                shell.setDefaultButton(button);
                button.setFocus();
            }
        }
        run(shell, parent);
        return result[0];
    }

    /** 취소하면 null */
    static String input(Shell parent, String title, String message, String initial) {
        Shell shell = create(parent, title, 1);
        Label label = new Label(shell, SWT.WRAP);
        label.setText(escape(message));
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        data.widthHint = 460;
        label.setLayoutData(data);
        Text text = new Text(shell, SWT.BORDER | SWT.SINGLE);
        text.setText(initial);
        text.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        String[] result = {null};
        Composite bar = buttonBar(shell, 1);
        shell.setDefaultButton(button(bar, "확인", () -> {
            result[0] = text.getText();
            shell.dispose();
        }));
        button(bar, "취소", shell::dispose);
        text.setFocus();
        text.selectAll();
        run(shell, parent);
        return result[0];
    }

    static Shell create(Shell parent, String title, int columns) {
        Shell shell = new Shell(parent, SWT.DIALOG_TRIM | SWT.APPLICATION_MODAL);
        shell.setText(title);
        GridLayout layout = new GridLayout(columns, false);
        layout.marginWidth = layout.marginHeight = 14;
        layout.horizontalSpacing = layout.verticalSpacing = 12;
        shell.setLayout(layout);
        return shell;
    }

    static Composite buttonBar(Shell shell, int columns) {
        Composite bar = new Composite(shell, SWT.NONE);
        RowLayout layout = new RowLayout();
        layout.spacing = 6;
        layout.pack = false;
        layout.wrap = false;
        layout.marginLeft = layout.marginRight = layout.marginTop = layout.marginBottom = 0;
        bar.setLayout(layout);
        bar.setLayoutData(new GridData(SWT.END, SWT.CENTER, true, false, columns, 1));
        return bar;
    }

    static Button button(Composite bar, String text, Runnable action) {
        Button button = new Button(bar, SWT.PUSH);
        button.setText(text);
        button.addListener(SWT.Selection, event -> action.run());
        return button;
    }

    static void center(Shell shell, Shell parent) {
        var area = parent.getBounds();
        var size = shell.getSize();
        shell.setLocation(area.x + (area.width - size.x) / 2, area.y + (area.height - size.y) / 3);
    }

    private static void run(Shell shell, Shell parent) {
        shell.pack();
        center(shell, parent);
        Display display = shell.getDisplay(); // 여는 동안에도 이벤트를 처리하므로 바로 닫힐 수 있다.
        shell.open();
        while (!shell.isDisposed()) {
            if (!display.readAndDispatch())
                display.sleep();
        }
    }

    /** SWT는 글자의 &를 단축 글자 표시로 해석하므로 파일 이름에는 이것을 쓴다. */
    static String escape(String text) {
        return text.replace("&", "&&");
    }
}
