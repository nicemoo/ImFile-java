package imfile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@Tag("ui")
class MainWindowTest {
    private static Display display;

    @TempDir
    Path root;

    private Path left;
    private Path right;
    private Path settings;
    private MainWindow window;
    private final List<String> dialogs = new ArrayList<>();

    @BeforeEach
    void open() throws IOException {
        if (display == null)
            display = new Display();
        left = Files.createDirectory(root.resolve("left"));
        right = Files.createDirectory(root.resolve("right"));
        settings = root.resolve("config/imfile.ini");
        for (String name : List.of("a.txt", "b.txt", "c.txt"))
            Files.writeString(left.resolve(name), name);
        Files.createDirectory(left.resolve("dir"));
        window = new MainWindow(display, new Settings(settings));
        window.open();
        window.leftTabs().current().setPath(left);
        window.rightTabs().current().setPath(right);
        pump();
    }

    @AfterEach
    void close() {
        for (Shell shell : display.getShells())
            shell.dispose();
        pump();
    }

    private static void pump() {
        while (display.readAndDispatch()) {
            // 밀린 이벤트를 모두 처리한다.
        }
    }

    private static void waitFor(BooleanSupplier condition) {
        long end = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end) {
            if (!display.readAndDispatch())
                Thread.onSpinWait();
        }
        assertTrue(condition.getAsBoolean());
    }

    private static void press(Control control, int key) {
        Event event = new Event();
        event.keyCode = key & SWT.KEY_MASK;
        event.stateMask = key & SWT.MODIFIER_MASK;
        event.character = (key & SWT.KEYCODE_BIT) == 0 ? (char) event.keyCode : 0;
        control.notifyListeners(SWT.KeyDown, event);
        pump();
    }

    private void press(int key) {
        press(window.activePanel().view().table(), key);
    }

    private void cursorTo(Path path) {
        FilePanel panel = window.activePanel();
        int row = panel.list().indexOf(path);
        assertTrue(row >= 0, path.toString());
        panel.view().setCurrentRow(row);
    }

    private List<String> marked() {
        return window.activePanel().list().markedEntries().stream().map(FileList.Entry::name).toList();
    }

    /** 앞으로 뜨는 대화 상자를 차례로 처리한다. */
    @SafeVarargs
    private void answer(Consumer<Shell>... answers) {
        int[] next = {0};
        display.timerExec(20, new Runnable() {
            @Override
            public void run() {
                for (Shell shell : display.getShells()) {
                    if (shell != window.shell() && shell.isVisible() && !shell.getText().endsWith(" 중")) {
                        dialogs.add(shell.getText());
                        answers[next[0]++].accept(shell);
                        break;
                    }
                }
                if (next[0] < answers.length && !window.shell().isDisposed())
                    display.timerExec(20, this);
            }
        });
    }

    private static <T extends Control> T find(Composite parent, Class<T> type, String text) {
        for (Control child : parent.getChildren()) {
            String own = child instanceof Button b ? b.getText() : child instanceof Label l ? l.getText() : null;
            if (type.isInstance(child) && (text == null || text.equals(own)))
                return type.cast(child);
            if (child instanceof Composite composite && find(composite, type, text) instanceof T found)
                return found;
        }
        return null;
    }

    private static Consumer<Shell> click(String button) {
        return shell -> find(shell, Button.class, button).notifyListeners(SWT.Selection, new Event());
    }

    private static Consumer<Shell> type(String text) {
        return shell -> {
            find(shell, Text.class, null).setText(text);
            shell.getDefaultButton().notifyListeners(SWT.Selection, new Event());
        };
    }

    @Test
    void marksWithTheKeyboard() {
        cursorTo(left.resolve("a.txt"));
        press(SWT.INSERT);
        press(SWT.SHIFT | SWT.ARROW_DOWN);
        assertEquals(List.of("a.txt", "b.txt"), marked());
        assertEquals("c.txt", window.activePanel().currentEntry().name());
        press(' ');
        assertEquals(3, marked().size());
        press(SWT.ESC);
        assertEquals(List.of(), marked());
        press(SWT.CTRL | 'a');
        assertEquals(4, marked().size());
        press(SWT.CTRL | 'i');
        assertEquals(List.of(), marked());
    }

    @Test
    void navigatesFolders() {
        cursorTo(left.resolve("dir"));
        press(SWT.CR);
        // SWT는 Enter를 KeyDown으로 알린 뒤 DefaultSelection도 보낸다. 두 번 열면 되돌아 나온다.
        window.activePanel().view().table().notifyListeners(SWT.DefaultSelection, new Event());
        pump();
        assertEquals(left.resolve("dir"), window.activePanel().path());
        press(SWT.BS);
        assertEquals(left, window.activePanel().path());
        assertEquals("dir", window.activePanel().currentEntry().name()); // 나온 폴더에 커서
        press('b');
        assertEquals("b.txt", window.activePanel().currentEntry().name());
    }

    @Test
    void switchesSidesWithTab() {
        FilePanel first = window.activePanel();
        press(SWT.TAB);
        assertEquals(window.rightTabs().current(), window.activePanel());
        press(SWT.TAB);
        assertEquals(first, window.activePanel());
    }

    @Test
    void managesTabs() {
        TabbedPanel tabs = window.leftTabs();
        cursorTo(left.resolve("dir"));
        press(SWT.CTRL | SWT.ARROW_UP);
        assertEquals(List.of(left.toString(), left.resolve("dir").toString()), tabs.paths());
        assertEquals(1, tabs.currentIndex());
        assertEquals(tabs.current(), window.activePanel());
        press(SWT.CTRL | SWT.TAB);
        assertEquals(0, tabs.currentIndex());
        tabs.moveTab(0, 1);
        assertEquals(List.of(left.resolve("dir").toString(), left.toString()), tabs.paths());
        assertEquals(left, tabs.current().path());
        press(SWT.CTRL | 'w');
        press(SWT.CTRL | 'w'); // 마지막 탭은 남는다.
        assertEquals(List.of(left.resolve("dir").toString()), tabs.paths());
        assertEquals(tabs.current(), window.activePanel());
    }

    @Test
    void copiesAndMovesThroughTheDialog() throws IOException {
        cursorTo(left.resolve("a.txt"));
        press(SWT.INSERT);
        press(SWT.INSERT);
        answer(type(right.toString()));
        press(SWT.F5);
        assertEquals("a.txt", Files.readString(right.resolve("a.txt")));
        assertTrue(Files.exists(right.resolve("b.txt")));
        assertEquals(List.of(), marked());
        cursorTo(left.resolve("c.txt"));
        answer(type(right.resolve("새 이름.txt").toString()));
        press(SWT.F6);
        assertFalse(Files.exists(left.resolve("c.txt")));
        assertEquals("c.txt", Files.readString(right.resolve("새 이름.txt")));
        assertTrue(window.rightTabs().current().list().indexOf(right.resolve("새 이름.txt")) > 0);
    }

    @Test
    void asksBeforeOverwriting() throws IOException {
        Files.writeString(right.resolve("a.txt"), "old");
        List<Path> sources = List.of(left.resolve("a.txt"));
        answer(shell -> {
            // 진행률 창이 질문보다 늦게 떠서 막는 일이 없어야 한다.
            assertEquals("이동 중", shell.getParent().getShell().getText());
            assertTrue(shell.getParent().isVisible());
            click("건너뛰기").accept(shell);
        });
        window.dropped(sources, right, false);
        assertEquals("old", Files.readString(right.resolve("a.txt")));
        assertTrue(Files.exists(left.resolve("a.txt")));
        answer(click("덮어쓰기"));
        window.dropped(sources, right, false);
        assertEquals("a.txt", Files.readString(right.resolve("a.txt")));
        assertFalse(Files.exists(left.resolve("a.txt")));
        assertEquals(List.of("덮어쓰기 확인", "덮어쓰기 확인"), dialogs);
    }

    @Test
    void permanentDeletionDefaultsToCancel() {
        cursorTo(left.resolve("a.txt"));
        answer(shell -> shell.getDefaultButton().notifyListeners(SWT.Selection, new Event()));
        press(SWT.SHIFT | SWT.DEL);
        assertTrue(Files.exists(left.resolve("a.txt")));
        answer(click("삭제"));
        press(SWT.SHIFT | SWT.DEL);
        assertFalse(Files.exists(left.resolve("a.txt")));
        assertEquals("b.txt", window.activePanel().currentEntry().name());
    }

    @Test
    void renamesAndCreatesFolders() throws IOException {
        cursorTo(left.resolve("a.txt"));
        answer(type("b.txt"), click("확인"));
        press(SWT.F2);
        assertEquals("b.txt", Files.readString(left.resolve("b.txt"))); // 덮어쓰지 않는다.
        answer(type("x/y"), click("확인"));
        press(SWT.F2);
        assertTrue(Files.exists(left.resolve("a.txt")));
        answer(type("z & 가.txt"));
        press(SWT.F2);
        assertEquals("z & 가.txt", window.activePanel().currentEntry().name());
        answer(type("new/inner"));
        press(SWT.F7);
        assertTrue(Files.isDirectory(left.resolve("new/inner")));
        assertEquals("new", window.activePanel().currentEntry().name());
        assertEquals(5, dialogs.size() - 1);
    }

    @Test
    void editingKeysInThePathFieldDoNotTouchFiles() {
        cursorTo(left.resolve("a.txt"));
        Text path = find(window.activePanel(), Text.class, null);
        press(path, SWT.DEL);
        press(path, SWT.SHIFT | SWT.DEL);
        press(path, SWT.CTRL | 'a');
        press(path, ' ');
        assertEquals(List.of(), marked());
        assertTrue(Files.exists(left.resolve("a.txt")));
        assertEquals(1, java.util.Arrays.stream(display.getShells()).filter(Shell::isVisible).count());
    }

    @Test
    void movesFolderShownInOtherTabs() {
        window.leftTabs().openTab(left.resolve("dir"));
        window.leftTabs().stepTab(-1);
        window.dropped(List.of(left.resolve("dir")), right, false);
        assertTrue(Files.isDirectory(right.resolve("dir")));
        window.leftTabs().stepTab(1); // 사라진 폴더의 탭은 상위 폴더를 보여 준다.
        assertEquals(left, window.leftTabs().current().path());
    }

    @Test
    void followsOutsideChanges() throws IOException {
        Path added = Files.writeString(left.resolve("added"), "");
        waitFor(() -> window.leftTabs().current().list().indexOf(added) > 0);
        window.rightTabs().current().setPath(left.resolve("dir"));
        Files.delete(left.resolve("dir"));
        if (PathUtil.WINDOWS) // 감시 중인 폴더가 지워진 것은 알려 주지 않으므로 창이 활성화될 때 확인한다.
            window.rightTabs().current().leaveIfGone();
        waitFor(() -> window.rightTabs().current().path().equals(left));
    }

    @Test
    void restoresSession() {
        window.leftTabs().openTab(left.resolve("dir"));
        window.shell().close();
        pump();
        window = new MainWindow(display, new Settings(settings));
        assertEquals(List.of(left.toString(), left.resolve("dir").toString()), window.leftTabs().paths());
        assertEquals(1, window.leftTabs().currentIndex());
        assertEquals(List.of(right.toString()), window.rightTabs().paths());
    }

    private void mouse(Path path, int... types) {
        Table table = window.activePanel().view().table();
        Rectangle bounds = table.getItem(window.activePanel().list().indexOf(path)).getBounds();
        for (int type : types) {
            Event event = new Event();
            event.button = 1;
            event.stateMask = SWT.SHIFT;
            event.x = bounds.x + 5;
            event.y = bounds.y + bounds.height / 2;
            table.notifyListeners(type, event);
        }
    }

    @Test
    void shiftClickMarksARange() {
        cursorTo(left.resolve("a.txt"));
        mouse(left.resolve("c.txt"), SWT.MouseDown, SWT.MouseUp);
        assertEquals(List.of("a.txt", "b.txt", "c.txt"), marked());
    }

    /** 버튼을 떼기 전에 MouseUp이 먼저 오는 환경이 있다. GTK는 가짜 이벤트로 드래그를 시작할 수 없다. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void shiftDragDoesNotMarkARange() {
        cursorTo(left.resolve("a.txt"));
        mouse(left.resolve("c.txt"), SWT.MouseDown, SWT.MouseUp, SWT.DragDetect);
        assertEquals(List.of(), marked());
    }

    @Test
    void viewsFiles() {
        cursorTo(left.resolve("a.txt"));
        press(SWT.F3);
        Shell viewer = java.util.Arrays.stream(display.getShells())
                .filter(shell -> shell.getText().equals("a.txt - 보기")).findFirst().orElseThrow();
        StyledText text = find(viewer, StyledText.class, null);
        assertEquals("a.txt", text.getText());
        press(text, SWT.ESC);
        assertTrue(viewer.isDisposed());
    }

    @Test
    void colorsFilesByExtension() throws IOException {
        window.shell().close();
        pump();
        Files.writeString(settings, Files.readString(settings) + "\n[Colors]\ntxt=#123456\n");
        window = new MainWindow(display, new Settings(settings));
        Table table = window.leftTabs().current().view().table();
        FileList list = window.leftTabs().current().list();
        assertEquals(new RGB(0x12, 0x34, 0x56), table.getItem(list.indexOf(left.resolve("a.txt"))).getForeground().getRGB());
        assertEquals(table.getForeground(), table.getItem(list.indexOf(left.resolve("dir"))).getForeground());
    }

    @Test
    void listsPlaces() {
        List<FilePanel.Place> places = FilePanel.places();
        assertEquals(PathUtil.home(), places.getFirst().path());
        assertTrue(places.stream().anyMatch(place -> place.path().getParent() == null)); // 최상위 폴더
    }

    /** a.zip: 문서/안쪽.txt, 문서/b.txt, c.txt */
    private Path createZip() throws IOException {
        Path file = left.resolve("a.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (String name : List.of("문서/안쪽.txt", "문서/b.txt", "c.txt")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(("zip:" + name).getBytes(StandardCharsets.UTF_8));
            }
        }
        window.activePanel().refresh();
        return file;
    }

    @Test
    void browsesArchivesLikeFolders() throws IOException {
        Path zip = createZip();
        cursorTo(zip);
        press(SWT.CR);
        assertEquals(zip, window.activePanel().path());
        assertEquals(3, window.activePanel().list().size());
        assertEquals(List.of(left.toString()), window.leftTabs().paths()); // 탭에는 실제 폴더를 저장한다.
        cursorTo(zip.resolve("문서"));
        press(SWT.CR);
        assertEquals(zip.resolve("문서"), window.activePanel().path());
        press(SWT.BS);
        assertEquals("문서", window.activePanel().currentEntry().name());
        press(SWT.BS); // 첫 화면에서는 밖으로 나온다.
        assertEquals(left, window.activePanel().path());
        assertEquals("a.zip", window.activePanel().currentEntry().name());

        press(SWT.CR);
        cursorTo(zip.resolve("문서"));
        press(SWT.CR);
        press(SWT.CTRL | 'a');
        press(SWT.ESC); // 선택 표시가 있으면 먼저 푼다.
        assertEquals(zip.resolve("문서"), window.activePanel().path());
        assertEquals(List.of(), marked());
        press(SWT.ESC); // 안쪽 폴더에서도 한 번에 빠져나온다.
        assertEquals(left, window.activePanel().path());
        assertEquals("a.zip", window.activePanel().currentEntry().name());
        press(SWT.ESC);
        assertEquals(left, window.activePanel().path());
    }

    @Test
    void viewsAndExtractsFromArchives() throws IOException {
        Path zip = createZip();
        window.activePanel().setPath(zip.resolve("문서"));
        cursorTo(zip.resolve("문서/안쪽.txt"));
        for (int key : new int[] {SWT.F3, SWT.CR}) {
            press(key);
            Shell viewer = java.util.Arrays.stream(display.getShells())
                    .filter(shell -> shell.getText().equals("안쪽.txt - 보기")).findFirst().orElseThrow();
            StyledText text = find(viewer, StyledText.class, null);
            assertEquals("zip:문서/안쪽.txt", text.getText());
            press(text, SWT.ESC);
            assertEquals(zip.resolve("문서"), window.activePanel().path()); // 보기 창만 닫힌다.
        }
        press(SWT.INSERT);
        answer(shell -> {
            assertEquals(right.toString(), find(shell, Text.class, null).getText());
            shell.getDefaultButton().notifyListeners(SWT.Selection, new Event());
        });
        press(SWT.F5);
        assertEquals(List.of("풀기"), dialogs);
        assertEquals(List.of(), marked());
        assertEquals("zip:문서/안쪽.txt", Files.readString(right.resolve("안쪽.txt")));
        assertFalse(Files.exists(right.resolve("b.txt")));
        assertTrue(window.rightTabs().current().list().indexOf(right.resolve("안쪽.txt")) > 0);

        answer(click("덮어쓰기")); // 끌어 놓기는 Shift와 관계없이 푼다.
        window.dropped(List.of(zip.resolve("문서/안쪽.txt")), right, false);
        assertEquals("덮어쓰기 확인", dialogs.getLast());
        assertTrue(Files.exists(zip));
    }

    @Test
    void choosesTheFolderForTheTerminal() throws IOException {
        Path zip = createZip();
        cursorTo(left.resolve("a.txt"));
        assertEquals(left, window.terminalDirectory());
        cursorTo(left.resolve("dir"));
        assertEquals(left.resolve("dir"), window.terminalDirectory());
        window.activePanel().view().setCurrentRow(0); // ".."
        assertEquals(left, window.terminalDirectory());
        window.activePanel().setPath(zip);
        cursorTo(zip.resolve("문서"));
        assertEquals(left, window.terminalDirectory());
        assertTrue(java.util.Arrays.stream(window.activePanel().view().table().getMenu().getItems())
                .anyMatch(item -> item.getText().equals("터미널 열기")));
    }

    @Test
    void refusesToChangeArchives() throws IOException {
        Path zip = createZip();
        byte[] before = Files.readAllBytes(zip);
        window.activePanel().setPath(zip);
        cursorTo(zip.resolve("c.txt"));
        for (int key : new int[] {SWT.F2, SWT.F4, SWT.F6, SWT.F7, SWT.F8, SWT.DEL, SWT.SHIFT | SWT.DEL}) {
            answer(click("확인"));
            press(key);
        }
        assertEquals(java.util.Collections.nCopies(7, "압축파일"), dialogs);
        assertArrayEquals(before, Files.readAllBytes(zip));
        // 반대쪽이 압축파일이면 그 파일이 아니라 들어 있는 폴더가 기본 대상이다.
        press(SWT.TAB);
        Files.writeString(right.resolve("r.txt"), "r");
        window.activePanel().refresh();
        cursorTo(right.resolve("r.txt"));
        answer(shell -> shell.getDefaultButton().notifyListeners(SWT.Selection, new Event()));
        press(SWT.F5);
        assertEquals("r", Files.readString(left.resolve("r.txt")));
        assertArrayEquals(before, Files.readAllBytes(zip));
    }

    @Test
    void followsChangesToTheOpenArchive() throws IOException {
        Path zip = createZip();
        FilePanel panel = window.activePanel();
        panel.setPath(zip.resolve("문서"));
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("new-file.txt"));
        }
        press(SWT.CTRL | 'r');
        assertEquals(zip, panel.path()); // 보던 폴더가 없어졌다.
        assertTrue(panel.list().indexOf(zip.resolve("new-file.txt")) > 0);
        Files.delete(zip);
        panel.leaveIfGone();
        assertEquals(left, panel.path());
        Files.writeString(zip, "압축파일이 아님");
        panel.refresh();
        cursorTo(zip);
        answer(click("확인"));
        press(SWT.CR);
        assertEquals(List.of("압축파일 열기"), dialogs);
        assertEquals(left, panel.path());
    }

    @Test
    void slowReadingCanBeCanceled() throws IOException {
        java.util.concurrent.CountDownLatch interrupted = new java.util.concurrent.CountDownLatch(1);
        display.timerExec(300, () -> {
            assertTrue(BusyDialog.isActive());
            window.shell().close(); // 읽는 동안에는 닫히지 않는다.
            for (Shell shell : display.getShells()) {
                if (shell.getText().equals("시험"))
                    click("취소").accept(shell);
            }
        });
        assertEquals(null, BusyDialog.run(window.shell(), "시험", () -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return "끝";
        }));
        waitFor(() -> interrupted.getCount() == 0);
        assertFalse(window.shell().isDisposed());
        assertFalse(BusyDialog.isActive());
        assertEquals("끝", BusyDialog.run(window.shell(), "시험", () -> "끝"));
    }

    @Test
    void dropRules() {
        Path dir = left.resolve("dir");
        assertTrue(FileView.canDrop(List.of(left.resolve("a.txt")), dir));
        assertFalse(FileView.canDrop(List.of(left.resolve("a.txt")), left)); // 이미 그 폴더에 있다.
        assertFalse(FileView.canDrop(List.of(dir), dir));
        assertFalse(FileView.canDrop(List.of(dir), dir.resolve("inner")));
        assertTrue(FileView.canDrop(List.of(dir), left.resolve("dir2")));
    }
}
