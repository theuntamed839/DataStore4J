package io.github.theuntamed839.datastore4j.crash;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;

import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * An in-memory file system (JIMFS underneath) that can simulate a crash, for crash-safety tests (plan 02, PR A).
 *
 * <p>Every <em>mutating</em> operation is counted: channel writes, {@code force}, truncate, creating a file or
 * directory, move and delete. {@link #crashAtOperation(long)} makes the Nth one the crash point. That operation doesn't
 * take effect (except that a write may be torn, see {@link #withTornWrites()}), it throws {@link SimulatedCrashException},
 * and from then on <em>every</em> operation, reads included, throws: the process is dead.
 *
 * <p>{@link #survivingFileSystem(Mode)} then builds a new, independent file system holding what a real disk would
 * still have after the crash, which a test opens the database on:
 * <ul>
 *   <li>{@link Mode#PROCESS_CRASH}: the process died but the OS kept running. Every byte that was written survives.
 *   <li>{@link Mode#POWER_LOSS}: the machine lost power. A file keeps the content it had at its last {@code force};
 *       of what was appended after that, a random prefix survives (possibly nothing, possibly all of it). A file
 *       that was never forced keeps a random prefix of its content.
 * </ul>
 *
 * <p>Limitation: directory entries (create, move, delete) are treated as durable at once, as if every directory
 * change were followed by a directory fsync. Modelling unsynced directory entries comes with the manifest work.
 */
public final class CrashFs implements Closeable {

    /** What kind of crash {@link #survivingFileSystem(Mode)} models. */
    public enum Mode { PROCESS_CRASH, POWER_LOSS }

    private final FileSystem base = Jimfs.newFileSystem(Configuration.unix());
    private final CrashFsFileSystem fileSystem;
    private final Random random;
    private final AtomicLong mutations = new AtomicLong();
    private final Map<String, byte[]> contentAtLastForce = new ConcurrentHashMap<>();
    private final List<String> mutationLog = Collections.synchronizedList(new ArrayList<>());
    private volatile long crashAt = Long.MAX_VALUE;
    private volatile boolean crashed;
    private volatile boolean tornWrites;

    public CrashFs(long seed) {
        this.random = new Random(seed);
        this.fileSystem = new CrashFsFileSystem(new CrashFsProvider(this), base);
    }

    /** A path on the crashable file system, for example {@code getPath("/db")}. */
    public Path getPath(String first, String... more) {
        return fileSystem.getPath(first, more);
    }

    /** Makes the {@code n}th mutating operation (counted from 1, since this file system was created) crash. */
    public CrashFs crashAtOperation(long n) {
        if (n < 1) {
            throw new IllegalArgumentException("Operations are counted from 1");
        }
        this.crashAt = n;
        return this;
    }

    /** A write that hits the crash point writes a random prefix of its bytes before crashing. */
    public CrashFs withTornWrites() {
        this.tornWrites = true;
        return this;
    }

    /** Crashes now, between operations. */
    public void crashNow() {
        crashed = true;
    }

    public boolean hasCrashed() {
        return crashed;
    }

    /** Mutating operations so far, including the one that crashed. */
    public long mutationCount() {
        return mutations.get();
    }

    /**
     * What each mutating operation was, in order (index 0 is operation 1): for example
     * {@code "write /db/DATASTORE4J/Logs/LOG_PREFIX-1"} or {@code "move /a -> /b"}. Lets a test aim crashes at
     * particular kinds of operation.
     */
    public List<String> mutationLog() {
        synchronized (mutationLog) {
            return List.copyOf(mutationLog);
        }
    }

    /**
     * Counts a mutating operation. Returns true if it is the crash point: the file system is then crashed, and the
     * caller must throw {@link SimulatedCrashException} (after a torn partial effect, for a write).
     */
    boolean countMutation(String what) throws SimulatedCrashException {
        checkNotCrashed();
        long n;
        synchronized (mutationLog) {
            n = mutations.incrementAndGet();
            mutationLog.add(what);
        }
        if (n >= crashAt) {
            crashed = true;
            return true;
        }
        return false;
    }

    /** Counts a mutating operation and throws if it is the crash point. */
    void mutation(String what) throws SimulatedCrashException {
        if (countMutation(what)) {
            throw new SimulatedCrashException();
        }
    }

    void checkNotCrashed() throws SimulatedCrashException {
        if (crashed) {
            throw new SimulatedCrashException();
        }
    }

    boolean tornWrites() {
        return tornWrites;
    }

    synchronized int randomBelow(int bound) {
        return bound <= 0 ? 0 : random.nextInt(bound);
    }

    /** Called after a successful force: what the file holds now survives a power loss. */
    void forced(Path basePath) {
        try {
            contentAtLastForce.put(key(basePath), Files.readAllBytes(basePath));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void created(Path basePath) {
        contentAtLastForce.remove(key(basePath));
    }

    void deleted(Path basePath) {
        contentAtLastForce.remove(key(basePath));
    }

    void moved(Path baseSource, Path baseTarget) {
        byte[] forced = contentAtLastForce.remove(key(baseSource));
        if (forced == null) {
            contentAtLastForce.remove(key(baseTarget));
        } else {
            contentAtLastForce.put(key(baseTarget), forced);
        }
    }

    private static String key(Path basePath) {
        return basePath.toAbsolutePath().normalize().toString();
    }

    /**
     * A new, independent in-memory file system with what survives the crash in the given mode. Paths keep their
     * names, so a test reopens the database at the same path string on the returned file system. Call it after the
     * crash; the caller closes the returned file system.
     */
    public FileSystem survivingFileSystem(Mode mode) throws IOException {
        crashed = true; // nothing may change the files while they are copied
        FileSystem copy = Jimfs.newFileSystem(Configuration.unix());
        List<Path> all;
        try (Stream<Path> walk = Files.walk(base.getPath("/"))) {
            all = walk.toList();
        }
        for (Path source : all) {
            Path target = copy.getPath(source.toString());
            if (Files.isDirectory(source)) {
                Files.createDirectories(target);
            } else {
                Files.write(target, surviving(source, mode));
            }
        }
        return copy;
    }

    private byte[] surviving(Path basePath, Mode mode) throws IOException {
        byte[] current = Files.readAllBytes(basePath);
        if (mode == Mode.PROCESS_CRASH) {
            return current;
        }
        byte[] forced = contentAtLastForce.getOrDefault(key(basePath), new byte[0]);
        boolean appendedAfterForce = current.length >= forced.length
                && Arrays.equals(current, 0, forced.length, forced, 0, forced.length);
        if (!appendedAfterForce) {
            return forced; // rewritten after the last force: keep the forced content
        }
        int unforced = current.length - forced.length;
        return Arrays.copyOf(current, forced.length + randomBelow(unforced + 1));
    }

    @Override
    public void close() throws IOException {
        base.close();
    }
}
