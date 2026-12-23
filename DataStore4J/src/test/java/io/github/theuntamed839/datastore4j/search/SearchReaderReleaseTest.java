package io.github.theuntamed839.datastore4j.search;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import io.github.theuntamed839.datastore4j.db.DbComponentProvider;
import io.github.theuntamed839.datastore4j.db.DbOptions;
import io.github.theuntamed839.datastore4j.db.KVUnit;
import io.github.theuntamed839.datastore4j.level.Level;
import io.github.theuntamed839.datastore4j.sstIO.SSTPersist;
import io.github.theuntamed839.datastore4j.table.SSTInfo;
import io.github.theuntamed839.datastore4j.table.Table;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regression test for D-04: {@code Search.getAllSSTsWithKey} acquired a reader from the reader cache for every matching
 * SST but never released it. Compaction calls it once per tombstone, so held readers piled up. Held readers can't be
 * evicted, and once the cache was full of them every lookup failed with "unable to evict".
 */
class SearchReaderReleaseTest {

    @Test
    void getAllSSTsWithKeyReleasesTheReadersItAcquires() throws Exception {
        // The smallest reader cache SafeCache allows, and more SSTs than it can hold.
        int cacheSize = Runtime.getRuntime().availableProcessors() * 2;
        int sstCount = cacheSize * 2;

        var options = new DbOptions();
        options.disallowUseOfMMap();
        var provider = new DbComponentProvider(options);
        var search = new Search(provider, cacheSize);

        try (var fs = Jimfs.newFileSystem(Configuration.unix())) {
            var dbPath = Files.createDirectory(fs.getPath("/db"));
            var table = new Table(dbPath, search, provider);
            var persist = new SSTPersist(table, dbPath, provider);
            for (int i = 0; i < sstCount; i++) {
                persist.writeSingleFile(Level.LEVEL_ZERO, 1, List.of(new KVUnit(key(i), key(i))).iterator());
            }

            // Each call opens the reader of one more SST. Before the fix, every one stayed held, so once the cache
            // was over its limit, the next acquire threw "Reference to values are still held, unable to evict".
            for (int i = 0; i < sstCount; i++) {
                Collection<SSTInfo> found = search.getAllSSTsWithKey(key(i), Level.LEVEL_ZERO);
                assertEquals(1, found.size(), "exactly one SST holds key-" + i);
            }
        } finally {
            search.close();
        }
    }

    private static byte[] key(int i) {
        return ("key-" + i).getBytes(StandardCharsets.UTF_8);
    }
}
