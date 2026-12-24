package io.github.theuntamed839.datastore4j.compression;

import net.jpountz.lz4.*;

public class Lz4Compression implements DataCompressionStrategy {
    private final LZ4CompressorWithLength lz4CompressorWithLength;
    private final LZ4DecompressorWithLength lz4DecompressorWithLength;

    public Lz4Compression() {
        // D-14: the pure-Java, bounds-checked implementation. nativeInstance() is JNI (breaking the "no native code"
        // promise, and unavailable on some platforms), and the native and Unsafe-based decompressors were the ones
        // affected by CVE-2025-12183. The LZ4 block format is identical across implementations, so files written
        // with the native instance stay readable.
        LZ4Factory lz4Factory = LZ4Factory.safeInstance();
        LZ4Compressor lz4FastCompressor = lz4Factory.fastCompressor();
        this.lz4CompressorWithLength = new LZ4CompressorWithLength(lz4FastCompressor);
        LZ4FastDecompressor decompressor = lz4Factory.fastDecompressor();
        this.lz4DecompressorWithLength = new LZ4DecompressorWithLength(decompressor);
    }

    @Override
    public byte[] compress(byte[] arr) {
        return lz4CompressorWithLength.compress(arr);
    }

    @Override
    public byte[] decompress(byte[] arr) {
        return lz4DecompressorWithLength.decompress(arr);
    }
}
