package imfile;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Display;

/** 목록의 한 줄을 그리는 데 쓰는 아이콘과 확장자별 색 */
final class Theme {
    private final Icons icons;
    private final Map<String, Color> colors = new HashMap<>();

    Theme(Display display, Map<String, Integer> extensionColors) {
        icons = new Icons(display);
        extensionColors.forEach((extension, rgb) ->
                colors.put(extension, new Color(new RGB(rgb >> 16, rgb >> 8 & 0xFF, rgb & 0xFF))));
    }

    Image icon(FileList.Entry entry) {
        return icons.get(entry);
    }

    /** 정한 색이 없으면 null(기본 글자색) */
    Color color(FileList.Entry entry) {
        return entry.directory() ? null : colors.get(entry.suffix().toLowerCase(Locale.ROOT));
    }
}
