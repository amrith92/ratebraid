package io.ratebraid.core;
import static java.nio.file.StandardOpenOption.*;

import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;

/** Trusted local filesystem. No automatic recovery, rollback or recycling. */
final class FenceLock implements AutoCloseable {
    private static final java.util.Set<Path> OPEN = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Path path;
    private final FileChannel f;
    private final FileLock held;
    private long generation;
    FenceLock(Path path) throws Exception {
        this.path = path.toAbsolutePath().getParent().toRealPath().resolve(path.getFileName());
        if (!OPEN.add(this.path))
            throw new IllegalStateException("already open");
        boolean fresh = true;
        FileChannel ch = null;
        try {
            try {
                ch = FileChannel.open(this.path, CREATE_NEW, READ, WRITE, LinkOption.NOFOLLOW_LINKS);
            } catch (FileAlreadyExistsException existing) {
                fresh = false;
                ch = FileChannel.open(this.path, READ, WRITE, LinkOption.NOFOLLOW_LINKS);
            }
            f = ch;
        } catch (Exception e) {
            OPEN.remove(this.path);
            throw e;
        }
        try {
            held = f.tryLock();
            if (held == null)
                throw new IllegalStateException("duplicate owner");
            if (!fresh) {
                var buf = ByteBuffer.allocate(16);
                if (f.size() != 16 || f.read(buf, 0) != 16)
                    throw new IllegalStateException("torn");
                buf.flip();
                generation = buf.getLong();
                if (generation <= 0 || buf.getLong() != ~generation)
                    throw new IllegalStateException("corrupt");
            }
        } catch (Exception e) {
            f.close();
            OPEN.remove(this.path);
            throw e;
        }
    }
    void install(long g) throws Exception {
        if (!held.isValid() || g <= generation)
            throw new IllegalStateException("generation reuse");
        var b = ByteBuffer.allocate(16).putLong(g).putLong(~g).flip();
        if (f.write(b, 0) != 16)
            throw new IllegalStateException("short write");
        f.force(true);
        try (var parent = FileChannel.open(path.getParent(), READ)) {
            parent.force(true);
        }
        generation = g;
    }
    public synchronized void close() throws java.io.IOException {
        if (f.isOpen()) {
            f.close();
            OPEN.remove(path);
        }
    }
}
