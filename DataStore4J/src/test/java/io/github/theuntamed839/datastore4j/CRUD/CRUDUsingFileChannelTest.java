package io.github.theuntamed839.datastore4j.CRUD;

import io.github.theuntamed839.datastore4j.db.DataStore4J;
import io.github.theuntamed839.datastore4j.db.DbOptions;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Tag;

@Tag("disk") // writes real files: excluded from the default run, see the pom
public class CRUDUsingFileChannelTest extends CRUDTest {
    @Override
    protected Path getDBPath() throws IOException {
        return Files.createTempDirectory("CorrectnessUsingFileChannelTest_" + Instant.now().toEpochMilli());
    }

    @Override
    protected boolean shouldDisableMMap() {
        return true;
    }

    @Test
    public void testOpeningDbOnSameDirectoryRaisesError() throws Exception {
        var dbPath = getDBPath();
        try (var _ = new DataStore4J(dbPath, new DbOptions())) {
            Assertions.assertThrows(IllegalStateException.class, () -> {
                try (var _ = new DataStore4J(dbPath, new DbOptions())) {
                }
            });
        }
    }
}
