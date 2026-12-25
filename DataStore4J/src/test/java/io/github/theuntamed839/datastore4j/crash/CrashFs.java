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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * An in-memory file system (JIMFS underneath) that can simulate a crash, for crash-safety tests (plan 02, PR A).
 *
 * <p>Every <em>mutating</em> operation is counted: channel writes, {@code force}, truncate, creating a file or
 * directory, move and delete. {@link #crashAtOperation(long)} makes the Nth one the crash point, and
 * {@link #crashAtMatching(Predicate, long)} makes the Kth matching one the crash point. That operation doesn't
 * take effect (except that a write may be torn, see {@link #withTornWrites()}), it throws {@link SimulatedCrashException},
 * and from then on <em>every</em> operation, reads included, throws: the process is dead.
 *
 * <p>{@link #survivingFileSystem(Mode)} then builds a new, independent file system holding what a real disk would
 * still have after the crash, which a test opens the database on:
 * <ul>
 *   <li>{@link Mode#PROCESS_CRASH}: the process died but the OS kept running. Every byte that was written survives.
 *   <li>{@link Mode#POWER_LOSS}: the machine lost power. If a file only grew since its last {@code force}, it keeps
 *       the forced bytes plus a random prefix of what was appended (possibly nothing, possibly all of it). If it
 *       was rewritten or truncated since its last {@code force}, it randomly keeps the forced content, becomes empty,
 *       or keeps a random prefix of the current content. A file that was never forced keeps a random prefix of its
 *       content.
 * </ul>
 *
 * <p>Limitation: directory entries (create, move, delete) are treated as durable at once, as if every directory
 * change were followed by a directory fsync. Modelling unsynced directory entries comes with the manifest work.
 */
public final class CrashFs implements Closeable {

    /** What kind of crash {@link #survivingFileSystem(Mode)} models. */
    public enum Mode { PROCESS_CRASH, POWER_LOSS }

    @FunctionalInterface
    interface IoRunnable {
        void run() throws IOException;
    }

    @FunctionalInterface
    interface IoCallable<T> {
        T call() throws IOException;
    }

    private final FileSystem base = Jimfs.newFileSystem(Configuration.unix());
    private final CrashFsFileSystem fileSystem;
    private final Random random;
    private final AtomicLong mutations = new AtomicLong();
    private final Map<String, byte[]> contentAtLastForce = new ConcurrentHashMap<>();
    private final List<String> mutationLog = Collections.synchronizedList(new ArrayList<>());
    private final Set<CrashFsChannel> openChannels = new HashSet<>();
    // Mutations hold the read lock; survivingFileSystem holds the write lock so it never copies mid-mutation.
    // Lock order: mutationLock -> (mutationLog | openChannels).
    private final ReentrantReadWriteLock mutationLock = new ReentrantReadWriteLock();
    private volatile long crashAt = Long.MAX_VALUE;
    private volatile Predicate<String> crashMatcher;
    private volatile long crashMatchTarget = Long.MAX_VALUE;
    private long matchedMutations; // guarded by mutationLog
    private volatile String crashedOperation;
    private volatile boolean crashed;
    private volatile boolean tornWrites;

    public CrashFs(long seed) {
        // Scrambled: java.util.Random's first draws barely differ between nearby seeds (for seeds 0-99, the first
        // nextInt(4) is always 2), so sequential test seeds would all make the same choices.
        this.random = new Random(new SplittableRandom(seed).nextLong());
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
        synchronized (mutationLog) {
            this.crashMatcher = null;
            this.crashMatchTarget = Long.MAX_VALUE;
            this.matchedMutations = 0;
            this.crashAt = n;
        }
        return this;
    }

    /**
     * Makes the {@code k}th mutating operation (counted from 1) whose label matches {@code matcher} crash.
     * Replaces any previously configured {@link #crashAtOperation(long)} or matcher target.
     */
    public CrashFs crashAtMatching(Predicate<String> matcher, long k) {
        if (matcher == null) {
            throw new IllegalArgumentException("Matcher must not be null");
        }
        if (k < 1) {
            throw new IllegalArgumentException("Matches are counted from 1");
        }
        synchronized (mutationLog) {
            this.crashAt = Long.MAX_VALUE;
            this.crashMatcher = matcher;
            this.crashMatchTarget = k;
            this.matchedMutations = 0;
        }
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

    /**
     * Label of the mutating operation that actually triggered the crash, or {@code null} if no operation has
     * crashed (including when {@link #crashNow()} ended the run).
     */
    public String crashedOperation() {
        return crashedOperation;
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
     * Counts a mutating operation and runs it while holding {@link #mutationLock}'s read lock, so
     * {@link #survivingFileSystem(Mode)} cannot copy a file mid-mutation. If this operation is the crash point,
     * runs {@code onCrash} (if non-null, e.g. a torn write) under the same lock, then throws
     * {@link SimulatedCrashException}.
     */
    /** Runs {@code action} holding the mutation read lock (reentrant, so it may call runMutation). */
    <T> T underMutationLock(IoCallable<T> action) throws IOException {
        mutationLock.readLock().lock();
        try {
            return action.call();
        } finally {
            mutationLock.readLock().unlock();
        }
    }

    <T> T runMutation(String what, IoCallable<T> action, IoRunnable onCrash) throws IOException {
        mutationLock.readLock().lock();
        try {
            if (countMutationLocked(what)) {
                if (onCrash != null) {
                    onCrash.run();
                }
                throw new SimulatedCrashException();
            }
            return action.call();
        } finally {
            mutationLock.readLock().unlock();
        }
    }

    void runMutation(String what, IoRunnable action) throws IOException {
        runMutation(what, () -> {
            action.run();
            return null;
        }, null);
    }

    /** Counts a mutating operation and throws if it is the crash point. */
    void mutation(String what) throws SimulatedCrashException {
        mutationLock.readLock().lock();
        try {
            if (countMutationLocked(what)) {
                throw new SimulatedCrashException();
            }
        } finally {
            mutationLock.readLock().unlock();
        }
    }

    void moveFile(Path baseSource, Path baseTarget, IoRunnable moveAction) throws IOException {
        runMutation("move " + baseSource + " -> " + baseTarget, () -> {
            synchronized (openChannels) {
                moveAction.run();
                moved(baseSource, baseTarget);
            }
        });
    }

    void deleteFile(Path basePath, IoRunnable deleteAction) throws IOException {
        runMutation("delete " + basePath, () -> {
            synchronized (openChannels) {
                deleteAction.run();
                deleted(basePath);
            }
        });
    }

    /** Counts a mutating operation. Caller must hold {@link #mutationLock}'s read lock. */
    private boolean countMutationLocked(String what) throws SimulatedCrashException {
        checkNotCrashed();
        synchronized (mutationLog) {
            checkNotCrashed();
            long n = mutations.incrementAndGet();
            mutationLog.add(what);
            boolean shouldCrash = n >= crashAt;
            if (!shouldCrash && crashMatcher != null && crashMatcher.test(what)) {
                matchedMutations++;
                shouldCrash = matchedMutations >= crashMatchTarget;
            }
            if (shouldCrash) {
                crashed = true;
                crashedOperation = what;
                return true;
            }
        }
        return false;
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

    void trackChannel(CrashFsChannel channel) {
        synchronized (openChannels) {
            openChannels.add(channel);
        }
    }

    void untrackChannel(CrashFsChannel channel) {
        synchronized (openChannels) {
            openChannels.remove(channel);
        }
    }

    /** Called after a successful force: what the file holds now survives a power loss. */
    void forced(CrashFsChannel channel) {
        synchronized (openChannels) {
            if (channel.isUnlinked()) {
                return;
            }
            Path basePath = channel.currentPath();
            try {
                contentAtLastForce.put(key(basePath), Files.readAllBytes(basePath));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    void created(Path basePath) {
        contentAtLastForce.remove(key(basePath));
    }

    void deleted(Path basePath) {
        Path norm = basePath.toAbsolutePath().normalize();
        contentAtLastForce.remove(norm.toString());
        synchronized (openChannels) {
            for (CrashFsChannel channel : openChannels) {
                if (!channel.isUnlinked() && channel.currentPath().toAbsolutePath().normalize().equals(norm)) {
                    channel.markUnlinked();
                }
            }
        }
    }

    void moved(Path baseSource, Path baseTarget) {
        Path normSource = baseSource.toAbsolutePath().normalize();
        Path normTarget = baseTarget.toAbsolutePath().normalize();
        if (normSource.equals(normTarget)) {
            return;
        }
        String sourceKey = normSource.toString();
        String targetKey = normTarget.toString();
        byte[] forced = contentAtLastForce.remove(sourceKey);
        if (forced == null) {
            contentAtLastForce.remove(targetKey);
        } else {
            contentAtLastForce.put(targetKey, forced);
        }
        String sourcePrefix = sourceKey.endsWith("/") ? sourceKey : sourceKey + "/";
        List<String> children = new ArrayList<>();
        for (String k : contentAtLastForce.keySet()) {
            if (k.startsWith(sourcePrefix)) {
                children.add(k);
            }
        }
        for (String childKey : children) {
            byte[] childForced = contentAtLastForce.remove(childKey);
            if (childForced != null) {
                String relative = childKey.substring(sourcePrefix.length());
                contentAtLastForce.put(normTarget.resolve(relative).toString(), childForced);
            }
        }
        synchronized (openChannels) {
            for (CrashFsChannel channel : openChannels) {
                if (channel.isUnlinked()) {
                    continue;
                }
                Path current = channel.currentPath().toAbsolutePath().normalize();
                if (current.equals(normTarget)) {
                    channel.markUnlinked();
                } else if (current.equals(normSource)) {
                    channel.relocate(normTarget);
                } else if (current.startsWith(normSource)) {
                    channel.relocate(normTarget.resolve(normSource.relativize(current)));
                }
            }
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
        FileSystem copy = Jimfs.newFileSystem(Configuration.unix());
        mutationLock.writeLock().lock();
        try {
            crashed = true; // nothing may change the files from now on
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
        } catch (IOException | RuntimeException | Error e) {
            copy.close();
            throw e;
        } finally {
            mutationLock.writeLock().unlock();
        }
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
            // Rewritten or truncated since the last force: keep the forced content, lose the file (empty), keep a
            // random prefix of the current content, or mix them (new bytes up to a split point, forced bytes after:
            // an in-place overwrite whose later pages never reached the disk). Empty is harsher than an in-place
            // overwrite allows, which can only cause a false failure, never a false pass.
            return switch (randomBelow(4)) {
                case 0 -> forced;
                case 1 -> new byte[0];
                case 2 -> Arrays.copyOf(current, randomBelow(current.length + 1));
                default -> {
                    int split = randomBelow(current.length + 1);
                    byte[] mixed = Arrays.copyOf(current, Math.max(split, forced.length));
                    if (split < forced.length) {
                        System.arraycopy(forced, split, mixed, split, forced.length - split);
                    }
                    yield mixed;
                }
            };
        }
        int unforced = current.length - forced.length;
        return Arrays.copyOf(current, forced.length + randomBelow(unforced + 1));
    }

    @Override
    public void close() throws IOException {
        base.close();
    }
}
