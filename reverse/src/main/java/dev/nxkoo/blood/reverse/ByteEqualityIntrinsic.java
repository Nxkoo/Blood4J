package dev.nxkoo.blood.reverse;

import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.TypeKind;

/** Targeted non-null, read-only byte-array equality intrinsic; no spelling-based matching. */
final class ByteEqualityIntrinsic {
    private ByteEqualityIntrinsic() {}

    static boolean matches(Element symbol) {
        if (!(symbol instanceof ExecutableElement m) || !m.getSimpleName().contentEquals("equals")
                || !m.getModifiers().contains(Modifier.STATIC) || m.isVarArgs()
                || !m.getTypeParameters().isEmpty() || m.getReturnType().getKind()!=TypeKind.BOOLEAN
                || !(m.getEnclosingElement() instanceof TypeElement t)
                || !t.getQualifiedName().contentEquals("java.util.Arrays")
                || !(t.getEnclosingElement() instanceof PackageElement pkg)
                || !(pkg.getEnclosingElement() instanceof ModuleElement module)
                || !module.getQualifiedName().contentEquals("java.base")) return false;
        return m.getParameters().size()==2 && m.getParameters().stream().allMatch(
                p -> p.asType() instanceof ArrayType arr && arr.getComponentType().getKind()==TypeKind.BYTE);
    }

    // One mask per 128-byte block: equality does not need the first differing position.
    // Every load is in bounds; the last sixteen bytes may overlap only a previously
    // verified prefix. This is not a constant-time cryptographic comparison.
    static final String HELPER = """

            priv fn jrt_bytes_equals(a: [u8], b: [u8]) -> bool {
                if a.len() != b.len() { return false }
                let end = a.len()
                if end < 16u64 {
                    // For a short equal-length pair, two overlapping word loads cover the
                    // entire array while each individual read stays within its length.
                    if end >= 8u64 {
                        let tail=end-8u64
                        return ((std.bytes.load_u64_le(a,0u64) ^ std.bytes.load_u64_le(b,0u64)) |
                            (std.bytes.load_u64_le(a,tail) ^ std.bytes.load_u64_le(b,tail))) == 0u64
                    }
                    if end >= 4u64 {
                        let tail=end-4u64
                        return ((std.bytes.load_u32_le(a,0u64) ^ std.bytes.load_u32_le(b,0u64)) |
                            (std.bytes.load_u32_le(a,tail) ^ std.bytes.load_u32_le(b,tail))) == 0u32
                    }
                    if end >= 2u64 {
                        let tail=end-2u64
                        return ((std.bytes.load_u16_le(a,0u64) ^ std.bytes.load_u16_le(b,0u64)) |
                            (std.bytes.load_u16_le(a,tail) ^ std.bytes.load_u16_le(b,tail))) == 0u16
                    }
                    if end == 1u64 { return a[0u64] == b[0u64] }
                    return true
                }
                let zero32 = std.simd.u8x32.splat(0u8)
                let i: u64 = 0u64
                while end - i >= 128u64 {
                    let d0 = std.simd.u8x32.load_slice(a, i) ^ std.simd.u8x32.load_slice(b, i)
                    let d1 = std.simd.u8x32.load_slice(a, i + 32u64) ^ std.simd.u8x32.load_slice(b, i + 32u64)
                    let d2 = std.simd.u8x32.load_slice(a, i + 64u64) ^ std.simd.u8x32.load_slice(b, i + 64u64)
                    let d3 = std.simd.u8x32.load_slice(a, i + 96u64) ^ std.simd.u8x32.load_slice(b, i + 96u64)
                    if std.simd.boolx32.bitmask((d0 | d1 | d2 | d3) != zero32) != 0u32 { return false }
                    i += 128u64
                }
                while end - i >= 32u64 {
                    let x = std.simd.u8x32.load_slice(a, i)
                    let y = std.simd.u8x32.load_slice(b, i)
                    if std.simd.boolx32.bitmask(x != y) != 0u32 { return false }
                    i += 32u64
                }
                if end - i >= 16u64 {
                    let x = std.simd.u8x16.load_slice(a, i)
                    let y = std.simd.u8x16.load_slice(b, i)
                    if std.simd.boolx16.bitmask(x != y) != 0u32 { return false }
                    i += 16u64
                }
                if i < end {
                    let last = end - 16u64
                    let x = std.simd.u8x16.load_slice(a, last)
                    let y = std.simd.u8x16.load_slice(b, last)
                    return std.simd.boolx16.bitmask(x != y) == 0u32
                }

                true
            }
            """;
}
