package imfile;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;

/**
 * SWT가 제공하지 않는 GTK 기능(파일 아이콘 테마, Wayland의 드래그 상태). Linux 전용이며 UI
 * 스레드에서만 부른다. GTK를 부를 수 없으면 "알 수 없음"으로 답하고 앱은 계속 동작한다.
 */
final class Gtk {
    static final int ACTION_COPY = 1 << 1;
    static final int ACTION_MOVE = 1 << 2;

    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;
    private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG; // 포인터도 long으로 주고받는다.

    private static Gtk instance;
    private static boolean loaded;
    private static long dragContext;

    private final MethodHandle displayGetDefault;
    private final MethodHandle keymapGetForDisplay;
    private final MethodHandle keymapGetModifierState;
    private final MethodHandle contextGetSelectedAction;
    private final MethodHandle signalConnectData;
    private final MethodHandle objectUnref;
    private final MethodHandle free;
    private final MethodHandle contentTypeGuess;
    private final MethodHandle contentTypeGetIcon;
    private final MethodHandle iconThemeGetDefault;
    private final MethodHandle iconThemeLookupByGicon;
    private final MethodHandle iconInfoLoadIcon;
    private final MethodHandle pixbufGetPixels;
    private final MethodHandle pixbufGetWidth;
    private final MethodHandle pixbufGetHeight;
    private final MethodHandle pixbufGetRowstride;
    private final MethodHandle pixbufGetHasAlpha;
    private final MemorySegment dragBeginCallback;
    private final boolean wayland;

    private Gtk() throws Throwable {
        SymbolLookup libraries = library("libgtk-3.so.0").or(library("libgdk-3.so.0"))
                .or(library("libgobject-2.0.so.0")).or(library("libgio-2.0.so.0"))
                .or(library("libglib-2.0.so.0")).or(library("libgdk_pixbuf-2.0.so.0"));
        displayGetDefault = function(libraries, "gdk_display_get_default", LONG);
        keymapGetForDisplay = function(libraries, "gdk_keymap_get_for_display", LONG, LONG);
        keymapGetModifierState = function(libraries, "gdk_keymap_get_modifier_state", INT, LONG);
        contextGetSelectedAction = function(libraries, "gdk_drag_context_get_selected_action", INT, LONG);
        signalConnectData = function(libraries, "g_signal_connect_data", LONG, LONG, ValueLayout.ADDRESS,
                ValueLayout.ADDRESS, LONG, LONG, INT);
        objectUnref = Linker.nativeLinker().downcallHandle(libraries.findOrThrow("g_object_unref"),
                FunctionDescriptor.ofVoid(LONG));
        free = Linker.nativeLinker().downcallHandle(libraries.findOrThrow("g_free"), FunctionDescriptor.ofVoid(LONG));
        contentTypeGuess = function(libraries, "g_content_type_guess", LONG, ValueLayout.ADDRESS, LONG, LONG, LONG);
        contentTypeGetIcon = function(libraries, "g_content_type_get_icon", LONG, LONG);
        iconThemeGetDefault = function(libraries, "gtk_icon_theme_get_default", LONG);
        iconThemeLookupByGicon =
                function(libraries, "gtk_icon_theme_lookup_by_gicon", LONG, LONG, LONG, INT, INT);
        iconInfoLoadIcon = function(libraries, "gtk_icon_info_load_icon", LONG, LONG, LONG);
        pixbufGetPixels = function(libraries, "gdk_pixbuf_get_pixels", LONG, LONG);
        pixbufGetWidth = function(libraries, "gdk_pixbuf_get_width", INT, LONG);
        pixbufGetHeight = function(libraries, "gdk_pixbuf_get_height", INT, LONG);
        pixbufGetRowstride = function(libraries, "gdk_pixbuf_get_rowstride", INT, LONG);
        pixbufGetHasAlpha = function(libraries, "gdk_pixbuf_get_has_alpha", INT, LONG);
        dragBeginCallback = Linker.nativeLinker().upcallStub(
                MethodHandles.lookup().findStatic(Gtk.class, "dragBegin",
                        MethodType.methodType(void.class, long.class, long.class, long.class)),
                FunctionDescriptor.ofVoid(LONG, LONG, LONG), Arena.global());

        MethodHandle typeName = function(libraries, "g_type_name_from_instance", LONG, LONG);
        long display = (long) displayGetDefault.invokeExact();
        wayland = display != 0 && string((long) typeName.invokeExact(display)).contains("Wayland");
    }

    private static SymbolLookup library(String name) {
        return SymbolLookup.libraryLookup(name, Arena.global());
    }

    private static MethodHandle function(SymbolLookup libraries, String name, ValueLayout result,
                                         ValueLayout... parameters) {
        return Linker.nativeLinker().downcallHandle(libraries.findOrThrow(name),
                FunctionDescriptor.of(result, parameters));
    }

    private static String string(long address) {
        return address == 0 ? "" : MemorySegment.ofAddress(address).reinterpret(1024).getString(0);
    }

    /** Display를 만든 뒤에 부를 것. 쓸 수 없으면 null. */
    private static Gtk get() {
        if (!loaded) {
            loaded = true;
            if (!PathUtil.WINDOWS) {
                try {
                    instance = new Gtk();
                } catch (Throwable e) {
                    System.err.println("GTK 기능 일부를 쓸 수 없습니다: " + e);
                }
            }
        }
        return instance;
    }

    /**
     * Wayland(GNOME)는 드래그하는 동안 키보드 상태를 앱에 보내지 않아서 SWT가 알려 주는
     * Shift 상태는 끌기 시작할 때의 값에 멈춰 있다.
     */
    static boolean isWayland() {
        return get() != null && get().wayland;
    }

    static boolean isShiftPressed() {
        try {
            long keymap = (long) get().keymapGetForDisplay.invokeExact((long) get().displayGetDefault.invokeExact());
            return ((int) get().keymapGetModifierState.invokeExact(keymap) & 1) != 0;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /** 이 위젯에서 시작하는 드래그를 지켜본다. */
    static void trackDrag(long widget) {
        if (get() == null)
            return;
        try (Arena arena = Arena.ofConfined()) {
            long id = (long) get().signalConnectData.invokeExact(widget, arena.allocateFrom("drag-begin"),
                    get().dragBeginCallback, 0L, 0L, 0);
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    private static void dragBegin(long widget, long context, long data) {
        dragContext = context;
    }

    static void dragEnded() {
        dragContext = 0;
    }

    /** 지금 끌고 있는 동작으로 화면 서버가 고른 것(ACTION_*). 모르면 0. */
    static int selectedDragAction() {
        if (get() == null || dragContext == 0)
            return 0;
        try {
            return (int) get().contextGetSelectedAction.invokeExact(dragContext);
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /** 아이콘 테마의 파일 종류 아이콘. 파일 내용은 읽지 않고 이름으로만 판단한다. 없으면 null. */
    static ImageData fileIcon(String fileName, boolean directory, int size) {
        Gtk gtk = get();
        if (gtk == null)
            return null;
        final int FORCE_SIZE = 1 << 4;
        try (Arena arena = Arena.ofConfined()) {
            long contentType = directory ? 0
                    : (long) gtk.contentTypeGuess.invokeExact(arena.allocateFrom(fileName), 0L, 0L, 0L);
            long icon = (long) gtk.contentTypeGetIcon.invokeExact(
                    directory ? arena.allocateFrom("inode/directory").address() : contentType);
            gtk.free.invokeExact(contentType);
            if (icon == 0)
                return null;
            long info = (long) gtk.iconThemeLookupByGicon.invokeExact((long) gtk.iconThemeGetDefault.invokeExact(),
                    icon, size, FORCE_SIZE);
            gtk.objectUnref.invokeExact(icon);
            if (info == 0)
                return null;
            long pixbuf = (long) gtk.iconInfoLoadIcon.invokeExact(info, 0L);
            gtk.objectUnref.invokeExact(info);
            if (pixbuf == 0)
                return null;
            try {
                return gtk.toImageData(pixbuf);
            } finally {
                gtk.objectUnref.invokeExact(pixbuf);
            }
        } catch (Throwable e) {
            return null;
        }
    }

    private ImageData toImageData(long pixbuf) throws Throwable {
        int width = (int) pixbufGetWidth.invokeExact(pixbuf);
        int height = (int) pixbufGetHeight.invokeExact(pixbuf);
        int stride = (int) pixbufGetRowstride.invokeExact(pixbuf);
        boolean alpha = (int) pixbufGetHasAlpha.invokeExact(pixbuf) != 0;
        int channels = alpha ? 4 : 3;
        MemorySegment pixels = MemorySegment.ofAddress((long) pixbufGetPixels.invokeExact(pixbuf))
                .reinterpret((long) stride * (height - 1) + (long) width * channels);
        ImageData data = new ImageData(width, height, 24, new PaletteData(0xFF0000, 0xFF00, 0xFF));
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                long at = (long) y * stride + (long) x * channels;
                int red = pixels.get(ValueLayout.JAVA_BYTE, at) & 0xFF;
                int green = pixels.get(ValueLayout.JAVA_BYTE, at + 1) & 0xFF;
                int blue = pixels.get(ValueLayout.JAVA_BYTE, at + 2) & 0xFF;
                data.setPixel(x, y, red << 16 | green << 8 | blue);
                data.setAlpha(x, y, alpha ? pixels.get(ValueLayout.JAVA_BYTE, at + 3) & 0xFF : 255);
            }
        }
        return data;
    }
}
