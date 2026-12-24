package io.github.theuntamed839.datastore4j.db;

import io.github.theuntamed839.datastore4j.compression.Lz4Compression;
import io.github.theuntamed839.datastore4j.compression.SnappyCompression;
import io.github.theuntamed839.datastore4j.constants.DBConstant;
import java.util.Comparator;
import java.util.Objects;

public final class DbOptions {
    private long memtableSize = DBConstant.MEMTABLE_SIZE;
    private Comparator<byte[]> comparator = DBComparator.byteArrayComparator;
    private byte clusterSize = DBConstant.CLUSTER_SIZE;
    private DBConstant.COMPRESSION_TYPE compressionType = DBConstant.COMPRESSION_TYPE.LZ4;
    private DBConstant.LZ4_IMPLEMENTATION lz4Implementation = DBConstant.LZ4_IMPLEMENTATION.PURE_JAVA;
    private DBConstant.CHECKSUM_TYPE checksumType = DBConstant.CHECKSUM_TYPE.CRC32C;
    private long SSTFileSize = DBConstant.COMPACTED_SST_FILE_SIZE;
    private boolean isMMapAllowed = true;
    private long keyValueCacheSize = DBConstant.KEY_VALUE_CACHE_SIZE;

    public DbOptions() {
    }

    public void setSSTFileSizeAndMemTableSize(long sstSize, long memtableSize) {
        if (sstSize < DBConstant.MIN_SST_FILE_SIZE) {
            throw new IllegalArgumentException("SST file size must at least be" + DBConstant.MIN_SST_FILE_SIZE);
        }
        if (memtableSize < sstSize) {
            throw new IllegalArgumentException("Memtable size must be greater than or equal to SST file size");
        }
        this.memtableSize = memtableSize;
        SSTFileSize = sstSize;
    }

    public DbOptions disallowUseOfMMap() {
        this.isMMapAllowed = false;
        return this;
    }

    public DbOptions setKeyValueCacheSize(long keyValueCacheSize) {
        this.keyValueCacheSize = keyValueCacheSize;
        return this;
    }

    public DbOptions setClusterSize(byte clusterSize) {
        if (clusterSize < 2 || clusterSize > 20) {
            throw new IllegalArgumentException("Cluster size must be between 2 and 20");
        }
        // where 2 means 50% of keys in memory, and 20 means 5% of keys in memory.
        this.clusterSize = clusterSize;
        return this;
    }

//    public void setChecksumType(DBConstant.CHECKSUM_TYPE checksumType) {
//        this.checksumType = checksumType;
//    }

    public DbOptions setCompressionType(DBConstant.COMPRESSION_TYPE compressionType) {
        if (compressionType == DBConstant.COMPRESSION_TYPE.SNAPPY) {
            // D-14: snappy-java is optional. Fail here, not at the first flush after data is already in the WAL.
            SnappyCompression.requireAvailable();
        }
        this.compressionType = compressionType;
        return this;
    }

    /**
     * Chooses the lz4-java implementation used for {@code COMPRESSION_TYPE.LZ4}. Default {@code PURE_JAVA}.
     * {@code JNI}: faster on large compressible values, slower on small ones (see {@code LZ4_IMPLEMENTATION.JNI});
     * needs the bundled native library for your platform (on JDK 24+, run with {@code --enable-native-access=ALL-UNNAMED} to avoid the JDK's warning).
     * Same format either way, so this can change between runs of one database.
     *
     * @throws IllegalStateException if {@code JNI} is chosen and the native library can't be loaded here
     */
    public DbOptions setLz4Implementation(DBConstant.LZ4_IMPLEMENTATION lz4Implementation) {
        Objects.requireNonNull(lz4Implementation, "LZ4 implementation can't be null");
        new Lz4Compression(lz4Implementation); // fail now if JNI can't load, not at the first flush
        this.lz4Implementation = lz4Implementation;
        return this;
    }

    public DbOptions setComparator(Comparator<byte[]> comparator) {
        this.comparator = comparator;
        return this;
    }

    public DBConstant.CHECKSUM_TYPE getChecksumType() {
        return this.checksumType;
    }

    public DBConstant.COMPRESSION_TYPE getCompressionType() {
        return compressionType;
    }

    public DBConstant.LZ4_IMPLEMENTATION getLz4Implementation() {
        return lz4Implementation;
    }

    public long getSSTFileSize() {
        return SSTFileSize;
    }

    public Comparator<byte[]> getComparator() {
        return comparator;
    }

    public long getKeyValueCacheSize() {
        return keyValueCacheSize;
    }

    public byte getClusterSize() {
        return clusterSize;
    }

    public boolean isMMapAllowed() {
        return isMMapAllowed;
    }

    public long getMemtableSize() {
        return memtableSize;
    }

}
