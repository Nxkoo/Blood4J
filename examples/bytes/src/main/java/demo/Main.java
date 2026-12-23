package demo;

import demo.bindings.ByteOps;
import java.lang.foreign.Arena;

public final class Main {
    public static void main(String[] args) {
        byte[] data = {0, 7, 0, -1};
        System.out.println(ByteOps.countNonZero(data));
        try (var arena = Arena.ofConfined()) {
            var buffer = arena.allocate(4);
            buffer.fill((byte) 0);
            ByteOps.invert(buffer);
            System.out.println(ByteOps.countNonZero(buffer));
        }
    }
}
