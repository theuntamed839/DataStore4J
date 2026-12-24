# Compression golden fixtures

Each file holds (input, compressed) pairs, one base64 line each, written by the codec version that databases used
**before** an upgrade. The tests decode them with today's code and require the original bytes back, so an upgrade can't
silently make existing databases unreadable.

| File | Written by | Test |
|---|---|---|
| `lz4-java-1.8.0-native-golden.txt` | `org.lz4:lz4-java:1.8.0`, `LZ4Factory.nativeInstance()` + `LZ4CompressorWithLength(fastCompressor())` (what `Lz4Compression` did before D-14) | `Lz4CompressionTest` |
| `snappy-java-1.1.8.4-golden.txt` | `org.xerial.snappy:snappy-java:1.1.8.4`, `Snappy.compress` | `SnappyCompressionTest` |

Inputs, in order: compressible text (100 `key-i value-(i*7);` entries), 600 random bytes (`new Random(14)`), empty.

Never regenerate a fixture with a newer library: that would test the new code against itself. To add one before a future
upgrade, run a generator like this with the **old** jar, then commit its output:

```java
// java -cp lz4-java-1.8.0.jar Golden.java > lz4-java-1.8.0-native-golden.txt
import net.jpountz.lz4.*;
import java.util.*;

public class Golden {
    public static void main(String[] a) throws Exception {
        var c = new LZ4CompressorWithLength(LZ4Factory.nativeInstance().fastCompressor());
        // For Snappy (snappy-java-1.1.8.4.jar): org.xerial.snappy.Snappy.compress(in)
        var sb = new StringBuilder();
        for (int i = 0; i < 100; i++) sb.append("key-").append(i).append(" value-").append(i * 7).append(';');
        byte[] random = new byte[600];
        new Random(14).nextBytes(random);
        for (byte[] in : List.of(sb.toString().getBytes("UTF-8"), random, new byte[0])) {
            System.out.println(Base64.getEncoder().encodeToString(in));
            System.out.println(Base64.getEncoder().encodeToString(c.compress(in)));
        }
    }
}
```
