package io.github.theuntamed839.datastore4j.crash;

import io.github.theuntamed839.datastore4j.db.DataStore4J;
import io.github.theuntamed839.datastore4j.db.DbOptions;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The crash harness itself: each crash mode must behave as documented, or crash tests built on it prove nothing. */
class CrashFsTest {

    private static final byte[] FORCED = bytes("forced-");
    private static final byte[] UNFORCED = bytes("unforced");

    @Test
    void processCrashKeepsEveryWrittenByte() throws Exception {
        try (var crashFs = new CrashFs(1)) {
            Path file = crashFs.getPath("/f");
            writeForcedThenUnforced(file);
            crashFs.crashNow();
            try (var survivor = crashFs.survivingFileSystem(CrashFs.Mode.PROCESS_CRASH)) {
                assertArrayEquals(concat(FORCED, UNFORCED), Files.readAllBytes(survivor.getPath("/f")));
            }
        }
    }

    @Test
    void powerLossKeepsForcedBytesAndSometimesLosesTheRest() throws Exception {
        Set<Integer> survivingLengths = new HashSet<>();
        for (long seed = 0; seed < 40; seed++) {
            try (var crashFs = new CrashFs(seed)) {
                Path file = crashFs.getPath("/f");
                writeForcedThenUnforced(file);
                crashFs.crashNow();
                try (var survivor = crashFs.survivingFileSystem(CrashFs.Mode.POWER_LOSS)) {
                    byte[] content = Files.readAllBytes(survivor.getPath("/f"));
                    byte[] expectedPrefix = Arrays.copyOf(concat(FORCED, UNFORCED), content.length);
                    assertArrayEquals(expectedPrefix, content, "a prefix of what was written");
                    assertTrue(content.length >= FORCED.length, "forced bytes always survive");
                    survivingLengths.add(content.length);
                }
            }
        }
        assertTrue(survivingLengths.contains(FORCED.length), "unforced bytes are sometimes all lost");
        assertTrue(survivingLengths.contains(FORCED.length + UNFORCED.length), "and sometimes all kept");
    }

    @Test
    void powerLossCanEmptyAFileThatWasNeverForced() throws Exception {
        Set<Integer> survivingLengths = new HashSet<>();
        for (long seed = 0; seed < 40; seed++) {
            try (var crashFs = new CrashFs(seed)) {
                Files.write(crashFs.getPath("/f"), UNFORCED);
                crashFs.crashNow();
                try (var survivor = crashFs.survivingFileSystem(CrashFs.Mode.POWER_LOSS)) {
                    survivingLengths.add(Files.readAllBytes(survivor.getPath("/f")).length);
                }
            }
        }
        assertTrue(survivingLengths.contains(0));
    }

    @Test
    void forcedContentFollowsAMove() throws Exception {
        for (long seed = 0; seed < 20; seed++) {
            try (var crashFs = new CrashFs(seed)) {
                Path temp = crashFs.getPath("/temp");
                Path target = crashFs.getPath("/target");
                try (var channel = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    channel.write(ByteBuffer.wrap(FORCED));
                    channel.force(true);
                }
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                crashFs.crashNow();
                try (var survivor = crashFs.survivingFileSystem(CrashFs.Mode.POWER_LOSS)) {
                    assertArrayEquals(FORCED, Files.readAllBytes(survivor.getPath("/target")));
                    assertFalse(Files.exists(survivor.getPath("/temp")));
                }
            }
        }
    }

    @Test
    void theCrashingOperationHasNoEffectAndEverythingAfterThrows() throws Exception {
        try (var crashFs = new CrashFs(1)) {
            Path file = crashFs.getPath("/f");
            try (var channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                channel.write(ByteBuffer.wrap(FORCED)); // operations 1 (create) and 2 (write)
                crashFs.crashAtOperation(3);
                assertThrows(SimulatedCrashException.class, () -> channel.write(ByteBuffer.wrap(UNFORCED)));
                assertTrue(crashFs.hasCrashed());
                assertThrows(SimulatedCrashException.class, channel::size);
            }
            assertThrows(SimulatedCrashException.class, () -> Files.readAllBytes(file));
            assertThrows(SimulatedCrashException.class, () -> Files.delete(file));
            try (var survivor = crashFs.survivingFileSystem(CrashFs.Mode.PROCESS_CRASH)) {
                assertArrayEquals(FORCED, Files.readAllBytes(survivor.getPath("/f")));
            }
        }
    }

    @Test
    void aTornWriteLeavesAStrictPrefixOfItsBytes() throws Exception {
        byte[] big = new byte[1_000];
        Arrays.fill(big, (byte) 7);
        try (var crashFs = new CrashFs(3).withTornWrites()) {
            Path file = crashFs.getPath("/f");
            try (var channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                crashFs.crashAtOperation(2);
                assertThrows(SimulatedCrashException.class, () -> channel.write(ByteBuffer.wrap(big)));
            }
            try (var survivor = crashFs.survivingFileSystem(CrashFs.Mode.PROCESS_CRASH)) {
                byte[] content = Files.readAllBytes(survivor.getPath("/f"));
                assertTrue(content.length < big.length, "torn");
                assertArrayEquals(Arrays.copyOf(big, content.length), content);
            }
        }
    }

    /** Guards the wrappers' completeness: the real database must work normally on CrashFs when nothing crashes. */
    @Test
    void databaseRunsNormallyOnCrashFs() throws Exception {
        try (var crashFs = new CrashFs(1)) {
            Path dir = Files.createDirectory(crashFs.getPath("/db"));
            byte[] value = new byte[2_048];
            Arrays.fill(value, (byte) 9);
            try (var db = new DataStore4J(dir, options())) {
                for (int i = 0; i < 3_000; i++) { // ~6 MB: flushes and compactions
                    db.put(bytes("key-" + i), value);
                }
                db.delete(bytes("key-1"));
            }
            Thread.sleep(2); // D-29: WAL file names are millisecond timestamps
            try (var db = new DataStore4J(dir, options())) {
                assertArrayEquals(value, db.get(bytes("key-0")));
                assertArrayEquals(value, db.get(bytes("key-2999")));
                assertEquals(null, db.get(bytes("key-1")));
            }
            assertTrue(crashFs.mutationCount() > 100, "operations were counted");
            assertFalse(crashFs.hasCrashed());
        }
    }

    static DbOptions options() {
        var options = new DbOptions();
        options.disallowUseOfMMap();
        options.setSSTFileSizeAndMemTableSize(1 << 20, 1 << 20);
        return options;
    }

    private static void writeForcedThenUnforced(Path file) throws Exception {
        try (var channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            channel.write(ByteBuffer.wrap(FORCED));
            channel.force(true);
            channel.write(ByteBuffer.wrap(UNFORCED));
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] result = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, result, a.length, b.length);
        return result;
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
