package imfile;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/** 메뉴, 단축키, 두 창 연결, 설정 저장 */
final class MainWindow implements TabbedPanel.Listener {
    /**
     * 메뉴의 단축키 기능을 쓰면 경로 입력란에서 누른 Delete나 Ctrl+A까지 가로채므로, 키는
     * keyDown()에서 직접 나눠 준다. inText는 입력란에 포커스가 있을 때도 쓸 수 있는지.
     */
    private record Command(String text, String keyText, boolean inText, Runnable action, int... keys) {}

    private final Display display;
    private final Shell shell;
    private final Settings settings;
    private final SashForm sash;
    private final TabbedPanel left;
    private final TabbedPanel right;
    private final List<Command> commands = new ArrayList<>();
    private final List<Command> contextCommands = new ArrayList<>();
    private final Listener keyFilter = this::keyDown;
    private final Listener traverseFilter = this::traverse;
    private TabbedPanel active;
    private MenuItem hiddenItem;
    private boolean busy;

    MainWindow(Display display, Settings settings) {
        this.display = display;
        this.settings = settings;
        shell = new Shell(display, SWT.SHELL_TRIM);
        shell.setText("ImFile");
        GridLayout layout = new GridLayout();
        layout.marginWidth = layout.marginHeight = 0;
        layout.verticalSpacing = 2;
        shell.setLayout(layout);

        List<Command> buttons = createCommands();
        Theme theme = new Theme(display, settings.colors());
        sash = new SashForm(shell, SWT.HORIZONTAL | SWT.SMOOTH);
        sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        left = new TabbedPanel(sash, theme, this);
        right = new TabbedPanel(sash, theme, this);
        active = left;
        createButtonBar(buttons);

        display.addFilter(SWT.KeyDown, keyFilter);
        display.addFilter(SWT.Traverse, traverseFilter);
        shell.addListener(SWT.Dispose, event -> {
            display.removeFilter(SWT.KeyDown, keyFilter);
            display.removeFilter(SWT.Traverse, traverseFilter);
        });
        shell.addListener(SWT.Close, event -> {
            if (busy || BusyDialog.isActive()) // 파일 작업 중에는 닫지 않는다.
                event.doit = false;
            else
                saveSettings();
        });
        // Windows는 보고 있는 폴더 자체가 지워진 것을 알려 주지 않을 수 있어서, 다른 프로그램을
        // 쓰다가 돌아올 때 확인한다.
        shell.addListener(SWT.Activate, event -> {
            // GTK에서 끌어 놓기를 하면 SWT가 되돌릴 포커스를 반대쪽 목록으로 잘못 기억한다. 그대로 두면 보기
            // 창 등을 닫았을 때 반대쪽이 활성화되어 엉뚱한 파일에 명령을 내리게 된다.
            Control focus = display.getFocusControl();
            if (focus != null && focus.getShell() == shell)
                focus.forceFocus();
            if (!busy && !BusyDialog.isActive() && left.current() != null && right.current() != null) {
                left.current().leaveIfGone();
                right.current().leaveIfGone();
            }
        });
        restoreSettings();
        activated(left);
    }

    void open() {
        shell.open();
        left.current().focusList();
    }

    Shell shell() {
        return shell;
    }

    TabbedPanel leftTabs() {
        return left;
    }

    TabbedPanel rightTabs() {
        return right;
    }

    FilePanel activePanel() {
        return active.current();
    }

    private TabbedPanel otherSide() {
        return active == left ? right : left;
    }

    private FilePanel otherPanel() {
        return otherSide().current();
    }

    // ---- 메뉴와 단축키 ----

    /** 메뉴를 만들고, 아래쪽 버튼으로도 보여 줄 명령을 돌려준다. */
    private List<Command> createCommands() {
        Menu bar = new Menu(shell, SWT.BAR);
        shell.setMenuBar(bar);

        Menu file = menu(bar, "파일(&F)");
        Command view = add(file, "보기", "F3", true, this::viewFile, SWT.F3);
        Command edit = add(file, "편집", "F4", true, this::editFile, SWT.F4);
        Command copy = add(file, "복사", "F5", true, () -> copyOrMove(FileOperation.Type.COPY), SWT.F5);
        Command move = add(file, "이동", "F6", true, () -> copyOrMove(FileOperation.Type.MOVE), SWT.F6);
        Command mkdir = add(file, "새 폴더", "F7", true, this::makeDirectory, SWT.F7);
        Command trash = add(file, "삭제", "F8", true, () -> remove(false), SWT.F8);
        key(() -> remove(false), SWT.DEL);
        Command erase = add(file, "완전히 삭제", "Shift+Delete", false, () -> remove(true),
                SWT.SHIFT | SWT.DEL, SWT.SHIFT | SWT.F8);
        Command rename = add(file, "이름 바꾸기", "F2", true, this::rename, SWT.F2, SWT.SHIFT | SWT.F6);
        Command terminal = add(file, "터미널 열기", "", true, this::openTerminal);
        new MenuItem(file, SWT.SEPARATOR);
        add(file, "종료", "Ctrl+Q", true, shell::close, SWT.CTRL | 'q');

        Menu mark = menu(bar, "선택(&S)");
        add(mark, "모두 선택", "Ctrl+A", false, () -> markAll(true), SWT.CTRL | 'a');
        add(mark, "선택 해제", "Ctrl+D", false, () -> markAll(false), SWT.CTRL | 'd');
        add(mark, "선택 반전", "Ctrl+I", false, () -> {
            activePanel().list().invertMarks();
            activePanel().view().refreshMarks();
        }, SWT.CTRL | 'i');

        Menu tab = menu(bar, "탭(&T)");
        add(tab, "새 탭", "Ctrl+T", true, () -> active.openTab(activePanel().path()), SWT.CTRL | 't');
        Command openTab = add(tab, "커서의 폴더를 새 탭으로 열기", "Ctrl+Up", false, this::openInNewTab,
                SWT.CTRL | SWT.ARROW_UP);
        add(tab, "탭 닫기", "Ctrl+W", true, () -> active.closeTab(active.currentIndex()), SWT.CTRL | 'w');
        new MenuItem(tab, SWT.SEPARATOR);
        add(tab, "다음 탭", "Ctrl+Tab", true, () -> active.stepTab(1), SWT.CTRL | SWT.TAB);
        add(tab, "이전 탭", "Ctrl+Shift+Tab", true, () -> active.stepTab(-1), SWT.CTRL | SWT.SHIFT | SWT.TAB);

        Menu show = menu(bar, "화면(&V)");
        add(show, "새로 고침", "Ctrl+R", true, () -> {
            left.current().refresh();
            right.current().refresh();
        }, SWT.CTRL | 'r');
        hiddenItem = new MenuItem(show, SWT.CHECK);
        hiddenItem.setText("숨김 파일 표시\tCtrl+H");
        hiddenItem.addListener(SWT.Selection, event -> applyShowHidden());
        commands.add(new Command("", "", true, () -> {
            hiddenItem.setSelection(!hiddenItem.getSelection());
            applyShowHidden();
        }, SWT.CTRL | 'h'));
        new MenuItem(show, SWT.SEPARATOR);
        add(show, "경로 입력", "Ctrl+L", true, () -> activePanel().editPath(), SWT.CTRL | 'l');
        add(show, "좌우 폴더 바꾸기", "Ctrl+U", true, () -> {
            Path path = left.current().path();
            left.current().setPath(right.current().path());
            right.current().setPath(path);
        }, SWT.CTRL | 'u');
        add(show, "반대쪽을 같은 폴더로", "Ctrl+E", true, () -> otherPanel().setPath(activePanel().path()),
                SWT.CTRL | 'e');

        // 목록에 포커스가 있을 때만 쓰는 키. 메뉴에는 없다.
        key(this::switchSide, SWT.TAB);
        key(this::switchSide, SWT.SHIFT | SWT.TAB);

        contextCommands.addAll(List.of(openTab, view, edit, copy, move, rename, trash, erase, mkdir, terminal));
        return List.of(view, edit, copy, move, mkdir, trash);
    }

    private static Menu menu(Menu bar, String text) {
        MenuItem item = new MenuItem(bar, SWT.CASCADE);
        item.setText(text);
        Menu menu = new Menu(item);
        item.setMenu(menu);
        return menu;
    }

    private Command add(Menu menu, String text, String keyText, boolean inText, Runnable action, int... keys) {
        Command command = new Command(text, keyText, inText, action, keys);
        commands.add(command);
        addItem(menu, command);
        return command;
    }

    private void key(Runnable action, int key) {
        commands.add(new Command("", "", false, action, key));
    }

    private void addItem(Menu menu, Command command) {
        MenuItem item = new MenuItem(menu, SWT.PUSH);
        item.setText(command.keyText.isEmpty() ? command.text : command.text + "\t" + command.keyText);
        item.addListener(SWT.Selection, event -> run(command));
    }

    private void createButtonBar(List<Command> buttons) {
        Composite bar = new Composite(shell, SWT.NONE);
        bar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        GridLayout layout = new GridLayout(buttons.size(), true);
        layout.marginWidth = layout.marginHeight = 2;
        layout.horizontalSpacing = 2;
        bar.setLayout(layout);
        for (Command command : buttons) {
            Button button = new Button(bar, SWT.PUSH);
            button.setText(command.keyText + " " + command.text);
            button.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
            button.addListener(SWT.Selection, event -> {
                activePanel().focusList(); // 버튼이 가져간 포커스를 돌려준다.
                run(command);
            });
        }
    }

    private void run(Command command) {
        if (!busy && !BusyDialog.isActive())
            command.action.run();
    }

    private boolean isInThisWindow(Event event) {
        return event.widget instanceof Control control && !control.isDisposed() && control.getShell() == shell;
    }

    private void keyDown(Event event) {
        if (!isInThisWindow(event))
            return;
        boolean inText = event.widget instanceof Text;
        boolean inList = event.widget == activePanel().view().table();
        int key = event.stateMask & SWT.MODIFIER_MASK | event.keyCode;
        for (Command command : commands) {
            for (int commandKey : command.keys) {
                if (commandKey == key && (inText ? command.inText : inList || command.inText)) {
                    consume(event);
                    run(command);
                    return;
                }
            }
        }
        if (inList && (busy || BusyDialog.isActive() || activePanel().view().handleKey(event)))
            consume(event);
    }

    private static void consume(Event event) {
        event.doit = false;
        event.type = SWT.None;
    }

    /** Tab은 위젯 포커스 이동 대신 keyDown()으로 보낸다. 입력란에서는 Ctrl+Tab만 그렇게 한다. */
    private void traverse(Event event) {
        if (event.keyCode == SWT.TAB && isInThisWindow(event)
                && (!(event.widget instanceof Text) || (event.stateMask & SWT.CTRL) != 0))
            event.doit = false;
    }

    // ---- TabbedPanel.Listener ----

    @Override
    public void activated(TabbedPanel side) {
        active = side;
        left.setActive(side == left);
        right.setActive(side == right);
    }

    @Override
    public void panelCreated(FilePanel panel) {
        Menu menu = new Menu(panel.view().table());
        for (Command command : contextCommands)
            addItem(menu, command);
        panel.view().table().setMenu(menu);
    }

    @Override
    public void dropped(List<Path> sources, Path targetDirectory, boolean copy) {
        if (busy)
            return;
        List<FileOperation.Item> items = new ArrayList<>();
        for (Path source : sources) {
            if (!targetDirectory.equals(source.getParent())) // 이미 그 폴더에 있는 항목은 할 일이 없다.
                items.add(new FileOperation.Item(source, targetDirectory.resolve(PathUtil.displayName(source))));
        }
        if (items.isEmpty())
            return;
        Archive archive = archiveOf(items.getFirst().source());
        runOperation(archive != null ? FileOperation.Type.EXTRACT
                : copy ? FileOperation.Type.COPY : FileOperation.Type.MOVE, items, archive);
    }

    /** source가 지금 보고 있는 압축파일 안의 항목이면 그 압축파일, 아니면 null */
    private Archive archiveOf(Path source) {
        for (FilePanel panel : List.of(left.current(), right.current())) {
            Archive archive = panel.archive();
            if (archive != null && source.startsWith(archive.file()) && !source.equals(archive.file()))
                return archive;
        }
        return null;
    }

    // ---- 명령 ----

    /** 압축파일 안에서 할 수 없는 명령이면 알리고 true */
    private boolean refuseInArchive() {
        if (activePanel().archive() == null)
            return false;
        Dialogs.warn(shell, "압축파일", "압축파일 안에서는 보기(F3)와 풀기(F5)만 할 수 있습니다.");
        return true;
    }

    private void switchSide() {
        activated(otherSide());
        activePanel().focusList();
    }

    private void markAll(boolean on) {
        activePanel().list().markAll(on);
        activePanel().view().refreshMarks();
    }

    private void applyShowHidden() {
        left.setShowHidden(hiddenItem.getSelection());
        right.setShowHidden(hiddenItem.getSelection());
    }

    private void openInNewTab() {
        FileList.Entry entry = activePanel().view().currentEntry();
        if (entry != null && entry.directory())
            active.openTab(entry.path());
    }

    private void viewFile() {
        FileList.Entry entry = activePanel().currentEntry();
        if (entry != null && !entry.directory())
            activePanel().viewEntry(entry);
    }

    private void editFile() {
        if (refuseInArchive())
            return;
        FileList.Entry entry = activePanel().currentEntry();
        if (entry == null || entry.directory())
            return;
        // 설정 파일의 editor 값이 우선이고, 없으면 설치된 편집기를 찾는다.
        List<String> candidates = new ArrayList<>(List.of(settings.get(Settings.EDITOR, "program", "")));
        candidates.addAll(PathUtil.WINDOWS ? List.of("notepad.exe")
                : List.of("gnome-text-editor", "gedit", "kate", "mousepad", "xed", "code"));
        for (String candidate : candidates) {
            if (!candidate.isBlank() && start(candidate, entry.path().toString()))
                return;
        }
        if (!FilePanel.launch(entry.path()))
            Dialogs.warn(shell, "편집", "편집기를 실행할 수 없습니다.");
    }

    /** 프로그램을 실행하고 기다리지 않는다. 실행할 수 없으면 false. */
    static boolean start(String... command) {
        return start(null, command);
    }

    /** directory가 null이 아니면 그 폴더에서 실행한다. */
    private static boolean start(Path directory, String... command) {
        File nowhere = new File(PathUtil.WINDOWS ? "NUL" : "/dev/null");
        try {
            new ProcessBuilder(command).directory(directory == null ? null : directory.toFile())
                    .redirectInput(nowhere).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void openTerminal() {
        Path directory = terminalDirectory();
        // 터미널은 실행한 폴더에서 시작한다. Linux의 첫 번째는 시스템에서 정한 기본 터미널이다.
        List<List<String>> candidates = PathUtil.WINDOWS
                ? List.of(List.of("wt.exe", "-d", "."), List.of("cmd.exe", "/c", "start", "cmd.exe"))
                : List.of(List.of("x-terminal-emulator"), List.of("gnome-terminal"), List.of("ptyxis", "--new-window"),
                        List.of("kgx"), List.of("konsole"), List.of("xfce4-terminal"), List.of("xterm"));
        for (List<String> command : candidates) {
            if (start(directory, command.toArray(String[]::new)))
                return;
        }
        Dialogs.warn(shell, "터미널 열기", "터미널을 실행할 수 없습니다.\n" + directory);
    }

    /** 커서가 폴더에 있으면 그 폴더, 아니면 지금 보고 있는 폴더. 압축파일 안이면 압축파일이 있는 폴더. */
    Path terminalDirectory() {
        FileList.Entry entry = activePanel().currentEntry();
        return entry != null && entry.directory() && activePanel().archive() == null ? entry.path()
                : activePanel().realDirectory();
    }

    /** 압축파일 안에서 복사(F5)는 압축 풀기이다. */
    private void copyOrMove(FileOperation.Type requested) {
        if (requested == FileOperation.Type.MOVE && refuseInArchive())
            return;
        Archive archive = activePanel().archive();
        FileOperation.Type type = archive == null ? requested : FileOperation.Type.EXTRACT;
        List<FileList.Entry> entries = activePanel().selectedEntries();
        if (entries.isEmpty())
            return;
        String verb = switch (type) {
            case COPY -> "복사";
            case EXTRACT -> "풀기";
            default -> "이동";
        };
        String what = entries.size() == 1 ? "\"" + entries.getFirst().name() + "\"" : entries.size() + "개 항목";
        String text = Dialogs.input(shell, verb, what + " " + verb + " 대상:", otherPanel().realDirectory().toString());
        if (text == null || text.isEmpty())
            return;

        Path target = PathUtil.resolve(text, activePanel().realDirectory());
        List<FileOperation.Item> items = new ArrayList<>();
        if (target != null && Files.isDirectory(target)) {
            for (FileList.Entry entry : entries)
                items.add(new FileOperation.Item(entry.path(), target.resolve(entry.path().getFileName())));
        } else if (target != null && entries.size() == 1 && !PathUtil.endsWithSeparator(text)
                && target.getParent() != null && Files.isDirectory(target.getParent())) {
            if (!PathUtil.isValidName(PathUtil.displayName(target))) {
                Dialogs.warn(shell, verb, "사용할 수 없는 이름입니다.\n" + PathUtil.displayName(target));
                return;
            }
            items.add(new FileOperation.Item(entries.getFirst().path(), target)); // 새 이름으로 복사/이동
        } else {
            Dialogs.warn(shell, verb, "대상 폴더가 없습니다.\n" + (target == null ? text : target));
            return;
        }
        runOperation(type, items, archive);
    }

    private void makeDirectory() {
        if (refuseInArchive())
            return;
        String name = Dialogs.input(shell, "새 폴더", "폴더 이름:", "");
        if (name == null || name.isEmpty())
            return;
        Path base = activePanel().path();
        Path path = PathUtil.resolve(name, base);
        // "a/b"처럼 여러 단계를 한 번에 만들 수 있으므로 새로 생길 이름을 모두 검사한다.
        for (Path p = path; p != null && !PathUtil.exists(p); p = p.getParent()) {
            if (p.getFileName() != null && !PathUtil.isValidName(p.getFileName().toString()))
                path = null;
        }
        if (path == null) {
            Dialogs.warn(shell, "새 폴더", "사용할 수 없는 이름입니다.\n" + name);
            return;
        }
        if (PathUtil.exists(path)) {
            Dialogs.warn(shell, "새 폴더", "같은 이름이 이미 있습니다.\n" + path);
            return;
        }
        try {
            Files.createDirectories(path);
        } catch (IOException e) {
            Dialogs.warn(shell, "새 폴더", "폴더를 만들 수 없습니다.\n" + path + "\n" + FileOperation.message(e));
            return;
        }
        activePanel().refresh(path.startsWith(base) ? base.resolve(base.relativize(path).getName(0)) : null);
        otherPanel().refresh();
    }

    private void rename() {
        if (refuseInArchive())
            return;
        FileList.Entry entry = activePanel().currentEntry();
        if (entry == null)
            return;
        String name = Dialogs.input(shell, "이름 바꾸기", "새 이름:", entry.name());
        if (name == null || name.isEmpty() || name.equals(entry.name()))
            return;
        if (!PathUtil.isValidName(name)) {
            Dialogs.warn(shell, "이름 바꾸기", "사용할 수 없는 이름입니다.");
            return;
        }
        Path target = entry.path().resolveSibling(name);
        // Windows에서 대소문자만 바꿀 때는 자기 자신이 "이미 있는 파일"로 보인다.
        boolean caseOnly = PathUtil.WINDOWS && name.equalsIgnoreCase(entry.name());
        if (!caseOnly && PathUtil.exists(target)) {
            Dialogs.warn(shell, "이름 바꾸기", "같은 이름이 이미 있습니다.\n" + name);
            return;
        }
        setWatching(false);
        IOException error = null;
        try {
            Files.move(entry.path(), target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            error = e;
        }
        setWatching(true);
        if (error != null) {
            Dialogs.warn(shell, "이름 바꾸기", "이름을 바꿀 수 없습니다.\n" + FileOperation.message(error));
            return;
        }
        activePanel().refresh(target);
        otherPanel().refresh();
    }

    private void remove(boolean permanently) {
        if (refuseInArchive())
            return;
        List<FileList.Entry> entries = activePanel().selectedEntries();
        if (entries.isEmpty())
            return;
        String names = entries.stream().limit(10).map(FileList.Entry::name).collect(Collectors.joining("\n"));
        if (entries.size() > 10)
            names += "\n... 외 " + (entries.size() - 10) + "개";
        String question = permanently ? "개 항목을 완전히 삭제할까요? 되돌릴 수 없습니다.\n\n" : "개 항목을 휴지통으로 옮길까요?\n\n";
        int answer = Dialogs.choose(shell, permanently ? SWT.ICON_WARNING : SWT.ICON_QUESTION,
                permanently ? "완전히 삭제" : "삭제", entries.size() + question + names,
                permanently ? 1 : 0, "삭제", "취소");
        if (answer != 0)
            return;
        runOperation(permanently ? FileOperation.Type.DELETE : FileOperation.Type.TRASH,
                entries.stream().map(entry -> new FileOperation.Item(entry.path(), null)).toList(), null);
    }

    private void runOperation(FileOperation.Type type, List<FileOperation.Item> items, Archive archive) {
        busy = true;
        setWatching(false);
        boolean completed = false;
        try {
            completed = new ProgressDialog(shell, new FileOperation(type, items, archive)).run();
        } finally {
            busy = false;
            if (!shell.isDisposed())
                setWatching(true);
        }
        // 처리한 항목만 선택 표시를 푼다. 끌어 놓기는 표시하지 않은 항목이나 다른 폴더의 것일 수 있다.
        if (completed)
            activePanel().list().unmark(items.stream().map(FileOperation.Item::source).toList());
        left.current().refresh();
        right.current().refresh();
        activePanel().focusList();
    }

    private void setWatching(boolean on) {
        left.setWatching(on);
        right.setWatching(on);
    }

    // ---- 설정 ----

    private void restoreSettings() {
        Rectangle screen = display.getPrimaryMonitor().getClientArea();
        shell.setSize(Math.min(settings.getInt(Settings.WINDOW, "width", 1200), screen.width),
                Math.min(settings.getInt(Settings.WINDOW, "height", 750), screen.height));
        shell.setMaximized(settings.getBoolean(Settings.WINDOW, "maximized"));
        int leftWeight = Math.clamp(settings.getInt(Settings.WINDOW, "leftWeight", 500), 100, 900);
        sash.setWeights(leftWeight, 1000 - leftWeight);
        hiddenItem.setSelection(settings.getBoolean(Settings.WINDOW, "showHidden"));
        applyShowHidden();
        left.restore(settings.getTabs(Settings.LEFT_TABS), settings.getInt(Settings.LEFT_TABS, "active", 1) - 1);
        right.restore(settings.getTabs(Settings.RIGHT_TABS), settings.getInt(Settings.RIGHT_TABS, "active", 1) - 1);
    }

    private void saveSettings() {
        settings.set(Settings.WINDOW, "maximized", shell.getMaximized());
        if (!shell.getMaximized()) {
            settings.set(Settings.WINDOW, "width", shell.getSize().x);
            settings.set(Settings.WINDOW, "height", shell.getSize().y);
        }
        int[] weights = sash.getWeights();
        settings.set(Settings.WINDOW, "leftWeight", Math.round(1000f * weights[0] / (weights[0] + weights[1])));
        settings.set(Settings.WINDOW, "showHidden", hiddenItem.getSelection());
        settings.setTabs(Settings.LEFT_TABS, left.paths(), left.currentIndex());
        settings.setTabs(Settings.RIGHT_TABS, right.paths(), right.currentIndex());
        if (!settings.save())
            Dialogs.warn(shell, "설정 저장", "설정을 저장할 수 없습니다. 폴더의 쓰기 권한을 확인하세요.\n" + settings.file());
    }
}
