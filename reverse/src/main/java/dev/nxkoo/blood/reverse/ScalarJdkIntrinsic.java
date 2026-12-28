package dev.nxkoo.blood.reverse;

import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;

/** Exact attributed JDK bit intrinsic matching, never source-name or spelling alone. */
final class ScalarJdkIntrinsic {
    private ScalarJdkIntrinsic() {}

    static TypeKind trailingZeroOperand(Element symbol) {
        if (!(symbol instanceof ExecutableElement m) || !m.getSimpleName().contentEquals("numberOfTrailingZeros")
                || !m.getModifiers().contains(Modifier.STATIC) || m.isVarArgs()
                || !m.getTypeParameters().isEmpty() || m.getReturnType().getKind()!=TypeKind.INT
                || m.getParameters().size()!=1
                || !(m.getEnclosingElement() instanceof TypeElement t)
                || !(t.getEnclosingElement() instanceof PackageElement pkg)
                || !(pkg.getEnclosingElement() instanceof ModuleElement module)
                || !module.getQualifiedName().contentEquals("java.base")) return TypeKind.NONE;
        TypeKind parameter = m.getParameters().getFirst().asType().getKind();
        if (parameter==TypeKind.INT && t.getQualifiedName().contentEquals("java.lang.Integer")) return parameter;
        if (parameter==TypeKind.LONG && t.getQualifiedName().contentEquals("java.lang.Long")) return parameter;
        return TypeKind.NONE;
    }
}
