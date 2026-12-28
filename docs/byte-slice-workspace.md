# Explicit reusable byte-array workspace

For ordinary bindings, keep using the existing heap-array or native-memory overload. Their copy, alias and trap semantics are unchanged.

For a measured workload that repeatedly passes larger copied arrays, allocate a **bounded** `dev.nxkoo.blood.ByteSliceWorkspace` on the owning platform thread and reuse it across calls. When a generated binding offers its explicit workspace overload, pass the workspace as the leading argument. The ordinary overload does not opt in.

The lower-level API also works with a verified ABI and a grouped attached session:

```java
try (var workspace = new ByteSliceWorkspace(Math.max(1, buffer.length));
     var session = library.attach()) {
    for (int iteration = 0; iteration < iterations; iteration++) {
        try (var call = workspace.open()) {
            var nativeBytes = call.borrow(buffer, true);
            int result = (int) stamp.invokeExact(nativeBytes, nativeBytes.byteSize(), value);
            session.checkTrap("stamp");
            call.commit();
        }
    }
}
```

The native method must match the verified C ABI. Use `--enable-native-access=ALL-UNNAMED` (or the corresponding named-module access) for FFM. The workspace capacity is the maximum total copied-array lengths held in a single call (each empty array reserves one byte); exceed it and the borrow fails rather than growing or silently allocating another slab. Distinct copied arrays have independent storage.

- Only one call lease may be open at a time; both the workspace and lease belong to their creating platform thread.
- Every lease invalidates its copied FFM segment scopes on close, even when the backing addresses are reused later. Native code must not retain a slice beyond the call.
- Read-only copied arrays are snapshots, never committed back. Mutable copied arrays are copied back only on explicit successful `commit()`. Check the Blood trap first; if a native call is refused, close without committing and the Java arrays remain unchanged.
- Direct native memory borrows remain zero-copy and caller-owned. They do not consume workspace capacity, and any native writes are immediately visible, including writes made before a trap.
- Mutable aliases are rejected with the existing FFM overlap semantics, including actual backing overlap if a copied workspace view is manually borrowed as native memory. Close the lease before closing its workspace. The reusable storage is released on workspace close; there is no process-wide or thread-local pool.

Reuse can materially reduce native-allocation and zero-initialization overhead on larger repeated copies; it can cost more for tiny inputs. Do not automatically apply it everywhere or use it for a workload that is already zero-copy. Benchmark on representative data. The [buffer probe](../benchmarks/buffers/README.md) includes readonly, mutable, mixed-buffer and full-checksum workloads with independent result verification.
