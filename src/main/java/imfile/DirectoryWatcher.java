package imfile;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;

/** 폴더 하나의 변화를 알려 준다. close()하면 운영체제의 감시 핸들도 놓는다. */
final class DirectoryWatcher implements AutoCloseable {
    private final WatchService service;

    /** listener는 감시 스레드에서 불린다. */
    DirectoryWatcher(Path directory, Runnable listener) throws IOException {
        service = directory.getFileSystem().newWatchService();
        try {
            directory.register(service, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_DELETE,
                    StandardWatchEventKinds.ENTRY_MODIFY);
        } catch (IOException e) {
            service.close();
            throw e;
        }
        Thread thread = new Thread(() -> watch(listener), "directory-watcher");
        thread.setDaemon(true);
        thread.start();
    }

    private void watch(Runnable listener) {
        try {
            while (true) {
                WatchKey key = service.take();
                key.pollEvents();
                listener.run();
                if (!key.reset()) // 폴더가 없어졌다.
                    return;
            }
        } catch (ClosedWatchServiceException | InterruptedException e) {
            // 감시 끝
        }
    }

    @Override
    public void close() {
        try {
            service.close();
        } catch (IOException e) {
            // 더 할 수 있는 일이 없다.
        }
    }
}
