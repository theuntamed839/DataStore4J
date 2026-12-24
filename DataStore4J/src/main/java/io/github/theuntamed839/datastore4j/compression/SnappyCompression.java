package io.github.theuntamed839.datastore4j.compression;

import org.xerial.snappy.Snappy;

import java.io.IOException;

/**
 * Snappy compression through snappy-java: JNI/native code, with its own pure-Java fallback if the native library
 * can't load.
 *
 * <p>snappy-java is an <b>optional</b> dependency (D-14): DataStore4J is pure Java by default, and LZ4 (the default)
 * needs no native code. Only databases using {@code COMPRESSION_TYPE.SNAPPY} need
 * {@code org.xerial.snappy:snappy-java} on the classpath. Without it, creating this strategy fails at once with a
 * message saying what to add, instead of a {@code NoClassDefFoundError} in the middle of a read or write.
 */
public class SnappyCompression implements DataCompressionStrategy {

    static final String SNAPPY_CLASS = "org.xerial.snappy.Snappy";
    static final String MISSING_MESSAGE = "SNAPPY compression needs the optional dependency "
            + "org.xerial.snappy:snappy-java (native code) on the classpath. Add it, or use LZ4 or NONE.";

    public SnappyCompression() {
        requireAvailable();
    }

    /** Fails fast if snappy-java isn't on the classpath. Called when SNAPPY is configured, before any data is written. */
    public static void requireAvailable() {
        requireAvailable(SNAPPY_CLASS);
    }

    /** Package-private so tests can check the failure with a class name that doesn't exist. */
    static void requireAvailable(String className) {
        try {
            Class.forName(className, false, SnappyCompression.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            throw new IllegalStateException(MISSING_MESSAGE, e);
        }
    }

    @Override
    public byte[] compress(byte[] arr) throws IOException {
        return Snappy.compress(arr);
    }

    @Override
    public byte[] decompress(byte[] arr) throws IOException {
        return Snappy.uncompress(arr);
    }
}
