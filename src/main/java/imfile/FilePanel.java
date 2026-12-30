package imfile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;

/** 탭 하나의 내용: 위치 버튼 + 경로 입력 + 파일 목록 + 상태 줄 */
final class FilePanel extends Composite implements FileView.Listener {
    interface Listener {
        void activated();

        void pathChanged(FilePanel panel);

        void dropped(List<Path> sources, Path targetDirectory, boolean copy);
    }

    private static final int REFRESH_DELAY = 300; // 파일이 연달아 바뀔 때 한 번만 새로 읽는다.

    private final FileList list = new FileList();
    private final Listener listener;
    private final Text pathText;
    private final Font activeFont;
    private final Composite activeStrip;
    private final FileView view;
    private final Label status;
    private final Runnable delayedRefresh = this::refreshIfAlive;
    private Archive archive; // 압축파일 안을 보고 있지 않으면 null
    private DirectoryWatcher watcher;
    private boolean watching;
    private boolean showHidden;

    FilePanel(Composite parent, Theme theme, Listener listener) {
        super(parent, SWT.NONE);
        this.listener = listener;
        GridLayout layout = new GridLayout(3, false);
        layout.marginWidth = layout.marginHeight = 2;
        layout.horizontalSpacing = layout.verticalSpacing = 2;
        setLayout(layout);

        // 도구 막대는 키보드 포커스를 가져가지 않는다.
        ToolBar places = new ToolBar(this, SWT.FLAT);
        ToolItem placesItem = new ToolItem(places, SWT.DROP_DOWN);
        placesItem.setText("위치");
        placesItem.setToolTipText("자주 쓰는 폴더와 드라이브");
        placesItem.addListener(SWT.Selection, event -> showPlaces(places, placesItem));

        pathText = new Text(this, SWT.BORDER | SWT.SINGLE);
        pathText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        activeFont = FileView.boldFont(pathText.getFont());
        addDisposeListener(event -> {
            activeFont.dispose();
            closeWatcher();
        });
        pathText.addListener(SWT.DefaultSelection, event -> openTypedPath());
        pathText.addListener(SWT.KeyDown, event -> {
            if (event.keyCode == SWT.ESC) {
                pathText.setText(path().toString());
                focusList();
            }
        });

        ToolBar up = new ToolBar(this, SWT.FLAT);
        ToolItem upItem = new ToolItem(up, SWT.PUSH);
        upItem.setText("..");
        upItem.setToolTipText("상위 폴더 (Backspace)");
        upItem.addListener(SWT.Selection, event -> {
            focusList();
            parentRequested();
        });

        activeStrip = new Composite(this, SWT.NONE);
        GridData stripData = new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1);
        stripData.heightHint = 3;
        activeStrip.setLayoutData(stripData);

        view = new FileView(this, list, theme, this);
        view.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1));
        status = new Label(this, SWT.NONE);
        GridData statusData = new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1);
        statusData.widthHint = 10; // 긴 글자가 창의 최소 폭을 늘리지 않게 한다.
        status.setLayoutData(statusData);
    }

    Path path() {
        return list.path();
    }

    /** 압축파일 안을 보고 있으면 그 압축파일, 아니면 null */
    Archive archive() {
        return archive;
    }

    /** 디스크에 실제로 있는 폴더. 압축파일 안을 보고 있으면 그 압축파일이 있는 폴더. */
    Path realDirectory() {
        return archive == null ? path() : archive.file().getParent();
    }

    FileList list() {
        return list;
    }

    FileView view() {
        return view;
    }

    void focusList() {
        view.table().setFocus();
    }

    // ---- 폴더 열기 ----

    boolean setPath(Path newPath) {
        return setPath(newPath, null);
    }

    /** 열 수 없으면 지금 폴더를 유지하고 false. focus가 있으면 그 항목에 커서를 둔다. 압축파일도 폴더처럼 연다. */
    boolean setPath(Path newPath, Path focus) {
        Path directory = newPath.toAbsolutePath().normalize();
        Path archiveFile = Files.isDirectory(directory) ? null : Archive.locate(directory);
        if (archiveFile != null) {
            if (!openArchive(archiveFile, directory))
                return false;
        } else {
            try {
                list.load(directory, showHidden);
            } catch (IOException | SecurityException e) {
                Dialogs.warn(getShell(), "폴더 열기", "폴더를 열 수 없습니다.\n" + directory);
                return false;
            }
            archive = null;
        }
        closeWatcher();
        openWatcher();
        pathText.setText(directory.toString());
        view.reload(focus == null ? 0 : list.indexOf(focus));
        updateStatus();
        listener.pathChanged(this);
        return true;
    }

    private boolean openArchive(Path file, Path directory) {
        Archive opened = archive;
        if (opened == null || !opened.file().equals(file) || opened.isChanged()) {
            try {
                opened = BusyDialog.run(getShell(), "압축파일 여는 중", () -> Archive.open(file));
            } catch (IOException e) {
                Dialogs.warn(getShell(), "압축파일 열기",
                        "압축파일을 열 수 없습니다.\n" + file + "\n" + FileOperation.message(e));
                return false;
            }
            if (opened == null || isDisposed()) // 취소
                return false;
        }
        List<FileList.Entry> entries = opened.entries(directory);
        if (entries == null) {
            Dialogs.warn(getShell(), "폴더 열기", "폴더를 열 수 없습니다.\n" + directory);
            return false;
        }
        archive = opened;
        list.show(directory, file, entries);
        return true;
    }

    void refresh() {
        refresh(null);
    }

    void refresh(Path focus) {
        if (archive != null && archive.isChanged() && reopenArchive())
            return;
        // 보고 있던 폴더가 지워졌거나 더는 열 수 없으면 남아 있는 가장 가까운 상위 폴더로 간다.
        Path directory = path();
        while (archive == null && directory != null && !PathUtil.canOpenDirectory(directory))
            directory = directory.getParent();
        if (directory == null) // 드라이브가 통째로 빠진 경우
            directory = PathUtil.home();
        if (!directory.equals(path())) {
            setPath(directory);
            return;
        }
        int oldRow = view.currentRow();
        FileList.Entry current = view.currentEntry();
        if (focus == null && current != null && !current.parent())
            focus = current.path();
        int top = view.table().getTopIndex();
        try {
            if (archive != null)
                list.show(directory, archive.file(), archive.entries(directory));
            else
                list.load(directory, showHidden);
        } catch (IOException | SecurityException e) {
            return; // 방금 확인했으므로 드물다. 다음에 다시 읽는다.
        }
        int row = focus == null ? -1 : list.indexOf(focus);
        view.table().setRedraw(false);
        view.reload(row >= 0 ? row : oldRow);
        view.table().setTopIndex(top);
        view.table().showSelection();
        view.table().setRedraw(true);
        updateStatus();
    }

    /** 바뀐 압축파일을 다시 연다. 보던 폴더가 없어졌으면 첫 화면으로, 열 수 없으면 압축파일 밖으로 간다. */
    private boolean reopenArchive() {
        Path file = archive.file();
        Path directory = path();
        FileList.Entry current = view.currentEntry();
        if (Archive.isSupported(file)) {
            try {
                Archive opened = BusyDialog.run(getShell(), "압축파일 여는 중", () -> Archive.open(file));
                if (isDisposed())
                    return true;
                if (opened != null) {
                    archive = opened;
                    return setPath(opened.entries(directory) == null ? file : directory,
                            current == null ? null : current.path());
                }
            } catch (IOException e) {
                // 아래에서 밖으로 나간다.
            }
        }
        Path outside = file.getParent();
        while (outside != null && !PathUtil.canOpenDirectory(outside))
            outside = outside.getParent();
        return setPath(outside == null ? PathUtil.home() : outside, file);
    }

    /** 보고 있던 폴더가 없어졌으면 상위 폴더로 간다. */
    void leaveIfGone() {
        if (archive != null) {
            if (!Files.isRegularFile(archive.file()))
                refresh();
            return;
        }
        // Windows에서는 감시하는 동안 지워진 폴더가 계속 있는 것처럼 보이므로 먼저 놓는다.
        boolean before = watching;
        setWatching(false);
        if (!PathUtil.canOpenDirectory(path()))
            refresh();
        setWatching(before);
    }

    void setShowHidden(boolean show) {
        showHidden = show;
        if (path() != null)
            refresh();
    }

    // ---- 폴더 감시 ----

    /** Windows는 감시 중인 폴더와 그 상위 폴더의 이동, 삭제, 이름 바꾸기를 막는다. */
    void setWatching(boolean on) {
        watching = on;
        closeWatcher();
        openWatcher();
    }

    private void openWatcher() {
        if (!watching || path() == null || archive != null)
            return;
        try {
            watcher = new DirectoryWatcher(path(), () -> {
                if (!isDisposed()) {
                    try {
                        getDisplay().asyncExec(this::scheduleRefresh);
                    } catch (org.eclipse.swt.SWTException e) {
                        // 그 사이에 창이 닫혔다.
                    }
                }
            });
        } catch (IOException e) {
            watcher = null; // 감시할 수 없는 파일 시스템. Ctrl+R로 새로 고칠 수 있다.
        }
    }

    private void closeWatcher() {
        if (watcher != null)
            watcher.close();
        watcher = null;
    }

    private boolean refreshScheduled;

    private void scheduleRefresh() {
        if (isDisposed() || refreshScheduled)
            return;
        refreshScheduled = true;
        getDisplay().timerExec(REFRESH_DELAY, delayedRefresh);
    }

    private void refreshIfAlive() {
        refreshScheduled = false;
        if (isDisposed() || !watching)
            return;
        if (BusyDialog.isActive())
            scheduleRefresh();
        else
            refresh();
    }

    // ---- 화면 ----

    void setActive(boolean active) {
        pathText.setFont(active ? activeFont : null);
        activeStrip.setBackground(active ? getDisplay().getSystemColor(SWT.COLOR_LIST_SELECTION) : null);
    }

    void editPath() {
        pathText.setFocus();
        pathText.selectAll();
    }

    private void openTypedPath() {
        Path target = PathUtil.resolve(pathText.getText(), path());
        if (target == null)
            Dialogs.warn(getShell(), "폴더 열기", "사용할 수 없는 경로입니다.\n" + pathText.getText());
        else if (setPath(target))
            focusList();
    }

    /** 커서 항목. ".."이거나 비어 있으면 null. */
    FileList.Entry currentEntry() {
        FileList.Entry entry = view.currentEntry();
        return entry == null || entry.parent() ? null : entry;
    }

    /** 표시한 항목, 없으면 커서 항목 */
    List<FileList.Entry> selectedEntries() {
        List<FileList.Entry> marked = list.markedEntries();
        if (!marked.isEmpty())
            return marked;
        return currentEntry() == null ? List.of() : List.of(currentEntry());
    }

    private void updateStatus() {
        int files = 0;
        int directories = 0;
        for (int row = 0; row < list.size(); row++) {
            if (list.get(row).directory())
                directories += list.get(row).parent() ? 0 : 1;
            else
                files++;
        }
        String text = "폴더 " + directories + "개, 파일 " + files + "개";
        List<FileList.Entry> marked = list.markedEntries();
        if (!marked.isEmpty())
            text = marked.size() + "개 선택 ("
                    + formatSize(marked.stream().mapToLong(FileList.Entry::size).sum()) + ")  |  " + text;
        if (archive != null) {
            text = "압축파일  |  " + text;
            if (archive.excluded() > 0)
                text += "  |  잘못된 경로 " + archive.excluded() + "개 제외";
        }
        try {
            FileStore store = Files.getFileStore(realDirectory());
            text += "  |  남은 공간 " + formatSize(store.getUsableSpace()) + " / " + formatSize(store.getTotalSpace());
        } catch (IOException | SecurityException e) {
            // 용량을 알 수 없는 드라이브
        }
        status.setText(Dialogs.escape(text));
    }

    static String formatSize(long bytes) {
        String[] units = {"바이트", "KB", "MB", "GB", "TB", "PB", "EB"};
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return unit == 0 ? bytes + " " + units[0] : "%.1f %s".formatted(value, units[unit]);
    }

    // ---- 위치 메뉴 ----

    record Place(String label, Path path) {}

    private void showPlaces(ToolBar bar, ToolItem item) {
        Menu menu = new Menu(bar);
        for (Place place : places()) {
            MenuItem menuItem = new MenuItem(menu, SWT.PUSH);
            menuItem.setText(Dialogs.escape(place.label));
            menuItem.addListener(SWT.Selection, event -> {
                focusList();
                setPath(place.path);
            });
        }
        menu.addListener(SWT.Hide, event -> getDisplay().asyncExec(menu::dispose)); // 선택 이벤트는 숨긴 뒤에 온다.
        Rectangle bounds = item.getBounds();
        Point location = bar.toDisplay(bounds.x, bounds.y + bounds.height);
        menu.setLocation(location);
        menu.setVisible(true);
    }

    static List<Place> places() {
        List<Place> places = new ArrayList<>();
        Path home = PathUtil.home();
        places.add(new Place("홈", home));
        String[][] folders = {{"바탕화면", "DESKTOP", "Desktop"}, {"문서", "DOCUMENTS", "Documents"},
                {"다운로드", "DOWNLOAD", "Downloads"}};
        String userDirectories = PathUtil.WINDOWS ? "" : readText(configHome().resolve("user-dirs.dirs"));
        for (String[] folder : folders) {
            Matcher matcher = Pattern.compile("(?m)^XDG_" + folder[1] + "_DIR=\"(.*)\"").matcher(userDirectories);
            Path path = matcher.find() ? Path.of(matcher.group(1).replace("$HOME", home.toString()))
                    : home.resolve(folder[2]);
            if (!path.normalize().equals(home) && Files.isDirectory(path))
                places.add(new Place(folder[0], path));
        }
        if (PathUtil.WINDOWS) {
            FileSystems.getDefault().getRootDirectories().forEach(root -> places.add(new Place(root.toString(), root)));
        } else {
            places.add(new Place("/", Path.of("/")));
            for (String line : readText(Path.of("/proc/self/mounts")).split("\n")) {
                String[] fields = line.split(" ");
                // snap, tmpfs 등 시스템 내부 마운트는 숨긴다.
                if (fields.length > 1 && fields[1].matches("/(media|mnt|run/media)/.+")) {
                    Path mount = Path.of(unescapeMount(fields[1]));
                    places.add(new Place(mount.getFileName() + "  (" + mount + ")", mount));
                }
            }
        }
        return places;
    }

    private static Path configHome() {
        String configured = System.getenv("XDG_CONFIG_HOME");
        return configured == null || configured.isEmpty() ? PathUtil.home().resolve(".config") : Path.of(configured);
    }

    private static String readText(Path file) {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    /** /proc/mounts는 공백 등을 "\040"처럼 8진수로 적는다. */
    static String unescapeMount(String text) {
        return Pattern.compile("\\\\([0-7]{3})").matcher(text).replaceAll(match ->
                Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(match.group(1), 8))));
    }

    // ---- FileView.Listener ----

    @Override
    public void entryActivated(FileList.Entry entry) {
        if (entry.parent())
            parentRequested();
        else if (entry.directory() || archive == null && Archive.isSupported(entry.path()))
            setPath(entry.path());
        else if (archive != null)
            viewEntry(entry);
        else if (!launch(entry.path()))
            Dialogs.warn(getShell(), "파일 열기", "파일을 열 수 없습니다.\n" + entry.path());
    }

    void viewEntry(FileList.Entry entry) {
        if (archive != null)
            Viewer.open(getShell(), archive, entry.path());
        else
            Viewer.open(getShell(), entry.path());
    }

    /** 연결된 프로그램으로 연다. */
    static boolean launch(Path file) {
        // Linux의 Program.launch()는 실행 권한이 있는 파일을 열지 않고 실행할 수 있다.
        return PathUtil.WINDOWS ? Program.launch(file.toString()) : MainWindow.start("gio", "open", file.toString());
    }

    @Override
    public void parentRequested() {
        Path directory = path();
        if (directory.getParent() != null)
            setPath(directory.getParent(), directory);
    }

    /** 압축파일에서 한 번에 빠져나온다. */
    @Override
    public void leaveRequested() {
        if (archive != null)
            setPath(realDirectory(), archive.file());
    }

    @Override
    public void focused() {
        listener.activated();
    }

    @Override
    public void marksChanged() {
        updateStatus();
    }

    @Override
    public void dropped(List<Path> sources, Path targetDirectory, boolean copy) {
        listener.dropped(sources, targetDirectory, copy);
    }
}
