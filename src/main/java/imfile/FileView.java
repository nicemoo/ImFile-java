package imfile;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.DragSource;
import org.eclipse.swt.dnd.DragSourceEvent;
import org.eclipse.swt.dnd.DragSourceListener;
import org.eclipse.swt.dnd.DropTarget;
import org.eclipse.swt.dnd.DropTargetAdapter;
import org.eclipse.swt.dnd.DropTargetEvent;
import org.eclipse.swt.dnd.FileTransfer;
import org.eclipse.swt.dnd.TransferData;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

/** Total Commander 방식의 키보드/마우스 조작을 더한 파일 목록 */
final class FileView extends Composite {
    interface Listener {
        void entryActivated(FileList.Entry entry);

        void parentRequested();

        /** 풀어 줄 선택 표시가 없을 때 Esc를 눌렀다. */
        void leaveRequested();

        void focused();

        void marksChanged();

        /** 드래그가 완전히 끝난 뒤에 불린다. */
        void dropped(List<Path> sources, Path targetDirectory, boolean copy);
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String[] TITLES = {"이름", "확장자", "크기", "수정한 날짜", "속성"};
    private static final int[] WIDTHS = {0, 9, 14, 18, PathUtil.WINDOWS ? 7 : 12}; // 숫자 글자 폭의 배수
    private static final int TYPE_AHEAD_MILLIS = 1000;

    /** 이 앱에서 시작해 지금 끌고 있는 항목. 다른 프로그램에서 온 드래그이면 null. */
    private static List<Path> dragPaths;
    /** 끌고 있는 것이 압축파일 안의 항목이면 true. 놓으면 언제나 압축을 푼다. */
    private static boolean dragFromArchive;
    /** 놓은 뒤 드래그가 끝나기를 기다리는 작업 */
    private static Runnable pendingDrop;

    private final FileList list;
    private final Theme theme;
    private final Listener listener;
    private final Label dropLabel;
    private final Table table;
    private final Font markedFont;
    private final Color markedColor;
    private int cursor;
    private int pressRow = -1; // Ctrl/Shift를 누른 채 누른 항목. 드래그가 아니면 버튼을 뗄 때 처리한다.
    private FileList.Entry pressEntry; // 왼쪽 버튼으로 누른 항목
    private Set<Path> marksBeforeClick; // 이번에 누른 버튼으로 Ctrl/Shift+클릭을 처리했으면 그 전의 표시
    private int rangeStart; // Shift+클릭 범위의 시작. Shift 없이 커서를 옮긴 마지막 자리.
    private String typed = "";
    private long typedAt;
    private boolean shift; // 끌고 온 항목 위의 Shift 상태
    private long moveSince; // Wayland: 화면 서버가 "Shift 아님"이라고 답하기 시작한 때. 0이면 Shift 중.

    FileView(Composite parent, FileList list, Theme theme, Listener listener) {
        super(parent, SWT.NONE);
        this.list = list;
        this.theme = theme;
        this.listener = listener;

        // 먼저 만든 위젯이 위에 놓인다.
        dropLabel = new Label(this, SWT.CENTER);
        dropLabel.setVisible(false);
        dropLabel.setForeground(getDisplay().getSystemColor(SWT.COLOR_WHITE));
        table = new Table(this, SWT.VIRTUAL | SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER);
        table.setHeaderVisible(true);
        markedFont = boldFont(table.getFont());
        markedColor = new Color(0xE0, 0x30, 0x30);
        dropLabel.setFont(markedFont);
        addDisposeListener(event -> markedFont.dispose());

        createColumns();
        table.addListener(SWT.SetData, event -> fill((TableItem) event.item, event.index));
        addListener(SWT.Resize, event -> layoutChildren());
        table.addListener(SWT.FocusIn, event -> listener.focused());
        table.addListener(SWT.Selection, event -> {
            if (table.getSelectionIndex() >= 0) {
                cursor = table.getSelectionIndex();
                // Wayland에서는 MouseDown보다 이 이벤트가 먼저 오므로 범위의 시작을 여기서 지킨다.
                if ((event.stateMask & SWT.SHIFT) == 0)
                    rangeStart = cursor;
            } else { // 빈 곳을 눌러도 커서는 그대로 둔다.
                getDisplay().asyncExec(() -> {
                    if (!table.isDisposed())
                        setCurrentRow(cursor);
                });
            }
        });
        // DefaultSelection은 쓰지 않는다. Enter를 handleKey()가 처리한 뒤에도 또 와서, 방금 들어간
        // 폴더의 첫 줄("..")을 열어 되돌아 나오게 된다.
        table.addListener(SWT.MouseDoubleClick, this::mouseDoubleClick);
        table.addListener(SWT.MouseDown, this::mouseDown);
        table.addListener(SWT.MouseUp, this::mouseUp);
        createDragSource();
        createDropTarget();
    }

    static Font boldFont(Font font) {
        FontData[] data = font.getFontData();
        for (FontData d : data)
            d.setStyle(d.getStyle() | SWT.BOLD);
        return new Font(font.getDevice(), data);
    }

    private void createColumns() {
        GC gc = new GC(table);
        int digit = gc.textExtent("0000000000").x / 10;
        gc.dispose();
        for (FileList.Column column : FileList.Column.values()) {
            int index = column.ordinal();
            TableColumn header = new TableColumn(table, column == FileList.Column.SIZE ? SWT.RIGHT : SWT.LEFT);
            header.setText(TITLES[index]);
            header.setWidth(WIDTHS[index] * digit);
            header.addListener(SWT.Selection, event ->
                    sort(column, column != list.sortColumn() || !list.ascending()));
        }
        showSortIndicator();
    }

    private void layoutChildren() {
        Rectangle area = getClientArea();
        table.setBounds(area);
        // 이름 열이 남는 폭을 모두 쓴다.
        int others = 0;
        for (int i = 1; i < TITLES.length; i++)
            others += table.getColumn(i).getWidth();
        int border = 2 * table.getBorderWidth();
        int scrollBar = table.getVerticalBar() == null ? 0 : table.getVerticalBar().getSize().x;
        table.getColumn(0).setWidth(Math.max(120, area.width - others - border - scrollBar));
    }

    private void fill(TableItem item, int row) {
        if (row >= list.size())
            return;
        FileList.Entry entry = list.get(row);
        item.setText(new String[] {
                entry.name(),
                entry.suffix(),
                entry.directory() ? "<DIR>" : "%,d".formatted(entry.size()),
                entry.parent() || entry.modified() == 0 ? "" : TIME.format(Instant.ofEpochMilli(entry.modified()).atZone(ZoneId.systemDefault())),
                entry.attributes()});
        item.setImage(theme.icon(entry));
        boolean marked = list.isMarked(row);
        item.setForeground(marked ? markedColor : theme.color(entry));
        item.setFont(marked ? markedFont : null);
    }

    Table table() {
        return table;
    }

    /** 목록 내용이 바뀐 뒤에 부른다. */
    void reload(int row) {
        table.setItemCount(list.size());
        table.clearAll();
        setCurrentRow(row);
    }

    void refreshMarks() {
        table.clearAll();
        listener.marksChanged();
    }

    int currentRow() {
        return Math.min(cursor, list.size() - 1);
    }

    /** 목록이 비어 있으면 null */
    FileList.Entry currentEntry() {
        return list.size() == 0 ? null : list.get(currentRow());
    }

    void setCurrentRow(int row) {
        if (list.size() == 0)
            return;
        cursor = Math.clamp(row, 0, list.size() - 1);
        rangeStart = cursor;
        table.setSelection(cursor);
    }

    void sort(FileList.Column column, boolean ascending) {
        FileList.Entry current = currentEntry();
        list.sort(column, ascending);
        showSortIndicator();
        reload(current == null || current.parent() ? 0 : list.indexOf(current.path()));
    }

    private void showSortIndicator() {
        table.setSortColumn(table.getColumn(list.sortColumn().ordinal()));
        table.setSortDirection(list.ascending() ? SWT.UP : SWT.DOWN);
    }

    private void activate() {
        FileList.Entry entry = currentEntry();
        if (entry != null)
            listener.entryActivated(entry);
    }

    // ---- 키보드 ----

    /** 처리했으면 true. 그러면 목록 위젯의 기본 동작을 막아야 한다. */
    boolean handleKey(Event event) {
        int modifiers = event.stateMask & SWT.MODIFIER_MASK;
        int row = currentRow();
        switch (event.keyCode) {
            case SWT.CR, SWT.KEYPAD_CR -> {
                if (modifiers == 0)
                    activate();
                return true;
            }
            case SWT.BS -> {
                listener.parentRequested();
                return true;
            }
            case SWT.ESC -> {
                typed = "";
                if (list.marks().isEmpty()) {
                    listener.leaveRequested();
                } else {
                    list.markAll(false);
                    refreshMarks();
                }
                return true;
            }
            case SWT.INSERT -> {
                if (modifiers == 0)
                    toggleAndMove(row, 1);
                return modifiers == 0;
            }
            case SWT.SPACE -> {
                toggleAndMove(row, 0);
                return true;
            }
            case SWT.ARROW_UP, SWT.ARROW_DOWN -> {
                if (modifiers == SWT.SHIFT)
                    toggleAndMove(row, event.keyCode == SWT.ARROW_UP ? -1 : 1);
                return modifiers == SWT.SHIFT;
            }
            default -> {
                if ((modifiers & ~SWT.SHIFT) == 0 && event.character > ' ' && event.character != SWT.DEL) {
                    typeAhead(event.character);
                    return true;
                }
                return false;
            }
        }
    }

    private void toggleAndMove(int row, int step) {
        if (row < 0)
            return;
        list.toggle(row);
        refreshMarks();
        setCurrentRow(row + step);
    }

    /** 입력한 글자로 시작하는 항목으로 간다. 같은 글자를 거듭 누르면 다음 항목으로 간다. */
    private void typeAhead(char character) {
        long now = System.currentTimeMillis();
        String key = String.valueOf(character);
        boolean repeat = now - typedAt <= TYPE_AHEAD_MILLIS && typed.equalsIgnoreCase(key);
        typed = now - typedAt > TYPE_AHEAD_MILLIS || repeat ? key : typed + key;
        typedAt = now;
        int start = currentRow() + (typed.length() == 1 ? 1 : 0);
        for (int i = 0; i < list.size(); i++) {
            int row = (start + i) % list.size();
            FileList.Entry entry = list.get(row);
            if (!entry.parent() && entry.name().regionMatches(true, 0, typed, 0, typed.length())) {
                setCurrentRow(row);
                return;
            }
        }
    }

    // ---- 마우스 ----

    private int rowAt(int x, int y) {
        TableItem item = table.getItem(new Point(x, y));
        return item == null ? -1 : table.indexOf(item);
    }

    private void mouseDown(Event event) {
        int modifiers = event.stateMask & SWT.MODIFIER_MASK;
        // Shift를 누른 채 끌기 시작할 수도 있으므로 선택은 버튼을 뗄 때 한다.
        int row = event.button == 1 ? rowAt(event.x, event.y) : -1;
        marksBeforeClick = null;
        pressEntry = row < 0 ? null : list.get(row);
        pressRow = (modifiers == SWT.CTRL || modifiers == SWT.SHIFT) ? row : -1;
    }

    private void mouseDoubleClick(Event event) {
        int row = rowAt(event.x, event.y);
        if (event.button != 1 || (event.stateMask & SWT.MODIFIER_MASK) != 0 || row < 0)
            return;
        // 목록 위젯이 이 클릭의 처리를 마치기 전에 목록을 바꾸면 새 폴더의 엉뚱한 줄이 선택된다.
        FileList.Entry entry = list.get(row);
        getDisplay().asyncExec(() -> {
            if (!isDisposed())
                listener.entryActivated(entry);
        });
    }

    private void mouseUp(Event event) {
        int row = pressRow;
        pressRow = -1;
        if (event.button != 1 || row < 0 || row >= list.size() || rowAt(event.x, event.y) != row)
            return;
        marksBeforeClick = list.marks();
        if ((event.stateMask & SWT.SHIFT) != 0)
            list.setMarked(rangeStart, row, true);
        else
            list.toggle(row);
        refreshMarks();
        setCurrentRow(row);
    }

    // ---- 끌기 ----

    private void createDragSource() {
        DragSource source = new DragSource(table, DND.DROP_COPY | DND.DROP_MOVE);
        source.setTransfer(FileTransfer.getInstance());
        source.setDragSourceEffect(null); // 기본 그림은 줄 전체라서 놓을 곳을 가린다.
        Gtk.trackDrag(table.handle);
        source.addDragListener(new DragSourceListener() {
            @Override
            public void dragStart(DragSourceEvent event) {
                pressRow = -1;
                // SWT가 버튼을 떼기 전에 MouseUp을 만들어 보내는 환경(Wine)이 있다. 그대로 두면
                // Shift+끌기가 범위 선택이 되어 끌지 않은 파일까지 옮기므로 되돌린다.
                if (marksBeforeClick != null) {
                    list.setMarks(marksBeforeClick);
                    marksBeforeClick = null;
                    refreshMarks();
                }
                // Windows는 event에 누른 곳이 아니라 이미 움직인 뒤의 위치를 준다. 그대로 쓰면
                // 옆줄의 파일을 끌게 되므로 버튼을 누를 때 기억한 항목을 쓴다.
                int row = pressEntry == null || pressEntry.parent() ? -1 : list.indexOf(pressEntry.path());
                if (row < 0) {
                    event.doit = false;
                    return;
                }
                // 표시한 항목을 끌면 표시한 것 전부, 아니면 끌고 있는 항목 하나만
                List<FileList.Entry> entries = list.isMarked(row) ? list.markedEntries() : List.of(list.get(row));
                dragPaths = entries.stream().map(FileList.Entry::path).toList();
                dragFromArchive = list.archiveFile() != null;
                source.setTransfer(dragFromArchive ? ArchiveTransfer.getInstance() : FileTransfer.getInstance());
                pendingDrop = null;
                event.image = theme.icon(list.get(row));
                setCurrentRow(row);
            }

            @Override
            public void dragSetData(DragSourceEvent event) {
                event.data = dragFromArchive ? new byte[] {1} : dragPaths.stream().map(Path::toString).toArray(String[]::new);
            }

            @Override
            public void dragFinished(DragSourceEvent event) {
                // 실제 이동/복사는 놓은 쪽이 한다. 결과와 관계없이 여기서 원본을 지우지 않는다.
                dragPaths = null;
                dragFromArchive = false;
                Gtk.dragEnded();
                Runnable drop = pendingDrop;
                pendingDrop = null;
                if (drop != null)
                    getDisplay().asyncExec(drop);
            }
        });
    }

    // ---- 놓기 ----

    private void createDropTarget() {
        // SWT의 기본 규칙(Shift=이동, Ctrl=복사)은 이 앱과 다르므로 동작은 직접 정한다.
        DropTarget target = new DropTarget(table, DND.DROP_COPY | DND.DROP_MOVE | DND.DROP_DEFAULT);
        target.setTransfer(FileTransfer.getInstance(), ArchiveTransfer.getInstance());
        target.addDropListener(new DropTargetAdapter() {
            @Override
            public void dragEnter(DropTargetEvent event) {
                moveSince = 1;
                dragOperationChanged(event);
            }

            @Override
            public void dragOperationChanged(DropTargetEvent event) {
                // SWT는 이 두 이벤트에서만 눌린 키를 알려 준다. Shift이면 MOVE, 없으면 DEFAULT.
                shift = event.detail == DND.DROP_MOVE;
                dragOver(event);
            }

            @Override
            public void dragOver(DropTargetEvent event) {
                FileView.this.dragOver(event);
            }

            @Override
            public void dragLeave(DropTargetEvent event) {
                dropLabel.setVisible(false);
            }

            @Override
            public void drop(DropTargetEvent event) {
                FileView.this.drop(event);
            }
        });
    }

    private void dragOver(DropTargetEvent event) {
        boolean files = false;
        for (TransferData type : event.dataTypes) {
            if (FileTransfer.getInstance().isSupportedType(type)) {
                event.currentDataType = type;
                files = true;
            } else if (dragFromArchive && ArchiveTransfer.getInstance().isSupportedType(type)) {
                event.currentDataType = type;
            }
        }
        FileList.Entry folder = folderUnder(event);
        event.feedback = DND.FEEDBACK_SCROLL | (folder != null ? DND.FEEDBACK_SELECT : 0);
        Path target = folder == null ? list.path() : folder.path();
        // 다른 프로그램의 파일 이름은 놓기 전에는 알 수 없으므로 놓을 때 검사한다.
        if (isInArchive(target) || (dragPaths == null ? !files : !canDrop(dragPaths, target))) {
            event.detail = DND.DROP_NONE;
            event.feedback = DND.FEEDBACK_SCROLL;
            dropLabel.setVisible(false);
            return;
        }
        boolean copy = isCopy(event);
        showDropLabel(table.toControl(event.x, event.y), copy);
        // Wayland의 화면 서버는 우리가 복사를 원한다고 해도 Shift를 누르면 이동을 고른다.
        // 늘 복사라고 답하고 서버가 고른 결과를 읽으면 Shift 상태를 알 수 있다.
        boolean answerCopy = copy || dragPaths != null && Gtk.isWayland();
        event.detail = answerCopy ? DND.DROP_COPY : DND.DROP_MOVE;
        // GTK는 Shift를 누르면 이동만, Ctrl을 누르면 복사만 허용한다. 허용되지 않는 답을 하면
        // 놓을 수 없으므로 허용된 것으로 답한다. 실제 동작은 copy가 정한다.
        if ((event.operations & event.detail) == 0)
            event.detail = event.operations & (DND.DROP_COPY | DND.DROP_MOVE);
    }

    /** 기본은 이동, Shift는 복사. 보낸 쪽이 이동을 허용하지 않으면 복사한다. */
    private boolean isCopy(DropTargetEvent event) {
        if (dragFromArchive) // 압축파일의 내용은 바꾸지 않는다.
            return true;
        if (dragPaths == null && ((event.operations & DND.DROP_MOVE) == 0 || Gtk.isWayland()))
            return true; // Wayland에서는 다른 프로그램이 시작한 드래그의 Shift를 알 수 없다.
        if (!Gtk.isWayland())
            return shift;
        // Shift 중에도 움직일 때마다 복사 신호가 잠깐씩 섞여 오므로, 잠시 유지될 때만 뗀 것으로 본다.
        long now = System.currentTimeMillis();
        if (Gtk.selectedDragAction() == Gtk.ACTION_MOVE)
            moveSince = 0;
        else if (moveSince == 0)
            moveSince = now;
        return moveSince == 0 || now - moveSince < 100;
    }

    /** 포인터 아래의 폴더(".." 포함). 없으면 null이고 지금 폴더가 대상이다. */
    private FileList.Entry folderUnder(DropTargetEvent event) {
        if (!(event.item instanceof TableItem item))
            return null;
        int row = table.indexOf(item);
        return row >= 0 && row < list.size() && list.get(row).directory() ? list.get(row) : null;
    }

    /** 압축파일에는 넣을 수 없다. 압축파일의 첫 화면에 있는 ".."은 실제 폴더이다. */
    private boolean isInArchive(Path target) {
        return list.archiveFile() != null && target.startsWith(list.archiveFile());
    }

    /** 하나라도 옮길 것이 있어야 하고, 폴더를 자기 자신 안에 놓을 수는 없다. */
    static boolean canDrop(List<Path> sources, Path target) {
        return sources.stream().noneMatch(target::startsWith)
                && sources.stream().anyMatch(source -> !target.equals(source.getParent()));
    }

    private void drop(DropTargetEvent event) {
        dropLabel.setVisible(false);
        FileList.Entry folder = folderUnder(event);
        Path target = folder == null ? list.path() : folder.path();
        boolean own = dragPaths != null;
        List<Path> sources = new ArrayList<>();
        if (own)
            sources.addAll(dragPaths);
        else if (event.data instanceof String[] names) {
            for (String name : names)
                sources.add(Path.of(name).normalize());
        }
        if (sources.isEmpty() || isInArchive(target) || !canDrop(sources, target)) {
            event.detail = DND.DROP_NONE;
            return;
        }
        boolean copy = isCopy(event);
        // 다른 프로그램에 "이동"이라고 답하면 우리가 옮기기 전에 원본을 지울 수 있다.
        event.detail = event.operations & DND.DROP_COPY;

        if (!own) {
            getDisplay().asyncExec(() -> deliver(sources, target, copy));
        } else if (Gtk.isWayland()) {
            // 놓으면 키보드 포커스와 함께 실제 Shift 상태가 돌아오므로 그때 다시 확인한다.
            pendingDrop = () -> getDisplay().timerExec(20, () -> deliver(sources, target, Gtk.isShiftPressed()));
        } else {
            pendingDrop = () -> deliver(sources, target, copy);
        }
    }

    private void deliver(List<Path> sources, Path target, boolean copy) {
        if (!isDisposed())
            listener.dropped(sources, target, copy);
    }

    private void showDropLabel(Point pointer, boolean copy) {
        String text = copy ? "Copy" : "Move";
        if (!text.equals(dropLabel.getText())) {
            dropLabel.setText(text);
            dropLabel.setBackground(copy ? new Color(0x2E, 0x7D, 0x32) : new Color(0x15, 0x65, 0xC0));
        }
        Point size = dropLabel.computeSize(SWT.DEFAULT, SWT.DEFAULT);
        size.x += 14;
        size.y += 4;
        // 끌고 있는 아이콘의 오른쪽에 두고, 자리가 없으면 포인터 왼쪽으로 옮긴다.
        Rectangle area = getClientArea();
        int x = pointer.x + 28;
        if (x + size.x > area.width)
            x = pointer.x - size.x - 10;
        int y = Math.min(pointer.y + 8, area.height - size.y);
        dropLabel.setBounds(x, y, size.x, size.y);
        dropLabel.setVisible(true);
    }

    /** 끌고 있을 때 포인터 옆에 보이는 글자. 보이지 않으면 빈 문자열(시험용). */
    String visibleDropLabel() {
        return dropLabel.getVisible() ? dropLabel.getText() : "";
    }
}
