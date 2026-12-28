package dev.nxkoo.blood.reverse;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;

import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Compiles the supported, pure Java kernel language to Blood source. Uses the JDK compiler
 * to resolve types, names and promotions; unsupported Java fails before any output is returned.
 * This is a source compiler, not a JVM, and never loads or executes the supplied Java class.
 */
public final class JavaToBlood {
    private JavaToBlood() {}

    /** Explicit source profiles; the default rejects every array type. */
    public enum Profile {
        SCALAR_V1("scalar-v1"), SCALAR_BRANCHLESS_V1("scalar-branchless-v1"),
        READ_ONLY_BYTES_V1("read-only-bytes-v1"),
        MISMATCH_SIMD_V1("mismatch-simd-v1"), MISMATCH_SIMD_TAIL_V1("mismatch-simd-tail-v1"),
        EQUALS_SIMD_V1("equals-simd-v1");
        private final String id;
        Profile(String id) { this.id=id; }
        public String id() { return id; }
        boolean supportsBytes() { return this == READ_ONLY_BYTES_V1 || supportsMismatch() || supportsEquality(); }
        boolean supportsEquality() { return this == EQUALS_SIMD_V1; }
        boolean supportsMismatch() { return this == MISMATCH_SIMD_V1 || this == MISMATCH_SIMD_TAIL_V1; }
    }

    /** A callable export. Types are canonical Java primitive names in declaration order. */
    public record Method(String name, String symbol, String result, List<String> parameters) {
        public Method { parameters = List.copyOf(parameters); }
    }
    /** Complete Blood source and the exact exports needed by the package's FFI allow-list. */
    public record Translation(String source, List<Method> methods) {
        public Translation { methods = List.copyOf(methods); }
    }

    /** Compiles one fully qualified top-level class. */
    public static String translate(Path source, String qualifiedClass) throws IOException {
        return compile(source, qualifiedClass).source();
    }

    /** Compiles one class using the specified source profile. */
    public static String translate(Path source, String qualifiedClass, Profile profile) throws IOException {
        return compile(source, qualifiedClass, profile).source();
    }

    /** Compiles one class and returns the public ABI along with its source. Requires a JDK. */
    public static Translation compile(Path source, String qualifiedClass) throws IOException {
        return compile(source, qualifiedClass, Profile.SCALAR_V1);
    }

    /** Compiles using an explicit source profile with a fixed native ABI. */
    public static Translation compile(Path source, String qualifiedClass, Profile profile) throws IOException {
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(qualifiedClass, "qualifiedClass");
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalStateException("A full JDK is required to translate Java");
        String code = Files.readString(source, StandardCharsets.UTF_8);
        var unitFile = new SimpleJavaFileObject(source.toAbsolutePath().normalize().toUri(), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return code; }
        };
        var errors = new DiagnosticCollector<JavaFileObject>();
        try (var fm = compiler.getStandardFileManager(errors, Locale.ROOT, StandardCharsets.UTF_8)) {
            // Do not discover sibling sources, environment classpaths, source processors or plugins.
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, List.of());
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var task = (JavacTask) compiler.getTask(null, fm, errors,
                    List.of("-proc:none", "-implicit:none", "--release", "22"), null, List.of(unitFile));
            CompilationUnitTree unit = task.parse().iterator().next();
            check(errors);
            var trees = Trees.instance(task);
            if (unit.getTypeDecls().size() != 1 || !(unit.getTypeDecls().get(0) instanceof ClassTree cl)
                    || cl.getKind() != Tree.Kind.CLASS)
                throw bad(trees, unit, unit, "exactly one ordinary top-level class is required");
            // Javac mutates the AST during attribution by adding a default constructor.
            List<? extends Tree> declared = List.copyOf(cl.getMembers());
            // Attribution also inserts an implicit super() statement in an explicitly
            // empty constructor. Qualify only the written, syntactically empty form.
            Set<MethodTree> emptyPrivateConstructors = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            for (Tree member : declared) if (member instanceof MethodTree m
                    && m.getReturnType() == null && m.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE))
                    && m.getModifiers().getAnnotations().isEmpty() && m.getParameters().isEmpty()
                    && m.getTypeParameters().isEmpty() && m.getThrows().isEmpty()
                    && m.getReceiverParameter() == null && m.getBody() != null && m.getBody().getStatements().isEmpty()) {
                emptyPrivateConstructors.add(m);
            }
            task.analyze();
            check(errors);
            var path = TreePath.getPath(unit, cl);
            var type = (TypeElement) trees.getElement(path);
            if (!type.getQualifiedName().contentEquals(qualifiedClass))
                throw bad(trees, unit, cl, "expected class " + qualifiedClass + ", found " + type.getQualifiedName());
            if (!cl.getTypeParameters().isEmpty() || cl.getExtendsClause() != null || !cl.getImplementsClause().isEmpty()
                    || !cl.getPermitsClause().isEmpty() || !cl.getModifiers().getAnnotations().isEmpty()
                    || !Set.of(Modifier.PUBLIC, Modifier.FINAL, Modifier.STRICTFP).containsAll(cl.getModifiers().getFlags()))
                throw bad(trees, unit, cl, "class inheritance, annotations, generics or unsupported modifiers");
            var methods = new LinkedHashMap<String, ExecutableElement>();
            var constants = new IdentityHashMap<VariableElement, Object>();
            var paths = new IdentityHashMap<ExecutableElement, TreePath>();
            var exports = new ArrayList<Method>();
            for (var member : declared) {
                if (member instanceof VariableTree field) {
                    var symbol = trees.getElement(new TreePath(path, field));
                    var flags = field.getModifiers().getFlags();
                    if (!(symbol instanceof VariableElement v)
                            || !flags.containsAll(Set.of(Modifier.STATIC, Modifier.FINAL))
                            || !EnumSet.of(Modifier.PUBLIC, Modifier.PROTECTED, Modifier.PRIVATE,
                                Modifier.STATIC, Modifier.FINAL).containsAll(flags)
                            || !field.getModifiers().getAnnotations().isEmpty()
                            || field.getType().getKind() != Tree.Kind.PRIMITIVE_TYPE
                            || field.getInitializer() == null)
                        throw bad(trees, unit, field, "only static final primitive compile-time constants are supported");
                    Object value = v.getConstantValue();
                    boolean scalar = switch (v.asType().getKind()) {
                        case INT -> value instanceof Integer;
                        case LONG -> value instanceof Long;
                        case BOOLEAN -> value instanceof Boolean;
                        default -> false;
                    };
                    if (!scalar) throw bad(trees, unit, field, "field must be an attributed int, long or boolean compile-time constant");
                    constants.put(v, value);
                    continue;
                }
                if (member instanceof MethodTree m && emptyPrivateConstructors.contains(m)) continue;
                if (!(member instanceof MethodTree m) || m.getReturnType() == null)
                    throw bad(trees, unit, member, "initializers, nested types and non-empty or non-private constructors are not supported");
                var mp = new TreePath(path, m);
                var e = (ExecutableElement)trees.getElement(mp);
                String name = m.getName().toString();
                if (!name.matches("[a-zA-Z_][a-zA-Z0-9_]*"))
                    throw bad(trees, unit, m, "method name is not representable in the portable ABI");
                if (!m.getModifiers().getFlags().contains(Modifier.STATIC)
                        || !EnumSet.of(Modifier.PUBLIC, Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL, Modifier.STRICTFP)
                            .containsAll(m.getModifiers().getFlags())
                        || m.getBody() == null || !m.getTypeParameters().isEmpty() || !m.getThrows().isEmpty()
                        || e.isVarArgs() || !m.getModifiers().getAnnotations().isEmpty())
                    throw bad(trees, unit, m, "only concrete static kernel methods without annotations, generics or declared exceptions are supported");
                if (methods.putIfAbsent(name, e) != null)
                    throw bad(trees, unit, m, "overloaded method: " + name);
                paths.put(e, mp);
                type(trees, unit, m.getReturnType(), e.getReturnType().getKind());
                var params = new ArrayList<String>();
                for (int i=0; i<e.getParameters().size(); i++) {
                    var param = m.getParameters().get(i);
                    if (!param.getModifiers().getAnnotations().isEmpty())
                        throw bad(trees, unit, param, "parameter annotations are not supported");
                    var k=e.getParameters().get(i).asType().getKind();
                    if (ByteKernelProfile.byteArray(profile, e.getParameters().get(i).asType())) {
                        params.add("byte[]");
                    } else {
                        type(trees, unit, param, k);
                        params.add(k.name().toLowerCase(Locale.ROOT));
                    }
                }
                if (e.getModifiers().contains(Modifier.PUBLIC))
                    exports.add(new Method(name, "j2b_"+name, e.getReturnType().getKind().name().toLowerCase(Locale.ROOT), params));
            }
            if (exports.isEmpty()) throw bad(trees, unit, cl, "at least one public static kernel is required");
            var out = new StringBuilder("// Generated by Blood4J. Java kernel profile: "+profile.id()+".\nnamespace j2b\n");
            // Acyclic calls only: portable stack exhaustion does not have Java exception semantics.
            var graph = new LinkedHashMap<ExecutableElement, Set<ExecutableElement>>();
            boolean needsMismatch = false;
            boolean needsEquality = false;
            for (var e : methods.values()) {
                var emitter = new KernelEmitter(trees, unit, methods, constants, paths.get(e), e, out, profile);
                emitter.emit();
                needsMismatch |= emitter.needsMismatch();
                needsEquality |= emitter.needsEquality();
                graph.put(e, emitter.callees());
            }
            var incoming = new IdentityHashMap<ExecutableElement, Integer>();
            for (var e : methods.values()) incoming.put(e, 0);
            for (var targets : graph.values()) for (var target : targets) incoming.merge(target, 1, Integer::sum);
            var ready = new java.util.ArrayDeque<ExecutableElement>();
            for (var e : methods.values()) if (incoming.get(e) == 0) ready.add(e);
            while (!ready.isEmpty()) {
                for (var target : graph.get(ready.remove())) {
                    if (incoming.merge(target, -1, Integer::sum) == 0) ready.add(target);
                }
            }
            for (var e : methods.values()) if (incoming.get(e) > 0)
                throw bad(trees, unit, paths.get(e).getLeaf(), "recursive call graphs are not supported");
            if (needsMismatch) out.append(profile == Profile.MISMATCH_SIMD_TAIL_V1
                    ? ByteMismatchIntrinsic.TAIL_HELPER : ByteMismatchIntrinsic.HELPER);
            if (needsEquality) out.append(ByteEqualityIntrinsic.HELPER);
            return new Translation(out.toString(), exports);
        }
    }

    private static void check(DiagnosticCollector<JavaFileObject> ds) {
        for (var d : ds.getDiagnostics()) if (d.getKind() == Diagnostic.Kind.ERROR)
            throw new IllegalArgumentException(d.getLineNumber()+":"+d.getColumnNumber()+": "+d.getMessage(Locale.ROOT));
    }
    static IllegalArgumentException bad(Trees t, CompilationUnitTree u, Tree at, String msg) {
        long p = t.getSourcePositions().getStartPosition(u, at);
        String loc = p < 0 ? "" : u.getLineMap().getLineNumber(p)+":"+u.getLineMap().getColumnNumber(p)+": ";
        return new IllegalArgumentException(loc + msg);
    }
    static String type(Trees t, CompilationUnitTree u, Tree at, TypeKind k) {
        return switch(k) {
            case INT -> "i32";
            case LONG -> "i64";
            case BOOLEAN -> "bool";
            default -> throw bad(t, u, at, "unsupported type: " + k.name().toLowerCase(Locale.ROOT));
        };
    }
}
