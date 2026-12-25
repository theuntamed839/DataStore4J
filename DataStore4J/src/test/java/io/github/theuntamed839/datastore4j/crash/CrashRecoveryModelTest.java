package io.github.theuntamed839.datastore4j.crash;

import io.github.theuntamed839.datastore4j.db.DataStore4J;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Crash recovery against a model (plan 02, PR A): random puts and deletes, a crash at a random file-system operation
 * (including in background compaction), then a reopen on what survives the crash. Every write the database
 * acknowledged must be there; the write in flight at the crash may or may not be.
 *
 * <p>Today this runs the <b>process crash</b> mode with whole writes: every byte the OS was handed survives. Torn
 * writes and power loss need D-02 and D-01, and are switched on by the PRs that fix them (plan 02, PRs B and C).
 *
 * <p>Reproduce a failure with {@code -Dds4j.crash.seed=<seed>}; run more with {@code -Dds4j.crash.iterations=<n>}.
 * Background compaction makes the operation count vary slightly between runs, so a seed reproduces the scenario,
 * not always the exact crash point.
 */
class CrashRecoveryModelTest {

    // Lowered from 60 after raising OPS to 20_000 and adding a second workload to keep default runtime under ~20 s;
    // without the D-34 fix ~18% of seeds failed at the earlier settings.
    private static final int DEFAULT_ITERATIONS = 24;
    // The memtable counts live data only: the key space must hold well over its 1 MB, or nothing is ever flushed.
    // 20_000 ops ensure every seed compacts L1 inputs (deletes at least one SST_1_<n>.sst).
    private static final int OPS = 20_000;
    private static final int KEY_SPACE = 3_000;
    private static final int MAX_VALUE_SIZE = 4 * 1024;

    private static final AtomicInteger SEEDS_WITHOUT_CRASH = new AtomicInteger();

    private static final Predicate<String> ANY_OP = op -> true;
    private static final Predicate<String> NON_WAL_APPEND =
            op -> !(op.startsWith("write ") && op.contains("/Logs/"));
    private static final Predicate<String> COMPACTION_STEP =
            op -> op.matches(".*Level_[1-9]_UNFINISHED.*") || op.matches("delete .*SST_\\d+_\\d+\\.sst");

    @TestFactory
    List<DynamicTest> acknowledgedWritesSurviveAProcessCrash() {
        List<DynamicTest> tests = new ArrayList<>();
        String seed = System.getProperty("ds4j.crash.seed");
        if (seed != null) {
            long s = Long.parseLong(seed);
            tests.add(DynamicTest.dynamicTest("seed=" + s, () -> crashAndRecover(s, CrashFs.Mode.PROCESS_CRASH)));
            return tests;
        }
        int iterations = Integer.getInteger("ds4j.crash.iterations", DEFAULT_ITERATIONS);
        for (long s = 1; s <= iterations; s++) {
            long fixed = s;
            tests.add(DynamicTest.dynamicTest("seed=" + s, () -> crashAndRecover(fixed, CrashFs.Mode.PROCESS_CRASH)));
        }
        // Background compaction can run fewer matching operations than the clean run did, so a seed's crash may
        // never fire. Such a seed still checks recovery of a cleanly abandoned DB, but most seeds must really crash.
        tests.add(DynamicTest.dynamicTest("most seeds really crashed", () -> assertTrue(
                SEEDS_WITHOUT_CRASH.get() * 10 <= iterations,
                SEEDS_WITHOUT_CRASH.get() + " of " + iterations + " seeds never reached their crash point")));
        return tests;
    }

    private static void crashAndRecover(long seed, CrashFs.Mode mode) throws Exception {
        List<String> cleanRun = mutationsOfACleanRun(seed);
        CrashPoint point = pickCrashPoint(seed, cleanRun);

        try (var crashFs = new CrashFs(seed).crashAtMatching(point.matcher, point.k)) {
            var model = new HashMap<Key, byte[]>();
            Set<Key> inFlight = new HashSet<>(); // the key being written when the crash hit, if any
            Map<Key, byte[]> inFlightNewValue = new HashMap<>();
            Path dir = crashFs.getPath("/db");
            try {
                Files.createDirectory(dir);
                @SuppressWarnings("resource") // a crashed database is abandoned, never closed
                var db = new DataStore4J(dir, CrashFsTest.options());
                runWorkload(db, seed, model, inFlight, inFlightNewValue);
            } catch (Exception e) {
                if (!SimulatedCrashException.isCausedBy(e)) {
                    throw new AssertionError(scenario(seed, point, crashFs, mode) + ": failed before the crash", e);
                }
            }
            if (!crashFs.hasCrashed()) {
                SEEDS_WITHOUT_CRASH.incrementAndGet();
            }
            crashFs.crashNow(); // in case the crash point never fired during the workload

            try (var survivor = crashFs.survivingFileSystem(mode)) {
                String scenario = scenario(seed, point, crashFs, mode);
                Thread.sleep(2); // D-29: WAL file names are millisecond timestamps
                try (var db = new DataStore4J(survivor.getPath("/db"), CrashFsTest.options())) {
                    verify(db, model, inFlight, inFlightNewValue, scenario);

                    for (Key key : inFlight) {
                        byte[] known = ("recovered-" + new String(key.bytes, StandardCharsets.UTF_8))
                                .getBytes(StandardCharsets.UTF_8);
                        db.put(key.bytes, known);
                        model.put(key, known);
                    }
                    inFlight.clear();
                    inFlightNewValue.clear();

                    runWorkload(db, seed ^ 0x9E3779B97F4A7C15L, model, inFlight, inFlightNewValue);
                    verify(db, model, inFlight, inFlightNewValue, scenario + " (after second workload)");
                } catch (AssertionError e) {
                    throw e;
                } catch (Exception e) {
                    throw new AssertionError(scenario + ": reopening or continuing after the crash failed", e);
                }

                Thread.sleep(2); // D-29: WAL file names are millisecond timestamps
                try (var db = new DataStore4J(survivor.getPath("/db"), CrashFsTest.options())) {
                    verify(db, model, inFlight, inFlightNewValue, scenario + " (after second reopen)");
                } catch (AssertionError e) {
                    throw e;
                } catch (Exception e) {
                    throw new AssertionError(scenario + ": reopening a second time failed", e);
                }
            }
        }
    }

    private static String scenario(long seed, CrashPoint point, CrashFs crashFs, CrashFs.Mode mode) {
        String crashedOp = crashFs.crashedOperation();
        String outcome = crashedOp != null ? "(" + crashedOp + ")" : "no crash (ran to end)";
        return "seed=" + seed + " target=" + point.category + "#" + point.k
                + " ops=" + crashFs.mutationCount() + " " + outcome + " mode=" + mode;
    }

    /** Runs the same workload without a crash, to know which operations there are to crash at. */
    private static List<String> mutationsOfACleanRun(long seed) throws Exception {
        try (var crashFs = new CrashFs(seed)) {
            Path dir = Files.createDirectory(crashFs.getPath("/db"));
            try (var db = new DataStore4J(dir, CrashFsTest.options())) {
                runWorkload(db, seed, new HashMap<>(), new HashSet<>(), new HashMap<>());
            }
            List<String> log = crashFs.mutationLog();
            // Coverage guard: without flushes and compactions, crash points never land inside them.
            assertTrue(log.stream().anyMatch(op -> op.startsWith("move ") && op.endsWith(".sst")),
                    "seed=" + seed + ": the workload never flushed an SST");
            assertTrue(log.stream().anyMatch(op -> op.startsWith("delete ") && op.endsWith(".sst")),
                    "seed=" + seed + ": the workload never compacted (no SST was deleted)");
            assertTrue(log.stream().anyMatch(op -> op.matches("delete .*SST_1_\\d+\\.sst")),
                    "seed=" + seed + ": the workload never compacted L1 inputs (no SST_1_<n>.sst was deleted)");
            return log;
        }
    }

    /**
     * Almost every operation is a WAL append, so a uniform pick rarely lands inside a flush or compaction. Seeds
     * rotate through three targets: any operation; any operation that is not a WAL append (flush, WAL rotation,
     * compaction, startup); and compaction steps only (writing and renaming L1+ outputs, deleting inputs).
     */
    private static CrashPoint pickCrashPoint(long seed, List<String> cleanRun) {
        var random = new Random(seed * 31 + 7);
        String category;
        Predicate<String> matcher;
        if (seed % 3 == 0) {
            category = "any";
            matcher = ANY_OP;
        } else if (seed % 3 == 2) {
            category = "compaction";
            matcher = COMPACTION_STEP;
        } else {
            category = "non-wal-append";
            matcher = NON_WAL_APPEND;
        }
        long count = cleanRun.stream().filter(matcher).count();
        assertTrue(count > 0, "seed=" + seed + ": no operations matched category " + category);
        long k = 1 + random.nextInt(Math.toIntExact(count));
        return new CrashPoint(category, matcher, k);
    }

    private record CrashPoint(String category, Predicate<String> matcher, long k) {}

    /**
     * Applies random operations, recording each acknowledged one in {@code model}. When an operation fails because
     * of the crash, its key goes into {@code inFlight} (with the new value, or null for a delete) and it stops.
     */
    private static void runWorkload(DataStore4J db, long seed, Map<Key, byte[]> model, Set<Key> inFlight,
                                    Map<Key, byte[]> inFlightNewValue) throws Exception {
        var random = new Random(seed);
        for (int op = 0; op < OPS; op++) {
            var key = new Key(("key-" + random.nextInt(KEY_SPACE)).getBytes());
            boolean isPut = random.nextInt(100) < 75;
            byte[] value = isPut ? randomValue(random) : null;
            try {
                if (isPut) {
                    db.put(key.bytes, value);
                    model.put(key, value);
                } else {
                    db.delete(key.bytes);
                    model.remove(key);
                }
            } catch (Exception e) {
                if (SimulatedCrashException.isCausedBy(e)) {
                    inFlight.add(key);
                    inFlightNewValue.put(key, value);
                }
                throw e;
            }
        }
    }

    private static void verify(DataStore4J db, Map<Key, byte[]> model, Set<Key> inFlight,
                               Map<Key, byte[]> inFlightNewValue, String scenario) throws Exception {
        int checked = 0;
        for (int i = 0; i < KEY_SPACE; i++) {
            var key = new Key(("key-" + i).getBytes());
            byte[] actual = db.get(key.bytes);
            byte[] expected = model.get(key);
            boolean ok = Arrays.equals(expected, actual)
                    || inFlight.contains(key) && Arrays.equals(inFlightNewValue.get(key), actual);
            if (!ok) {
                fail(scenario + ": key-" + i + " expected " + describe(expected) + " but was " + describe(actual)
                        + (inFlight.contains(key) ? " (or the in-flight " + describe(inFlightNewValue.get(key)) + ")" : ""));
            }
            checked++;
        }
        assertTrue(checked == KEY_SPACE);
    }

    private static byte[] randomValue(Random random) {
        byte[] value = new byte[1 + random.nextInt(MAX_VALUE_SIZE)];
        random.nextBytes(value);
        return value;
    }

    private static String describe(byte[] value) {
        return value == null ? "absent" : value.length + " bytes";
    }

    private record Key(byte[] bytes) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Key other && Arrays.equals(bytes, other.bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }
    }
}
