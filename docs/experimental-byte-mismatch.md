# Experimental two-buffer mismatch profiles

The scalar-v1 default and read-only-bytes-v1 do not enable these intrinsics.
Choose explicitly between:

| Profile | Algorithm and use |
| --- | --- |
| mismatch-simd-v1 | Full, bounded 64-byte blocks followed by a scalar remainder. It remains the general experimental baseline. |
| mismatch-simd-tail-v1 | Preserves the 64-byte scan and uses bounded 32-/16-byte loads in the remainder, targeted at short buffers (16–63 bytes) or workloads dominated by such tails. It is not a replacement for the baseline. |

Both accept only the two-array overload `java.util.Arrays.mismatch(byte[], byte[])` with the kernel's declared non-null immutable byte-array parameters. The frontend resolves java.base/java.util.Arrays and verifies the entire signature and qualifier; receiver expressions, constructors, other overloads and escaping arguments are rejected. Same *declared parameter* on both sides folds to -1 without removing the native length precondition. Distinct parameters are never guessed to alias.

Both return the first differing byte index, shorter length for a proper prefix, or -1 for equal buffers. Vector loads never read past the shorter sequence. The tail profile can safely overlap an already-equal prefix for its last block. The ABI requires non-null Java-sized immutable buffers; Java null and arbitrary mutable or concurrently modified input are excluded.

The tail strategy can regress very tiny (1–7 byte), block-aligned (64 byte) and some larger comparisons relative to the baseline. The native timing also depends on caller-side copying, repeated viewing and CPU/compiler combination. Qualify on representative data and sizes, including equal, early, middle and late mismatches and prefixes. No automatic selection, fallback, target-wide performance claim, or default promotion is implied. JVM callers should continue to use Arrays.mismatch when it wins their workload.
