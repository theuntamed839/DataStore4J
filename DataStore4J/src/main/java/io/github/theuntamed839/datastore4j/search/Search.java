package io.github.theuntamed839.datastore4j.search;

import io.github.theuntamed839.datastore4j.level.Level;
import io.github.theuntamed839.datastore4j.mem.ImmutableMem;
import io.github.theuntamed839.datastore4j.mem.ImmutableMemTable;
import io.github.theuntamed839.datastore4j.table.SSTInfo;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import io.github.theuntamed839.datastore4j.db.DbComponentProvider;
import io.github.theuntamed839.datastore4j.db.KVUnit;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.StampedLock;
import java.util.zip.CRC32C;
import java.util.zip.Checksum;

public class Search implements AutoCloseable{
    private static final ThreadLocal<Checksum> crc32cThreadLocal = ThreadLocal.withInitial(CRC32C::new);
    private final LoadingCache<CacheKey, KVUnit> kvCache;
    private final SafeCache<SSTInfo, Finder> readerCache;
    private final Map<Integer, Long> readerStats;
    private final DbComponentProvider dbComponentProvider;
    private final SortedSet<SSTInfo> tableView = new TreeSet<>();
    private ImmutableMem<byte[], KVUnit> secondaryMem;
    private final StampedLock lock = new StampedLock();

    private static final int DEFAULT_READER_CACHE_SIZE = 900;

    public Search(DbComponentProvider dbComponentProvider) {
        this(dbComponentProvider, DEFAULT_READER_CACHE_SIZE);
    }

    /** Package-private: lets tests use a small reader cache (see D-26 for making it configurable). */
    Search(DbComponentProvider dbComponentProvider, int readerCacheSize) {
        this.dbComponentProvider = dbComponentProvider;
        this.kvCache = Caffeine.newBuilder()
                .maximumWeight(dbComponentProvider.getKeyValueCacheSize())
                // Each entry really holds the key twice: the CacheKey's own copy, and the KVUnit's (key + value).
                .weigher((CacheKey k, KVUnit v) -> k.bytes.length + v.getUnitSize())
                .build(k -> findKeyInternal(k.bytes));
        this.readerCache = new SafeCache<>(readerCacheSize, this::getFinder);
        this.secondaryMem = new ImmutableMemTable(new TreeMap<>(dbComponentProvider.getComparator()), 0);
        this.readerStats = new ConcurrentHashMap<>();
    }

    private Finder getFinder(SSTInfo sst) {
        try {
            // Codec first: if it can't be built, no reader has been opened yet, so nothing leaks.
            var codec = dbComponentProvider.getCompressionStrategy(sst.getCompressionStrategy());
            return new Finder(sst.getPointers(), dbComponentProvider.getIOReader(sst.getSstPath()),
                    sst.getSingleClusterSize(), codec, dbComponentProvider.getComparator());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public KVUnit findKey(byte[] key) {
        long stamp = lock.readLock();
        try {
            return kvCache.get(CacheKey.copyOf(key));
        } finally {
            lock.unlockRead(stamp);
        }
    }

    private KVUnit findKeyInternal(byte[] key) throws Exception {
        // Note: is locked by the kvCache.
        KVUnit kvUnit = secondaryMem.get(key);
        if (kvUnit != null) {
            return kvUnit;
        }

        long keyChecksum = getKeyChecksum(key);

        int nFileSeekRequired = 0;

        for (SSTInfo sstInfo : tableView) {
            if (sstInfo.getSstKeyRange().inRange(key) && sstInfo.mightContainElement(key)) {
                nFileSeekRequired++;
                Finder finder = readerCache.get(sstInfo);
                try {
                    var unit = finder.find(key, keyChecksum);
                    if (unit != null) {
                        readerStats.merge(nFileSeekRequired, 1L, Long::sum);
                        return unit;
                    }
                } finally {
                    readerCache.release(sstInfo);
                }
            }
        }
        return null;
    }

    public Collection<SSTInfo> getAllSSTsWithKey(byte[] key, Level fromLevel) throws Exception {
        long stamp = lock.readLock();
        try {
            var keyChecksum = getKeyChecksum(key);
            var ssts = new ArrayList<SSTInfo>();
            for (SSTInfo sstInfo : tableView) {
                if (sstInfo.getLevel().isLowerLevelComparedTo(fromLevel)) {
                    continue;
                }
                if (sstInfo.getSstKeyRange().inRange(key) && sstInfo.mightContainElement(key)) {
                    Finder finder = readerCache.get(sstInfo);
                    try {
                        var unit = finder.find(key, keyChecksum);
                        if (unit != null) {
                            ssts.add(sstInfo);
                        }
                    } finally {
                        readerCache.release(sstInfo); // D-04: a held reader can never be evicted
                    }
                }
            }
            return ssts;
        } finally {
            lock.unlockRead(stamp);
        }
    }

    public void addSecondaryMemtable(ImmutableMem<byte[], KVUnit> mem) {
        // D-15: check the argument (it used to check the field), before any state changes.
        Objects.requireNonNull(mem, "Secondary memtable can't be null");
        long stamp = lock.writeLock();
        try {
            this.secondaryMem = mem;
            // These are the latest values of these keys: discard any older copies cached from SSTs.
            kvCache.invalidateAll(mem.getkeySet().stream().map(CacheKey::copyOf).toList());
        } finally {
            lock.unlockWrite(stamp);
        }
    }

    public void addAndRemoveSST(Collection<SSTInfo> added, Collection<SSTInfo> toRemove) {
        long writeStamp = lock.writeLock();
        try {
            tableView.addAll(added);
            tableView.removeAll(toRemove);
            readerCache.evictAll(toRemove);
            kvCache.invalidateAll();
            kvCache.cleanUp();
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            lock.unlockWrite(writeStamp);
        }
    }

    public Map<Integer, Long> getReaderStats() {
        return Map.copyOf(readerStats);
    }

    private static long getKeyChecksum(byte[] key) {
        Checksum checksum = crc32cThreadLocal.get();
        checksum.reset();
        checksum.update(key);
        return checksum.getValue();
    }

    /**
     * Cache key with content equality (D-08). A raw {@code byte[]} compares by identity, so the cache never hit for
     * callers passing a new array, and invalidating by key did nothing. The bytes are copied so a caller reusing its
     * buffer after a lookup can't change a key already in the cache.
     */
    private static final class CacheKey {
        private final byte[] bytes;
        private final int hash;

        private CacheKey(byte[] bytes) {
            this.bytes = bytes;
            this.hash = Arrays.hashCode(bytes);
        }

        static CacheKey copyOf(byte[] key) {
            return new CacheKey(key.clone());
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof CacheKey other && hash == other.hash && Arrays.equals(bytes, other.bytes));
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    @Override
    public void close() throws Exception {
        long writeStamp = lock.writeLock();
        try {
            kvCache.invalidateAll();
            kvCache.cleanUp();
            readerCache.close();
        } finally {
            lock.unlockWrite(writeStamp);
        }
    }
}