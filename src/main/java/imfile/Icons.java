package imfile;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntFunction;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageDataProvider;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Display;

/** 목록에 쓰는 16px 아이콘. 확장자마다 한 번만 만들어 앱이 끝날 때까지 쓴다. */
final class Icons {
    private static final int SIZE = 16;

    private final Display display;
    private final Map<String, Image> images = new HashMap<>();

    Icons(Display display) {
        this.display = display;
        display.disposeExec(() -> images.values().forEach(Image::dispose));
    }

    Image get(FileList.Entry entry) {
        if (entry.parent())
            return images.computeIfAbsent("..", key -> create(Icons::drawUp));
        if (entry.directory())
            return images.computeIfAbsent("/", key -> create(size -> {
                ImageData data = Gtk.fileIcon("", true, size);
                return data != null ? data : drawFolder(size);
            }));
        String suffix = entry.suffix().toLowerCase(Locale.ROOT);
        return images.computeIfAbsent("." + suffix, key -> create(size -> {
            ImageData data = PathUtil.WINDOWS ? programIcon(key) : Gtk.fileIcon("x" + key, false, size);
            return data == null ? drawFile(size) : data.width == size ? data : data.scaledTo(size, size);
        }));
    }

    private Image create(IntFunction<ImageData> source) {
        return new Image(display, (ImageDataProvider) zoom -> source.apply(SIZE * zoom / 100));
    }

    private static ImageData programIcon(String extension) {
        Program program = Program.findProgram(extension);
        return program == null ? null : program.getImageData();
    }

    // ---- 운영체제의 아이콘을 얻지 못할 때 쓰는 단순한 그림(16x16 좌표) ----

    private static ImageData drawFolder(int size) {
        ImageData data = transparent(size);
        fill(data, 1, 3, 7, 5, 0xD9A520);
        fill(data, 1, 5, 15, 14, 0xF5C542);
        fill(data, 1, 5, 15, 6, 0xD9A520);
        return data;
    }

    private static ImageData drawFile(int size) {
        ImageData data = transparent(size);
        fill(data, 3, 1, 13, 15, 0x8A8A8A);
        fill(data, 4, 2, 12, 14, 0xFFFFFF);
        for (int y = 4; y < 13; y += 2)
            fill(data, 5, y, 11, y + 1, 0xB0B0B0);
        return data;
    }

    private static ImageData drawUp(int size) {
        ImageData data = transparent(size);
        for (int i = 0; i < 5; i++)
            fill(data, 7 - i, 3 + i, 9 + i, 4 + i, 0x3D7DCA);
        fill(data, 7, 8, 9, 14, 0x3D7DCA);
        return data;
    }

    private static ImageData transparent(int size) {
        ImageData data = new ImageData(size, size, 24, new PaletteData(0xFF0000, 0xFF00, 0xFF));
        data.alphaData = new byte[size * size];
        return data;
    }

    private static void fill(ImageData data, int left, int top, int right, int bottom, int color) {
        for (int y = top * data.height / 16; y < bottom * data.height / 16; y++) {
            for (int x = left * data.width / 16; x < right * data.width / 16; x++) {
                data.setPixel(x, y, color);
                data.setAlpha(x, y, 255);
            }
        }
    }
}
