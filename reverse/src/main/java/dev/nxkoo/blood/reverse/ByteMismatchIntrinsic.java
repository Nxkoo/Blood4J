package dev.nxkoo.blood.reverse;

import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.TypeKind;

/** One opt-in SDK intrinsic. Never selects a library method by source spelling or name alone. */
final class ByteMismatchIntrinsic {
    private ByteMismatchIntrinsic() {}
    static boolean matches(Element symbol) {
        if (!(symbol instanceof ExecutableElement m) || !m.getSimpleName().contentEquals("mismatch")
                || !m.getModifiers().contains(Modifier.STATIC) || m.isVarArgs()
                || !m.getTypeParameters().isEmpty() || m.getReturnType().getKind()!=TypeKind.INT
                || !(m.getEnclosingElement() instanceof TypeElement t)
                || !t.getQualifiedName().contentEquals("java.util.Arrays")
                || !(t.getEnclosingElement() instanceof PackageElement pkg)
                || !(pkg.getEnclosingElement() instanceof ModuleElement module)
                || !module.getQualifiedName().contentEquals("java.base")) return false;
        return m.getParameters().size()==2 && m.getParameters().stream().allMatch(
                p -> p.asType() instanceof ArrayType arr && arr.getComponentType().getKind()==TypeKind.BYTE);
    }

    // Uses Blood's portable SIMD abstraction, not raw architecture-specific assembly. The CLI profile
    // opts in explicitly; qualify each target separately before enabling this path by default.
    static final String HELPER = """

            priv fn jrt_bytes_mismatch(a: [u8], b: [u8]) -> i32 {
                let end = if a.len() < b.len() { a.len() } else { b.len() }
                let i: u64 = 0u64
                while end - i >= 64u64 {
                    let x0 = std.simd.u8x32.load_slice(a, i)
                    let y0 = std.simd.u8x32.load_slice(b, i)
                    let x1 = std.simd.u8x32.load_slice(a, i + 32u64)
                    let y1 = std.simd.u8x32.load_slice(b, i + 32u64)
                    let m0 = std.simd.boolx32.bitmask(x0 != y0)
                    let m1 = std.simd.boolx32.bitmask(x1 != y1)
                    if (m0 | m1) != 0u32 {
                        if m0 != 0u32 { return (i + std.u32.trailing_zeros(m0).to_u64()).to_i32() }
                        return (i + 32u64 + std.u32.trailing_zeros(m1).to_u64()).to_i32()
                    }
                    i += 64u64
                }
                while i < end {
                    if a[i] != b[i] { return i.to_i32() }
                    i += 1u64
                }
                if a.len() == b.len() { -1i32 } else { end.to_i32() }
            }
            """;
    // A targeted, separately selected strategy. The baseline remains unchanged.
    static final String TAIL_HELPER = """

            priv fn jrt_bytes_mismatch(a: [u8], b: [u8]) -> i32 {
                let end = if a.len() < b.len() { a.len() } else { b.len() }
                let i: u64 = 0u64
                while end - i >= 64u64 {
                    let x0 = std.simd.u8x32.load_slice(a, i)
                    let y0 = std.simd.u8x32.load_slice(b, i)
                    let x1 = std.simd.u8x32.load_slice(a, i + 32u64)
                    let y1 = std.simd.u8x32.load_slice(b, i + 32u64)
                    let m0 = std.simd.boolx32.bitmask(x0 != y0)
                    let m1 = std.simd.boolx32.bitmask(x1 != y1)
                    if (m0 | m1) != 0u32 {
                        if m0 != 0u32 { return (i + std.u32.trailing_zeros(m0).to_u64()).to_i32() }
                        return (i + 32u64 + std.u32.trailing_zeros(m1).to_u64()).to_i32()
                    }
                    i += 64u64
                }
                if end - i >= 32u64 {
                    let ax = std.simd.u8x32.load_slice(a, i)
                    let bx = std.simd.u8x32.load_slice(b, i)
                    let mask = std.simd.boolx32.bitmask(ax != bx)
                    if mask != 0u32 { return (i + std.u32.trailing_zeros(mask).to_u64()).to_i32() }
                    i += 32u64
                }
                if end - i >= 16u64 {
                    let ax = std.simd.u8x16.load_slice(a, i)
                    let bx = std.simd.u8x16.load_slice(b, i)
                    let mask = std.simd.boolx16.bitmask(ax != bx)
                    if mask != 0u32 { return (i + std.u32.trailing_zeros(mask).to_u64()).to_i32() }
                    i += 16u64
                }
                // The last sixteen bytes overlap only an already-equal prefix.
                if end - i >= 8u64 && i != 0u64 {
                    let last = end - 16u64
                    let ax = std.simd.u8x16.load_slice(a, last)
                    let bx = std.simd.u8x16.load_slice(b, last)
                    let mask = std.simd.boolx16.bitmask(ax != bx)
                    if mask != 0u32 { return (last + std.u32.trailing_zeros(mask).to_u64()).to_i32() }
                    return if a.len() == b.len() { -1i32 } else { end.to_i32() }
                }
                while i < end {
                    if a[i] != b[i] { return i.to_i32() }
                    i += 1u64
                }
                if a.len() == b.len() { -1i32 } else { end.to_i32() }
            }
            """;
}
