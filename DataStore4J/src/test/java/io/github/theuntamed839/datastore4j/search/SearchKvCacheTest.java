package io.github.theuntamed839.datastore4j.search;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import io.github.theuntamed839.datastore4j.db.DbComponentProvider;
import io.github.theuntamed839.datastore4j.db.DbOptions;
import io.github.theuntamed839.datastore4j.db.KVUnit;
import io.github.theuntamed839.datastore4j.level.Level;
import io.github.theuntamed839.datastore4j.mem.ImmutableMemTable;
import io.github.theuntamed839.datastore4j.sstIO.SSTPersist;
import io.github.theuntamed839.datastore4j.table.Table;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * D-08: the key-value cache in {@link Search} was keyed by {@code byte[]}, which compares by identity, so a lookup
 * with a new array (every real caller) never hit, and {@code invalidateAll(keys)} invalidated nothing.
 *
 * <p>Making the cache hit means it now serves values, so these tests also pin that it never serves a stale one.
 */
class SearchKvCacheTest {

    private FileSystem fs;
    private DbComponentProvider provider;
    private Search search;
    private SSTPersist persist;

    @BeforeEach
    void setUp() throws Exception {
        var options = new DbOptions();
        options.disallowUseOfMMap();
        provider = new DbComponentProvider(options);
        search = new Search(provider);
        fs = Jimfs.newFileSystem(Configuration.unix());
        var dbPath = Files.createDirectory(fs.getPath("/db"));
        persist = new SSTPersist(new Table(dbPath, search, provider), dbPath, provider);
    }

    @AfterEach
    void tearDown() throws Exception {
        search.close();
        fs.close();
    }

    @Test
    void secondLookupWithAnEqualButDistinctArrayIsACacheHit() throws Exception {
        writeSst(new KVUnit(bytes("key"), bytes("v1")));

        assertArrayEquals(bytes("v1"), search.findKey(bytes("key")).getValue());
        assertArrayEquals(bytes("v1"), search.findKey(bytes("key")).getValue()); // a new, equal array

        // readerStats counts lookups answered from an SST. Before the fix both lookups went to the SST (2).
        assertEquals(1L, sstLookups(), "the second lookup must be served from the cache");
    }

    @Test
    void flushedNewerValueReplacesTheCachedOne() throws Exception {
        writeSst(new KVUnit(bytes("key"), bytes("v1")));
        assertArrayEquals(bytes("v1"), search.findKey(bytes("key")).getValue()); // now cached

        // A newer value arrives through a flush (it becomes the secondary memtable).
        var newer = new TreeMap<byte[], KVUnit>(provider.getComparator());
        newer.put(bytes("key"), new KVUnit(bytes("key"), bytes("v2")));
        search.addSecondaryMemtable(new ImmutableMemTable(newer, 0));

        assertArrayEquals(bytes("v2"), search.findKey(bytes("key")).getValue(), "stale cached value served");
    }

    @Test
    void flushedDeleteReplacesTheCachedValue() throws Exception {
        writeSst(new KVUnit(bytes("key"), bytes("v1")));
        assertArrayEquals(bytes("v1"), search.findKey(bytes("key")).getValue()); // now cached

        var newer = new TreeMap<byte[], KVUnit>(provider.getComparator());
        newer.put(bytes("key"), new KVUnit(bytes("key"))); // tombstone
        search.addSecondaryMemtable(new ImmutableMemTable(newer, 0));

        KVUnit found = search.findKey(bytes("key"));
        assertEquals(true, found.isTombStone(), "deleted key must not come back from the cache");
    }

    @Test
    void mutatingTheCallersKeyArrayAfterALookupDoesNotCorruptTheCache() throws Exception {
        writeSst(new KVUnit(bytes("key-a"), bytes("va")), new KVUnit(bytes("key-b"), bytes("vb")));

        byte[] callerKey = bytes("key-a");
        assertArrayEquals(bytes("va"), search.findKey(callerKey).getValue());
        callerKey[4] = 'b'; // the caller reuses its buffer: now "key-b"

        assertArrayEquals(bytes("va"), search.findKey(bytes("key-a")).getValue());
        assertArrayEquals(bytes("vb"), search.findKey(bytes("key-b")).getValue());
    }

    /**
     * D-15: the null check tested the field instead of the argument, so a null memtable passed the check, was stored,
     * and only then failed; every later lookup threw NullPointerException.
     */
    @Test
    void nullSecondaryMemtableIsRejectedAndLeavesSearchUsable() throws Exception {
        writeSst(new KVUnit(bytes("key"), bytes("v1")));

        assertThrows(NullPointerException.class, () -> search.addSecondaryMemtable(null));

        assertArrayEquals(bytes("v1"), search.findKey(bytes("key")).getValue(), "search must still work");
    }

    @Test
    void absentKeyIsNotCachedAsPresent() throws Exception {
        writeSst(new KVUnit(bytes("key"), bytes("v1")));
        assertNull(search.findKey(bytes("missing")));
        assertNull(search.findKey(bytes("missing")));
    }

    private void writeSst(KVUnit... units) throws Exception {
        persist.writeSingleFile(Level.LEVEL_ZERO, units.length, List.of(units).iterator());
    }

    private long sstLookups() {
        return search.getReaderStats().values().stream().mapToLong(Long::longValue).sum();
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
