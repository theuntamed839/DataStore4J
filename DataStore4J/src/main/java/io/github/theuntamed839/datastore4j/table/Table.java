package io.github.theuntamed839.datastore4j.table;

import io.github.theuntamed839.datastore4j.compression.SnappyCompression;
import io.github.theuntamed839.datastore4j.constants.DBConstant;
import io.github.theuntamed839.datastore4j.level.Level;
import com.google.common.base.Preconditions;
import io.github.theuntamed839.datastore4j.search.Search;
import io.github.theuntamed839.datastore4j.sstIO.Intermediate;
import io.github.theuntamed839.datastore4j.sstIO.SSTFileHelper;
import io.github.theuntamed839.datastore4j.sstIO.SSTHeader;
import io.github.theuntamed839.datastore4j.db.DbComponentProvider;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.stream.Collectors;
import java.lang.System.Logger;
/*
TODO: we should find a strategy which avoids creating too many SST files in the same folder, surely there would be some limit how many files can a directory hold.
 */

public class Table {
    private static final Logger logger = System.getLogger(Table.class.getName());
    private final Map<Level, SortedSet<SSTInfo>> levelToFilesMap = new HashMap<>();
    private final SSTFileNamer sstFileNamer;
    private final Search search;
    private final DbComponentProvider dbComponentProvider;

    public Table(Path dbPath, Search search, DbComponentProvider dbComponentProvider) {
        this.sstFileNamer = new SSTFileNamer(dbPath);
        this.search = search;
        this.dbComponentProvider = dbComponentProvider;
        fillLevels();
    }

    private void fillLevels() {
        Set<SSTFileNameMeta> validSSTFiles = sstFileNamer.getValidSSTFiles();
        for (SSTFileNameMeta sstMeta : validSSTFiles) {
            var sstInfo = SSTFileHelper.getSSTInfo(sstMeta, dbComponentProvider);
            if (sstInfo.getCompressionStrategy() == DBConstant.COMPRESSION_TYPE.SNAPPY) {
                // D-14: snappy-java is optional. Refuse to open rather than fail (and retry) on every read of this SST.
                SnappyCompression.requireAvailable();
            }
            Level level = sstInfo.getLevel();
            levelToFilesMap.computeIfAbsent(level, k -> new ConcurrentSkipListSet<>()).add(sstInfo);
        }
        search.addAndRemoveSST(
                levelToFilesMap.values().stream().flatMap(Set::stream).collect(Collectors.toSet()),
                Collections.emptyList()
        );
    }

    public synchronized void addToTheTableAndDelete(List<Intermediate> intermediatesToAdd, Collection<SSTInfo> toRemove) throws IOException {
        Preconditions.checkArgument(intermediatesToAdd.stream().map(Intermediate::sstHeader).map(SSTHeader::getLevel).distinct().count() <= 1,
                "All intermediates must be of the same level");
        toRemove.stream()
                .filter(info -> !levelToFilesMap.getOrDefault(info.getLevel(), Collections.emptySortedSet()).contains(info))
                .findFirst()
                .ifPresent(info -> {
                    throw new IllegalArgumentException("Trying to remove SST that is not in the table: " +
                            info.getSstPath().toAbsolutePath());
                });

        SortedSet<SSTInfo> added = Collections.emptySortedSet();
        if (!intermediatesToAdd.isEmpty()) {
            // when all the files had only deleted entries, which also didn't appear in the further levels.
            // that's why result is empty. but we still need to remove the old ssts.
            added = addToTheTable(intermediatesToAdd);
        }
        search.addAndRemoveSST(added, toRemove);
        removeSST(toRemove);
    }

    public SortedSet<SSTInfo> getSSTInfoSet(Level level) {
        return Collections.unmodifiableSortedSet(levelToFilesMap.getOrDefault(level, Collections.emptySortedSet()));
    }

    public int getNumberOfFilesInLevel(Level level) {
        return levelToFilesMap.getOrDefault(level, Collections.emptySortedSet()).size();
    }

    private SortedSet<SSTInfo> addToTheTable(List<Intermediate> intermediates) throws IOException {
        Level level = intermediates.getFirst().sstHeader().getLevel();
        SortedSet<SSTInfo> ssts = new TreeSet<>();
        for (Intermediate inter : intermediates) {
            SSTFileNameMeta meta = sstFileNamer.nextSst(level);
            Files.move(inter.path(), meta.path(), StandardCopyOption.ATOMIC_MOVE);
            SSTInfo info = new SSTInfo(
                    inter.sstHeader(),
                    inter.pointers(),
                    inter.filter(),
                    meta
            );
            ssts.add(info);
        }
        levelToFilesMap.computeIfAbsent(level, k -> new ConcurrentSkipListSet<>()).addAll(ssts);
        return ssts;
    }

    private void removeSST(Collection<SSTInfo> ssts) {
        // Oldest data first: deeper levels, then within a level the lowest file number (SSTInfo's natural order is
        // the reverse). A crash part-way through then leaves only the newest inputs, which agree with the merged
        // outputs. Deleting newest first left older inputs in L0 shadowing the outputs: stale values, lost keys and
        // deleted keys coming back after a process crash (found by CrashRecoveryModelTest). The manifest (plan 02,
        // PR C) makes add-and-remove atomic.
        List<SSTInfo> oldestFirst = new ArrayList<>(ssts);
        oldestFirst.sort(Comparator.reverseOrder());
        for (SSTInfo info : oldestFirst) {
            Level level = info.getLevel();
            levelToFilesMap.get(level).remove(info);
            try {
                Files.deleteIfExists(info.getSstPath());
            } catch (Exception e) {
                logger.log(Logger.Level.ERROR, String.format("Failed to delete SST file: %s message: %s", info.getSstPath().toAbsolutePath(), e.getMessage()));
            }
        }
    }
}
