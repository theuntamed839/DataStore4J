package io.github.theuntamed839.datastore4j.model;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import io.github.theuntamed839.datastore4j.db.DataStore4J;
import io.github.theuntamed839.datastore4j.db.DbOptions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/**
 * Regression test for D-31: in FileChannel mode (mmap disabled), IOFileChannelReader read through a 1 KB buffer that
 * never grew, so any single read larger than 1 KB threw {@code IllegalArgumentException: newLimit > capacity}.
 * Writes succeeded, but the DB could not be reopened (WAL replay) and SST lookups of large entries failed.
 */
class D31LargeValueFileChannelTest {

    private static final int MB = 1024 * 1024;

    @Test
    void largeValueSurvivesReopenThroughWalReplay() throws Exception {
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            var path = Files.createDirectory(fs.getPath("/db"));
            byte[] key = "key".getBytes(StandardCharsets.UTF_8);
            byte[] value = incompressible(2 * 1024);

            try (var db = new DataStore4J(path, options())) {
                db.put(key, value);
            }
            Thread.sleep(2); // D-29: WAL names are per millisecond
            try (var db = new DataStore4J(path, options())) {          // D-31 failed here: WAL replay
                assertArrayEquals(value, db.get(key));
            }
        }
    }

    @Test
    void largeValueIsReadableFromSst() throws Exception {
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            var path = Files.createDirectory(fs.getPath("/db"));
            byte[] value = incompressible(2 * 1024);

            try (var db = new DataStore4J(path, options())) {
                // 3,000 x 2 KB = ~6 MB of distinct keys: several flushes of the 1 MB memtable, so key-0 is no longer
                // in any memtable (current or the one just flushed) and must be read from an SST.
                for (int i = 0; i < 3_000; i++) {
                    db.put(("key-" + i).getBytes(StandardCharsets.UTF_8), value);
                }
                assertArrayEquals(value, db.get("key-0".getBytes(StandardCharsets.UTF_8))); // D-31 failed here: SST read
            }
        }
    }

    private static DbOptions options() {
        var options = new DbOptions();
        options.disallowUseOfMMap();
        options.setSSTFileSizeAndMemTableSize(MB, MB);
        return options;
    }

    /** Random (incompressible) bytes, so the entry stays over 1 KB after compression in the SST too. */
    private static byte[] incompressible(int size) {
        byte[] value = new byte[size];
        new Random(31).nextBytes(value);
        return value;
    }
}
