package io.github.theuntamed839.datastore4j.compression;

import io.github.theuntamed839.datastore4j.constants.DBConstant;

public class CompressionStrategyFactory {
    /** No default for the LZ4 implementation: every caller passes the configured one (normally from DbOptions). */
    public static DataCompressionStrategy getCompressionStrategy(DBConstant.COMPRESSION_TYPE compressionType,
                                                                 DBConstant.LZ4_IMPLEMENTATION lz4Implementation) {
        return switch (compressionType) {
            case NONE -> new NoCompression();
            case SNAPPY -> new SnappyCompression();
            case LZ4 -> new Lz4Compression(lz4Implementation);
        };
    }
}
