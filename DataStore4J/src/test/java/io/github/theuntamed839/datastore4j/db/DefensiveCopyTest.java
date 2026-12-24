package io.github.theuntamed839.datastore4j.db;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * D-12: DataStore4J kept the caller's key and value arrays, and get() returned the stored value array itself. A caller
 * reusing its buffer after put(), or changing the array get() returned, silently changed the stored data. Since D-08
 * the KV cache serves values too, so this also affected data already flushed to SSTs.
 */
class DefensiveCopyTest {

    private static final int MB = 1024 * 1024;

    private FileSystem fs;
    private Path path;
    private DbOptions options;
    private DataStore4J db;

    @BeforeEach
    void setUp() throws Exception {
        fs = Jimfs.newFileSystem(Configuration.unix());
        path = Files.createDirectory(fs.getPath("/db"));
        options = new DbOptions();
        options.disallowUseOfMMap();
        options.setSSTFileSizeAndMemTableSize(MB, MB);
        db = new DataStore4J(path, options);
    }

    @AfterEach
    void tearDown() throws Exception {
        db.close();
        fs.close();
    }

    @Test
    void changingTheValueBufferAfterPutDoesNotChangeTheStoredValue() throws Exception {
        byte[] value = bytes("original");
        db.put(bytes("key"), value);
        value[0] = 'X';
        assertArrayEquals(bytes("original"), db.get(bytes("key")));
    }

    @Test
    void changingTheKeyBufferAfterPutDoesNotMoveTheEntry() throws Exception {
        byte[] key = bytes("key-a");
        db.put(key, bytes("va"));
        key[4] = 'z'; // the caller reuses its buffer: now "key-z"
        assertArrayEquals(bytes("va"), db.get(bytes("key-a")));
        assertNull(db.get(bytes("key-z")));
    }

    @Test
    void changingTheKeyBufferAfterDeleteDoesNotUndoTheDelete() throws Exception {
        db.put(bytes("key-a"), bytes("va"));
        byte[] key = bytes("key-a");
        db.delete(key);
        key[4] = 'z';
        assertNull(db.get(bytes("key-a")));
    }

    @Test
    void changingTheArrayGetReturnedDoesNotChangeTheStoredValueInTheMemtable() throws Exception {
        db.put(bytes("key"), bytes("original"));
        byte[] first = db.get(bytes("key"));
        first[0] = 'X';
        assertArrayEquals(bytes("original"), db.get(bytes("key")));
    }

    @Test
    void changingTheArrayGetReturnedDoesNotChangeTheCachedValueOfAFlushedKey() throws Exception {
        db.put(bytes("key"), bytes("original"));
        flushSeveralMemtables(); // "key" now lives in an SST, and reads go through the KV cache

        byte[] first = db.get(bytes("key")); // loads the cache
        first[0] = 'X';
        byte[] second = db.get(bytes("key")); // a cache hit
        assertArrayEquals(bytes("original"), second);
        assertNotSame(first, second);
    }

    @Test
    void storedValuesSurviveReopenAfterTheCallerChangedItsBuffers() throws Exception {
        byte[] key = bytes("key");
        byte[] value = bytes("original");
        db.put(key, value);
        key[0] = 'X';
        value[0] = 'X';
        db.close();
        Thread.sleep(2); // D-29: WAL names are per millisecond
        db = new DataStore4J(path, options);
        assertArrayEquals(bytes("original"), db.get(bytes("key")));
    }

    /** ~3 MB of other keys: several 1 MB memtables, so earlier keys end up in SSTs and out of every memtable. */
    private void flushSeveralMemtables() throws Exception {
        var random = new Random(12);
        byte[] filler = new byte[1024];
        for (int i = 0; i < 3_000; i++) {
            random.nextBytes(filler);
            db.put(bytes("filler-" + i), filler.clone());
        }
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
