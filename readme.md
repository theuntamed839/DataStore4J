# DataStore4J
A thread-safe, high-performance key-value store, built on an LSM-tree architecture inspired by [LevelDB](https://github.com/google/leveldb), and written entirely in Java.

<p align="center">
    <img src="DataStore4J_Logo.png" alt="DataStore4J logo" width="200">
</p>

### Features:
* Implemented entirely in Java: no JNI or native code by default (LZ4 compression is pure Java). Native code only if you opt in: JNI LZ4 or Snappy (see below).
* Thread-safe with concurrency support.
* Zero-configuration, fully embeddable library.
* Supports memory-mapped files for efficient OS-level management and FileChannel-based I/O for portability
* Uses Arena to map and unmap memory-mapped files, avoiding potential memory leaks.
* Uses Write-Ahead Logging (WAL) before memtable flush

### Getting started:

It is available in Maven Central as [io.github.theuntamed839:DataStore4J](https://central.sonatype.com/artifact/io.github.theuntamed839/DataStore4J).

### Maven:

```
<dependency>
    <groupId>io.github.theuntamed839</groupId>
    <artifactId>DataStore4J</artifactId>
    <version>0.1.0</version>
</dependency>
```
#### Gradle:

    implementation("io.github.theuntamed839:DataStore4J:0.1.0")

### Requirement:
* Java 22 or higher

### Optional: JNI LZ4
LZ4 runs on lz4-java's pure-Java implementation by default. If your values are large and compressible, its JNI
implementation is faster; for small values it's slower. It's bundled with lz4-java, so there's no extra dependency.

| Per value (in-memory JMH) | 512 B text | 4 KB text |
|---|---:|---:|
| Decompress, JNI vs pure Java | −30% | +57% |
| Compress, JNI vs pure Java | +9% | +15% |


```java
opt.setLz4Implementation(DBConstant.LZ4_IMPLEMENTATION.JNI);
```
It needs the native library for your platform; `setLz4Implementation` fails right away if it can't load. On JDK 24+,
run with `--enable-native-access=ALL-UNNAMED` to avoid the JDK's warning. Both produce the same format, so you can switch
either way on an existing database.

### Optional: Snappy compression
LZ4 (the default) and NONE need no extra dependencies. `COMPRESSION_TYPE.SNAPPY` uses
[snappy-java](https://github.com/xerial/snappy-java), which is native (JNI) code, so it is an optional dependency you add
yourself (it falls back to its own pure-Java mode if its native library can't load). You also need it to open a
database that was created with Snappy: without it, opening one fails with a message saying what to add.

```
<dependency>
    <groupId>org.xerial.snappy</groupId>
    <artifactId>snappy-java</artifactId>
    <version>1.1.10.13</version>
</dependency>
```
Without it, `setCompressionType(SNAPPY)` fails at once with a message saying what to add, before any data is written.

### Usage:

```java
import io.github.theuntamed839.datastore4j.db.DB;
import io.github.theuntamed839.datastore4j.db.DataStore4J;
import io.github.theuntamed839.datastore4j.db.DbOptions;
...

Path dbPath = Files.createDirectory(Path.of("PathForDB"));
DbOptions opt = new DbOptions();
DB db = new DataStore4J(dbPath, opt);

byte[] key = "key".getBytes();
byte[] value = "value".getBytes();

// write
db.put(key, value);

// read
byte[] result = db.get(key);

// update
db.put(key, "newValue".getBytes());

// delete
db.delete(key);

// get search stats
SearchStats searchStats = db.getSearchStats();

db.close();
```

### Docs:
* [Benchmarks](https://github.com/theuntamed839/DataStore4J/blob/main/BenchMark/readme.md)
* [Database Configuration Options](https://github.com/theuntamed839/DataStore4J/wiki/Database-Configuration-Options)
* [DB internals and Design](https://github.com/theuntamed839/DataStore4J/wiki)


### Limitations:
* Potential crash during compaction while adding files to the table, which may leave the database in an inconsistent state.
* Large keys (or occasional insertions of unusually large keys) can remain resident in memory if they happen to occupy critical pointer positions.
* Reader objects are managed without an LRU cache, which may lead to suboptimal memory utilization for large datasets.

### Planned Improvements
1. [ ] Replace the current Guava dependency with a custom internal Bloom filter implementation to minimize external dependencies.
2. [ ] Introduce smarter caching and eviction strategies for reader objects (e.g., LRU or adaptive policies).
3. [ ] Enhance crash recovery mechanisms to enable database restoration from any intermediate state.
4. [ ] Improve robustness for large datasets, including graceful handling of exceptions such as excessive open files or memory exhaustion.
5. [x] Provide configurable selection of LZ4 implementations via the API (`DbOptions.setLz4Implementation`).
6. [ ] [Implement a more efficient file search algorithm](https://github.com/theuntamed839/DataStore4J/blob/00c8de4c7551e1ae39052cb0fd3f5be8a9bd4c71/DataStore4J/src/main/java/io/github/theuntamed839/datastore4j/search/Search.java#L69)
7. [ ] Add support for custom key comparators.
8. [ ] Enhance concurrency, ensuring reads are fully independent of writes.
