"""Create a deterministic large C declaration fixture and compiler AST."""
import argparse
from pathlib import Path
import subprocess

p = argparse.ArgumentParser()
p.add_argument("output", type=Path)
p.add_argument("--clang", default="clang")
p.add_argument("--exports", type=int, default=192)
p.add_argument("--include-declarations", type=int, default=400)
a = p.parse_args()
if not 1 <= a.exports <= 4000 or not 0 <= a.include_declarations <= 4000:
    p.error("fixture size outside 1..4000 exports / 0..4000 include declarations")
a.output.mkdir(parents=True, exist_ok=False)
noise = "".join(
    f"static inline int internal_{i}(int x) {{ int y=x; for(int j=0;j<4;j++) {{ if ((y&1)==0) y^=j; else y+=j; }} return y; }}\n"
    for i in range(a.include_declarations))
(a.output / "include.h").write_text(noise, encoding="ascii", newline="\n")
decls = ['#include <stdint.h>\n#include <stddef.h>\n#include <stdbool.h>\n#include "include.h"\n']
ir = []
for i in range(a.exports):
    name = f"export_{i}"
    variants = [
        ("int32_t", "int32_t a, int64_t b", "i32", "i32 %p0, i64 %p1"),
        ("bool", "bool a, bool b", "zeroext i1", "i1 zeroext %p0, i1 zeroext %p1"),
        ("int64_t", "const uint8_t *data_ptr, size_t data_len", "i64", "ptr readonly %p0_ptr, i64 %p0_len"),
        ("void", "const uint8_t *src_ptr, size_t src_len, uint8_t *dst_ptr, size_t dst_len",
         "void", "ptr readonly %p0_ptr, i64 %p0_len, ptr %p1_ptr, i64 %p1_len"),
        ("double", "double a, float b", "double", "double %p0, float %p1"),
    ]
    ret, args, ir_ret, ir_args = variants[i % len(variants)]
    decls.append(f"extern {ret} {name}({args});\n")
    ir.append(f"define dllexport ccc {ir_ret} @{name}({ir_args}) #0 {{\n")
(a.output / "exports.h").write_text("".join(decls), encoding="ascii", newline="\n")
# Synthetically scaled signature lines; not a linked native image.
(a.output / "exports.txt").write_text("".join(ir), encoding="ascii", newline="\n")
with (a.output / "ast.json").open("wb") as ast:
    subprocess.run([a.clang, "-std=c11", "-x", "c", "-Xclang", "-ast-dump=json", "-fsyntax-only",
                    str(a.output / "exports.h")], stdout=ast, check=True)
print(f"Actual Clang AST: {a.exports} primary exports, {a.include_declarations} included inline bodies, "
      f"{(a.output / 'ast.json').stat().st_size} bytes")
