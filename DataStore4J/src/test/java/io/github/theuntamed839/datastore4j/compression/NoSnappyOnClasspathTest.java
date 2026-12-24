package io.github.theuntamed839.datastore4j.compression;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import io.github.theuntamed839.datastore4j.constants.DBConstant;
import io.github.theuntamed839.datastore4j.db.DataStore4J;
import io.github.theuntamed839.datastore4j.db.DbOptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the README's "pure Java by default" claim (D-14). Runs in its own surefire execution ("no-snappy") with
 * snappy-java removed from the classpath, the way a user who didn't add the optional dependency runs DataStore4J.
 */
@Tag("no-snappy") // excluded from the normal run; see the "no-snappy" surefire execution in the pom
class NoSnappyOnClasspathTest {

    @Test
    void snappyJavaIsReallyAbsent() {
        // Precondition: if this fails, the classpath exclusion is broken and the other tests prove nothing.
        assertThrows(ClassNotFoundException.class, () -> Class.forName("org.xerial.snappy.Snappy"));
    }

    @Test
    void lz4DatabaseWorksWithoutSnappyJava() throws Exception {
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            var path = Files.createDirectory(fs.getPath("/db"));
            var options = new DbOptions();
            options.disallowUseOfMMap();
            options.setSSTFileSizeAndMemTableSize(1 << 20, 1 << 20);
            byte[] value = new byte[2048];
            Arrays.fill(value, (byte) 5);
            try (var db = new DataStore4J(path, options)) {
                for (int i = 0; i < 3_000; i++) { // ~6 MB: several flushes, so SSTs are written and read
                    db.put(("key-" + i).getBytes(StandardCharsets.UTF_8), value);
                }
                assertArrayEquals(value, db.get("key-0".getBytes(StandardCharsets.UTF_8)));
            }
            try (var files = Files.list(path.resolve("DATASTORE4J"))) {
                assertTrue(files.anyMatch(f -> f.toString().endsWith(".sst")), "flushes happened");
            }
        }
    }

    /**
     * A database created with SNAPPY (by a user who had snappy-java) must refuse to open without it, instead of
     * opening and then failing every read of those SSTs. Snappy SSTs can't be written here, so this writes NONE SSTs
     * and marks them SNAPPY in the header; opening only reads headers, so the check is what's exercised.
     */
    @Test
    void openingASnappyDatabaseWithoutSnappyJavaFailsAtOpen() throws Exception {
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            var path = Files.createDirectory(fs.getPath("/db"));
            var options = new DbOptions();
            options.disallowUseOfMMap();
            options.setSSTFileSizeAndMemTableSize(1 << 20, 1 << 20);
            options.setCompressionType(DBConstant.COMPRESSION_TYPE.NONE);
            try (var db = new DataStore4J(path, options)) {
                for (int i = 0; i < 3_000; i++) {
                    db.put(("key-" + i).getBytes(StandardCharsets.UTF_8), new byte[2048]);
                }
            }
            List<Path> ssts;
            try (var files = Files.list(path.resolve("DATASTORE4J"))) {
                ssts = files.filter(f -> f.toString().endsWith(".sst")).toList();
            }
            assertFalse(ssts.isEmpty(), "flushes happened");
            for (Path sst : ssts) {
                byte[] bytes = Files.readAllBytes(sst);
                assertEquals(DBConstant.COMPRESSION_TYPE.NONE.getValue(), bytes[COMPRESSION_BYTE], "header layout");
                bytes[COMPRESSION_BYTE] = DBConstant.COMPRESSION_TYPE.SNAPPY.getValue();
                Files.write(sst, bytes);
            }
            Thread.sleep(2); // D-29: WAL file names are millisecond timestamps
            var error = assertThrows(IllegalStateException.class, () -> new DataStore4J(path, options).close());
            assertEquals(SnappyCompression.MISSING_MESSAGE, error.getMessage());
        }
    }

    /** SSTHeader layout: version, level, checksum type, compression type, ... */
    private static final int COMPRESSION_BYTE = 3;

    @Test
    void choosingSnappyFailsAtConfigurationTimeWithAClearMessage() {
        var options = new DbOptions();
        var error = assertThrows(IllegalStateException.class,
                () -> options.setCompressionType(DBConstant.COMPRESSION_TYPE.SNAPPY));
        assertEquals(SnappyCompression.MISSING_MESSAGE, error.getMessage());
    }
}
