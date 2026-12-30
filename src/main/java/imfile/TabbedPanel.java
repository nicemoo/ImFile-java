package imfile;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabFolder2Adapter;
import org.eclipse.swt.custom.CTabFolderEvent;
import org.eclipse.swt.custom.CTabFolderRenderer;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;

/** 한쪽 창. 탭마다 독립된 FilePanel을 가지며 탭은 항상 하나 이상이다. */
final class TabbedPanel extends Composite implements FilePanel.Listener {
    interface Listener {
        void activated(TabbedPanel side);

        void dropped(List<Path> sources, Path targetDirectory, boolean copy);

        void panelCreated(FilePanel panel);
    }

    private static final int TAB_PADDING = 10; // 탭 이름의 좌우에 더할 여백(닫기 버튼은 여백 바깥)

    private final CTabFolder folder;
    private final Font tabFont;
    private final Theme theme;
    private final Listener listener;
    private CTabItem draggedTab;
    private boolean active;
    private boolean showHidden;
    private boolean watching = true;

    TabbedPanel(Composite parent, Theme theme, Listener listener) {
        super(parent, SWT.NONE);
        this.theme = theme;
        this.listener = listener;
        setLayout(new FillLayout());
        folder = new CTabFolder(this, SWT.TOP | SWT.FLAT);
        folder.setRenderer(new CTabFolderRenderer(folder) {
            @Override
            protected Rectangle computeTrim(int part, int state, int x, int y, int width, int height) {
                Rectangle trim = super.computeTrim(part, state, x, y, width, height);
                if (part >= 0) { // 0 이상은 탭 번호, 음수는 테두리와 버튼 등
                    trim.x -= TAB_PADDING;
                    trim.width += TAB_PADDING;
                }
                return trim;
            }

            /** 이름은 왼쪽에, 닫기 버튼은 오른쪽 끝에 그려지므로 늘린 폭은 이름과 닫기 버튼 사이의 여백이 된다. */
            @Override
            protected Point computeSize(int part, int state, GC gc, int wHint, int hHint) {
                Point size = super.computeSize(part, state, gc, wHint, hHint);
                if (part >= 0)
                    size.x += TAB_PADDING;
                return size;
            }
        });
        tabFont = FileView.boldFont(folder.getFont());
        addDisposeListener(event -> tabFont.dispose());
        folder.setMinimizeVisible(false);
        folder.setMaximizeVisible(false);

        ToolBar bar = new ToolBar(folder, SWT.FLAT);
        ToolItem add = new ToolItem(bar, SWT.PUSH);
        add.setText("+");
        add.setToolTipText("새 탭 (Ctrl+T)");
        add.addListener(SWT.Selection, event -> openTab(current().path()));
        folder.setTopRight(bar);
        folder.setTabHeight(Math.max(folder.getTabHeight(), bar.computeSize(SWT.DEFAULT, SWT.DEFAULT).y));

        folder.addListener(SWT.Selection, event -> selected());
        folder.addCTabFolder2Listener(new CTabFolder2Adapter() {
            @Override
            public void close(CTabFolderEvent event) {
                event.doit = false; // 탭과 내용을 함께 정리한다.
                closeTab(folder.indexOf((CTabItem) event.item));
            }
        });
        folder.addListener(SWT.MouseDown, event -> {
            draggedTab = event.button == 1 ? folder.getItem(new Point(event.x, event.y)) : null;
            if (draggedTab != null) // 이미 선택된 탭을 눌러도 이쪽 창이 활성화되어야 한다.
                getDisplay().asyncExec(() -> {
                    if (!isDisposed())
                        current().focusList();
                });
        });
        folder.addListener(SWT.MouseMove, this::dragTab);
        folder.addListener(SWT.MouseUp, event -> {
            draggedTab = null;
            CTabItem item = event.button == 2 ? folder.getItem(new Point(event.x, event.y)) : null;
            if (item != null)
                closeTab(folder.indexOf(item));
        });
    }

    FilePanel current() {
        return folder.getSelection() == null ? null : (FilePanel) folder.getSelection().getControl();
    }

    private List<FilePanel> panels() {
        List<FilePanel> result = new ArrayList<>();
        for (CTabItem item : folder.getItems())
            result.add((FilePanel) item.getControl());
        return result;
    }

    int count() {
        return folder.getItemCount();
    }

    int currentIndex() {
        return folder.getSelectionIndex();
    }

    private void selected() {
        updateWatching();
        current().refresh(); // 보이지 않는 동안은 감시하지 않으므로 다시 읽는다.
        current().focusList();
    }

    private FilePanel createPanel() {
        FilePanel panel = new FilePanel(folder, theme, this);
        panel.setShowHidden(showHidden);
        panel.setActive(active);
        listener.panelCreated(panel);
        return panel;
    }

    private void insert(int index, FilePanel panel) {
        CTabItem item = new CTabItem(folder, SWT.NONE, index);
        item.setFont(tabFont);
        item.setControl(panel);
        updateTab(item);
        updateCloseButtons();
    }

    /** 현재 탭 바로 오른쪽에 새 탭을 열고 전환한다. 폴더를 열 수 없으면 false. */
    boolean openTab(Path path) {
        FilePanel panel = createPanel();
        panel.view().sort(current().list().sortColumn(), current().list().ascending());
        if (!panel.setPath(path)) {
            panel.dispose();
            return false;
        }
        int index = currentIndex() + 1;
        insert(index, panel);
        folder.setSelection(index);
        updateWatching();
        panel.focusList();
        return true;
    }

    /** 마지막 하나는 닫지 않는다. */
    void closeTab(int index) {
        if (index < 0 || count() <= 1)
            return;
        CTabItem item = folder.getItem(index);
        FilePanel panel = (FilePanel) item.getControl();
        boolean wasCurrent = index == currentIndex();
        if (wasCurrent)
            folder.setSelection(index > 0 ? index - 1 : 1);
        item.dispose();
        panel.dispose();
        updateCloseButtons();
        if (wasCurrent)
            selected();
    }

    /** +1 다음, -1 이전(끝에서 처음으로 순환) */
    void stepTab(int step) {
        folder.setSelection((currentIndex() + step + count()) % count());
        selected();
    }

    private void dragTab(Event event) {
        if (draggedTab == null || draggedTab.isDisposed() || (event.stateMask & SWT.BUTTON1) == 0)
            return;
        CTabItem over = folder.getItem(new Point(event.x, event.y));
        if (over == null || over == draggedTab)
            return;
        // 폭이 다른 탭끼리 자리를 되풀이해 바꾸지 않도록, 옮긴 뒤에도 포인터가 끌던 탭 위에 있을 때만 옮긴다.
        boolean right = folder.indexOf(over) > folder.indexOf(draggedTab);
        int width = draggedTab.getBounds().width;
        if (right ? event.x < over.getBounds().x + over.getBounds().width - width
                : event.x > over.getBounds().x + width)
            return;
        draggedTab = moveTab(folder.indexOf(draggedTab), folder.indexOf(over));
    }

    /** CTabItem은 옮길 수 없으므로 새 자리에 다시 만든다. */
    CTabItem moveTab(int from, int to) {
        CTabItem old = folder.getItem(from);
        FilePanel panel = (FilePanel) old.getControl();
        old.setControl(null);
        old.dispose();
        insert(to, panel);
        folder.setSelection(to);
        updateWatching();
        panel.focusList();
        return folder.getItem(to);
    }

    /** 저장할 폴더. 압축파일 안을 보고 있으면 그 압축파일이 있는 폴더. */
    List<String> paths() {
        return panels().stream().map(panel -> panel.realDirectory().toString()).toList();
    }

    /** 열 수 없는 폴더는 건너뛰고, 하나도 없으면 홈을 연다. */
    void restore(List<String> paths, int savedIndex) {
        int selected = 0;
        for (int i = 0; i < paths.size(); i++) {
            Path path = PathUtil.resolve(paths.get(i), PathUtil.home());
            if (!PathUtil.canOpenDirectory(path))
                continue;
            FilePanel panel = createPanel();
            panel.setPath(path);
            if (i == savedIndex)
                selected = count();
            insert(count(), panel);
        }
        if (count() == 0) {
            FilePanel panel = createPanel();
            if (!panel.setPath(PathUtil.home()))
                panel.setPath(PathUtil.home().getRoot());
            insert(0, panel);
        }
        folder.setSelection(selected);
        updateWatching();
    }

    void setActive(boolean on) {
        active = on;
        panels().forEach(panel -> panel.setActive(on));
    }

    void setShowHidden(boolean show) {
        showHidden = show;
        panels().forEach(panel -> panel.setShowHidden(show));
    }

    void setWatching(boolean on) {
        watching = on;
        updateWatching();
    }

    /** 보이는 탭만 감시한다. 가려진 탭은 다시 보일 때 새로 읽는다. */
    private void updateWatching() {
        for (FilePanel panel : panels())
            panel.setWatching(watching && panel == current());
    }

    private void updateCloseButtons() {
        for (CTabItem item : folder.getItems())
            item.setShowClose(count() > 1);
    }

    private static void updateTab(CTabItem item) {
        Path path = ((FilePanel) item.getControl()).path();
        item.setText(Dialogs.escape(PathUtil.displayName(path)));
        item.setToolTipText(Dialogs.escape(path.toString()));
    }

    // ---- FilePanel.Listener ----

    @Override
    public void activated() {
        listener.activated(this);
    }

    @Override
    public void pathChanged(FilePanel panel) {
        for (CTabItem item : folder.getItems()) {
            if (item.getControl() == panel)
                updateTab(item);
        }
    }

    @Override
    public void dropped(List<Path> sources, Path targetDirectory, boolean copy) {
        listener.dropped(sources, targetDirectory, copy);
    }
}
