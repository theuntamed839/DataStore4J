package io.github.theuntamed839.datastore4j.compression;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import io.github.theuntamed839.datastore4j.constants.DBConstant;
import io.github.theuntamed839.datastore4j.constants.DBConstant.LZ4_IMPLEMENTATION;
import io.github.theuntamed839.datastore4j.db.DataStore4J;
import io.github.theuntamed839.datastore4j.db.DbComponentProvider;
import io.github.theuntamed839.datastore4j.db.DbOptions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code DbOptions.setLz4Implementation}: pure Java by default, JNI on request, and switchable on one database. */
class Lz4ImplementationOptionTest {

    private static final int KEYS = 3_000;

    @Test
    void defaultIsPureJava() {
        var options = new DbOptions();
        assertEquals(LZ4_IMPLEMENTATION.PURE_JAVA, options.getLz4Implementation());
        assertEquals(LZ4_IMPLEMENTATION.PURE_JAVA, lz4Of(new DbComponentProvider(options)).getImplementation());
    }

    @Test
    void chosenImplementationReachesTheCodecsTheDbUses() {
        var options = new DbOptions().setLz4Implementation(LZ4_IMPLEMENTATION.JNI);
        assertEquals(LZ4_IMPLEMENTATION.JNI, lz4Of(new DbComponentProvider(options)).getImplementation());
    }

    @Test
    void nullIsRejected() {
        assertThrows(NullPointerException.class, () -> new DbOptions().setLz4Implementation(null));
    }

    /**
     * Writes a database (flushes and compactions) with one implementation, then reopens it with the other and
     * reads every key back.
     */
    @Test
    void databaseWrittenWithJniIsReadWithPureJava() throws Exception {
        writeThenReopen(LZ4_IMPLEMENTATION.JNI, LZ4_IMPLEMENTATION.PURE_JAVA);
    }

    @Test
    void databaseWrittenWithPureJavaIsReadWithJni() throws Exception {
        writeThenReopen(LZ4_IMPLEMENTATION.PURE_JAVA, LZ4_IMPLEMENTATION.JNI);
    }

    private static void writeThenReopen(LZ4_IMPLEMENTATION writer, LZ4_IMPLEMENTATION reader) throws Exception {
        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            Path path = Files.createDirectory(fs.getPath("/db"));
            try (var db = new DataStore4J(path, options(writer))) {
                for (int i = 0; i < KEYS; i++) {
                    db.put(key(i), value(i));
                }
            }
            try (var files = Files.list(path.resolve("DATASTORE4J"))) {
                assertTrue(files.filter(f -> f.toString().endsWith(".sst")).count() > 1, "data reached SSTs");
            }
            Thread.sleep(2); // D-29: WAL file names are millisecond timestamps
            try (var db = new DataStore4J(path, options(reader))) {
                for (int i = 0; i < KEYS; i++) {
                    assertArrayEquals(value(i), db.get(key(i)), "key " + i + ", written by " + writer);
                }
            }
        }
    }

    private static DbOptions options(LZ4_IMPLEMENTATION implementation) {
        var options = new DbOptions();
        options.disallowUseOfMMap();
        options.setSSTFileSizeAndMemTableSize(1 << 20, 1 << 20);
        options.setCompressionType(DBConstant.COMPRESSION_TYPE.LZ4);
        options.setLz4Implementation(implementation);
        return options;
    }

    private static Lz4Compression lz4Of(DbComponentProvider provider) {
        return assertInstanceOf(Lz4Compression.class, provider.getCompressionStrategy(DBConstant.COMPRESSION_TYPE.LZ4));
    }

    private static byte[] key(int i) {
        return ("key-" + i).getBytes(StandardCharsets.UTF_8);
    }

    /** Half compressible, half random, so both compressed and incompressible blocks are exercised. */
    private static byte[] value(int i) {
        byte[] value = new byte[2_048];
        new Random(i).nextBytes(value);
        byte[] text = ("value-" + i + ";").repeat(200).getBytes(StandardCharsets.UTF_8);
        System.arraycopy(text, 0, value, 0, 1_024);
        return value;
    }
}
