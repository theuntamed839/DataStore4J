package io.github.theuntamed839.datastore4j.model;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import io.github.theuntamed839.datastore4j.constants.DBConstant;
import io.github.theuntamed839.datastore4j.db.DataStore4J;
import io.github.theuntamed839.datastore4j.db.DbOptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Model-based correctness test.
 *
 * <p>It runs a long random sequence of operations against DataStore4J and, at the same time, against a {@link TreeMap}
 * that serves as the trivially correct "model". After every read, and at regular checkpoints, the DB must agree with
 * the model. This is the safety net every later fix and feature has to keep green.
 *
 * <p>What it exercises:
 * <ul>
 *   <li>put of new keys, overwrite of existing keys, delete of existing and missing keys;</li>
 *   <li>get of live, deleted and never-written keys;</li>
 *   <li>close and reopen on the same path (WAL replay and SST reload);</li>
 *   <li>flushes and compactions. The memtable is 1 MB (the minimum), so the run flushes several times and compacts
 *       into level 1; a small key space makes overwrites and deletes land on data that has already moved there.
 *       The test asserts this coverage at the end, so it can't silently stop exercising compaction.</li>
 * </ul>
 *
 * <p>It runs entirely in memory (JIMFS, FileChannel I/O), so it never writes to the real disk.
 *
 * <p>Reproducing a failure: the message prints the seed and the operation number. Re-run with
 * {@code -Dds4j.model.seed=<seed>} (and optionally {@code -Dds4j.model.ops=<n>} for a longer run). Compaction runs on
 * background threads, so a seed fixes the sequence of operations but not always the timing of compactions.
 */
class ModelBasedTest {

    private static final long[] DEFAULT_SEEDS = {1L, 42L};
    private static final int DEFAULT_OPS = 20_000;
    // The memtable counts live data only (an overwrite replaces the old size), so live data must exceed the 1 MB
    // memtable for flushes to happen: 2,000 keys x ~8 KB average value is ~16 MB. A small key space also makes
    // overwrites and deletes land on data that has already been flushed and compacted.
    private static final int KEY_SPACE = 2_000;
    // Values up to 16 KB: well over the 1 KB that broke the FileChannel reader before D-31 was fixed.
    private static final int MAX_VALUE_SIZE = 16 * 1024;
    private static final int CHECKPOINT_EVERY = 2_000;
    private static final int MB = 1024 * 1024;

    @TestFactory
    List<DynamicTest> dbAgreesWithModel() {
        long[] seeds = seeds();
        int ops = Integer.getInteger("ds4j.model.ops", DEFAULT_OPS);
        List<DynamicTest> tests = new ArrayList<>();
        for (long seed : seeds) {
            for (var compression : DBConstant.COMPRESSION_TYPE.values()) {
                tests.add(DynamicTest.dynamicTest("seed=" + seed + " compression=" + compression,
                        () -> run(seed, ops, compression, DBConstant.LZ4_IMPLEMENTATION.PURE_JAVA, DBConstant.CLUSTER_SIZE)));
            }
            tests.add(DynamicTest.dynamicTest("seed=" + seed + " clusterSize=2",
                    () -> run(seed, ops, DBConstant.COMPRESSION_TYPE.LZ4, DBConstant.LZ4_IMPLEMENTATION.PURE_JAVA, (byte) 2)));
            tests.add(DynamicTest.dynamicTest("seed=" + seed + " compression=LZ4 lz4=JNI",
                    () -> run(seed, ops, DBConstant.COMPRESSION_TYPE.LZ4, DBConstant.LZ4_IMPLEMENTATION.JNI, DBConstant.CLUSTER_SIZE)));
        }
        return tests;
    }

    private static long[] seeds() {
        String seed = System.getProperty("ds4j.model.seed");
        return seed == null ? DEFAULT_SEEDS : new long[]{Long.parseLong(seed)};
    }

    private static void run(long seed, int ops, DBConstant.COMPRESSION_TYPE compression,
                            DBConstant.LZ4_IMPLEMENTATION lz4Implementation, byte clusterSize)
            throws Exception {
        var random = new Random(seed);
        var model = new TreeMap<byte[], byte[]>(Arrays::compareUnsigned);
        String context = "seed=" + seed + " compression=" + compression + " clusterSize=" + clusterSize;

        try (FileSystem fs = Jimfs.newFileSystem(Configuration.unix())) {
            Path path = Files.createDirectory(fs.getPath("/db"));
            var options = options(compression, lz4Implementation, clusterSize);
            var db = new DataStore4J(path, options);
            try {
                for (int op = 1; op <= ops; op++) {
                    String where = context + " op=" + op;
                    byte[] key = key(random.nextInt(KEY_SPACE));
                    int dice = random.nextInt(1000);

                    if (dice < 450) {                       // 45%: put (new key or overwrite)
                        byte[] value = value(random);
                        db.put(key, value.clone());
                        model.put(key, value);
                    } else if (dice < 600) {                // 15%: delete (existing or missing key)
                        db.delete(key);
                        model.remove(key);
                    } else if (dice < 998) {                // ~40%: get
                        check(db, model, key, where);
                    } else {                                // 0.2%: close and reopen
                        db.close();
                        // D-29: WAL files are named by millisecond; on JIMFS a reopen in the same millisecond
                        // can collide. Remove this sleep when D-29 is fixed.
                        Thread.sleep(2);
                        db = new DataStore4J(path, options);
                        checkAll(db, model, where + " (after reopen)");
                    }

                    if (op % CHECKPOINT_EVERY == 0) {
                        checkAll(db, model, where + " (checkpoint)");
                    }
                }

                db.close();
                Thread.sleep(2); // D-29, see above
                db = new DataStore4J(path, options);
                checkAll(db, model, context + " (final reopen)");
                assertCompactionWasExercised(path, context);
            } finally {
                db.close();
            }
        }
    }

    /** Guards the test's own coverage: SSTs must exist, and compaction must have produced files below level 0. */
    private static void assertCompactionWasExercised(Path path, String context) throws Exception {
        int deepestLevel = -1;
        int sstCount = 0;
        List<String> names = new ArrayList<>();
        try (var files = Files.walk(path)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.getFileName() == null ? "" : file.getFileName().toString();
                names.add(path.relativize(file).toString());
                if (name.matches("SST_\\d+_\\d+\\.sst")) {        // SST_<level>_<sequence>.sst
                    sstCount++;
                    deepestLevel = Math.max(deepestLevel, Integer.parseInt(name.split("[_.]")[1]));
                }
            }
        }
        if (sstCount == 0 || deepestLevel < 1) {
            fail("Test coverage lost at " + context + ": expected SSTs at level >= 1 but found " + sstCount
                    + " SSTs, deepest level " + deepestLevel + ". Increase ops or lower the memtable size. Files: " + names);
        }
    }

    private static DbOptions options(DBConstant.COMPRESSION_TYPE compression,
                                     DBConstant.LZ4_IMPLEMENTATION lz4Implementation, byte clusterSize) {
        var options = new DbOptions();
        options.disallowUseOfMMap();                       // JIMFS cannot memory-map files
        options.setSSTFileSizeAndMemTableSize(MB, MB);     // smallest allowed: flush and compact often
        options.setCompressionType(compression);
        options.setLz4Implementation(lz4Implementation);
        options.setClusterSize(clusterSize);
        return options;
    }

    /** Checks every key in the key space: live keys must match, all others must be absent. */
    private static void checkAll(DataStore4J db, TreeMap<byte[], byte[]> model, String where) throws Exception {
        for (int i = 0; i < KEY_SPACE; i++) {
            check(db, model, key(i), where);
        }
    }

    private static void check(DataStore4J db, TreeMap<byte[], byte[]> model, byte[] key, String where)
            throws Exception {
        byte[] expected = model.get(key);
        byte[] actual = db.get(key.clone());
        if (!Arrays.equals(expected, actual)) {
            fail("DB disagrees with model at " + where
                    + "\n  key:      " + new String(key, StandardCharsets.UTF_8)
                    + "\n  expected: " + describe(expected)
                    + "\n  actual:   " + describe(actual));
        }
    }

    /** Keys of varying length that share prefixes, like real keys: "key-0" .. "key-1999". */
    private static byte[] key(int index) {
        return ("key-" + index).getBytes(StandardCharsets.UTF_8);
    }

    /** Random length 0..MAX_VALUE_SIZE (about 5% empty values), random content. */
    private static byte[] value(Random random) {
        int length = random.nextInt(20) == 0 ? 0 : 1 + random.nextInt(MAX_VALUE_SIZE);
        byte[] value = new byte[length];
        random.nextBytes(value);
        return value;
    }

    private static String describe(byte[] value) {
        if (value == null) {
            return "<absent>";
        }
        String head = HexFormat.of().formatHex(value, 0, Math.min(8, value.length));
        return value.length + " bytes [" + head + (value.length > 8 ? "..." : "") + "]";
    }
}
