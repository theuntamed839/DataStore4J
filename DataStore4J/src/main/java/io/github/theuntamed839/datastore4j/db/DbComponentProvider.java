package io.github.theuntamed839.datastore4j.db;

import io.github.theuntamed839.datastore4j.compression.CompressionStrategyFactory;
import io.github.theuntamed839.datastore4j.compression.DataCompressionStrategy;
import io.github.theuntamed839.datastore4j.constants.DBConstant;
import io.github.theuntamed839.datastore4j.sstIO.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;

public final class DbComponentProvider {
    private final byte clusterSize;
    private final IOReaderFactory readerFactory;
    private final IOWriterFactory writerFactory;
    private final DBConstant.CHECKSUM_TYPE checksumType;
    private final DBConstant.COMPRESSION_TYPE compressionType;
    private final DBConstant.LZ4_IMPLEMENTATION lz4Implementation;
    private final long SSTFileSize;
    private final Comparator<byte[]> comparator;
    private final long keyValueCacheSize;
    private final long memtableSize;

    public DbComponentProvider(DbOptions dbOptions) {
        if (dbOptions.isMMapAllowed()) {
            this.readerFactory = IOMMappedReader::new;
            this.writerFactory = IOMMappedWriter::new;
        } else {
            this.readerFactory = IOFileChannelReader::new;
            this.writerFactory = IOFileChannelWriter::new;
        }

        this.clusterSize = dbOptions.getClusterSize();
        this.checksumType = dbOptions.getChecksumType();
        this.compressionType = dbOptions.getCompressionType();
        this.lz4Implementation = dbOptions.getLz4Implementation();
        this.SSTFileSize = dbOptions.getSSTFileSize();
        this.comparator = dbOptions.getComparator();
        this.keyValueCacheSize = dbOptions.getKeyValueCacheSize();
        this.memtableSize = dbOptions.getMemtableSize();
    }

    public IOReader getIOReader(Path file) throws IOException {
        return readerFactory.create(file);
    }

    public IOWriter getIOWriter(Path filePath, long fileSize) throws IOException {
        return writerFactory.create(filePath, fileSize);
    }

    public byte getClusterSize() {
        return clusterSize;
    }

    public DBConstant.CHECKSUM_TYPE getChecksumType() {
        return this.checksumType;
    }

    public DBConstant.COMPRESSION_TYPE getCompressionType() {
        return this.compressionType;
    }

    /**
     * The codec for data written with {@code type} (the one in an SST's header, which may differ from today's
     * configured type), using the configured LZ4 implementation.
     */
    public DataCompressionStrategy getCompressionStrategy(DBConstant.COMPRESSION_TYPE type) {
        return CompressionStrategyFactory.getCompressionStrategy(type, lz4Implementation);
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

    public long getMemtableSize() {
        return memtableSize;
    }
}
