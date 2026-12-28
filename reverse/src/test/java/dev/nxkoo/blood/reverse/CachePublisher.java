package dev.nxkoo.blood.reverse;

import java.nio.file.Files;
import java.nio.file.Path;

/** Standalone subprocess used to qualify atomic cache admission across JVMs. */
public final class CachePublisher {
    private CachePublisher() {}
    public static void main(String[] args) throws Exception {
        var cache = AotCache.open(Path.of(args[0]), args[1]);
        Path selected = cache.publish(args[2], Path.of(args[3]));
        Files.copy(selected, Path.of(args[4]));
    }
}
