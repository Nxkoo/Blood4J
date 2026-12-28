package dev.nxkoo.blood.reverse;

import com.sun.source.tree.*;
import javax.lang.model.element.Element;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import java.util.HashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Function;
import java.util.function.BiFunction;

/**
 * Restricted borrowed [u8] lowering. The managed boundary only admits non-null Java-sized
 * buffers. An indexed read requires a lexical induction proof tied to the exact array symbol.
 * No aliases, stores, unchecked indexes, or calls that can let a slice escape.
 */
final class ByteKernelProfile {
    private final Function<Tree,Element> elem;
    private final BiFunction<Tree,String,IllegalArgumentException> error;
    private final Map<Element,String> slices = new java.util.LinkedHashMap<>();
    private final Map<Element,Binding> inductions = new HashMap<>();
    private int nextIndex;

    ByteKernelProfile(Function<Tree,Element> elem, BiFunction<Tree,String,IllegalArgumentException> error) {
        this.elem=elem; this.error=error;
    }
    static boolean byteArray(JavaToBlood.Profile p, TypeMirror t) {
        return p.supportsBytes() && t instanceof ArrayType a
                && a.getComponentType().getKind()==TypeKind.BYTE;
    }
    void register(Element parameter,String bloodName){slices.put(parameter,bloodName);}
    boolean slice(Element e){return slices.containsKey(e);}
    String precondition(){
        if(slices.isEmpty()) return "";
        var parts=new StringJoiner(" && "," requires ","");
        for(String s:slices.values()) parts.add(s+".len() <= 2147483647u64");
        return parts.toString();
    }
    private static ExpressionTree unwrap(ExpressionTree e){
        while(e instanceof ParenthesizedTree p)e=p.getExpression();
        return e;
    }
    private Element sliceReference(ExpressionTree e){
        e=unwrap(e);
        return e instanceof IdentifierTree && slices.containsKey(elem.apply(e)) ? elem.apply(e):null;
    }
    String argument(ExpressionTree e, String operation) {
        var ref = sliceReference(e);
        if (ref == null) throw error.apply(e, operation + " arguments must be declared read-only byte array parameters");
        return slices.get(ref);
    }
    private Element lengthOf(ExpressionTree e){
        return unwrap(e) instanceof MemberSelectTree s && s.getIdentifier().contentEquals("length")
                ? sliceReference(s.getExpression()):null;
    }
    String length(ExpressionTree e){
        Element array=lengthOf(e);
        return array==null ? null:slices.get(array)+".len().to_i32()";
    }
    record Binding(Element index,Element slice, ExpressionTree increment, String nativeIndex, String nativeSlice){}
    Binding enter(ForLoopTree loop){
        if(loop.getInitializer().size()!=1 || !(loop.getInitializer().get(0) instanceof VariableTree variable)
                || variable.getInitializer()==null || !(unwrap(variable.getInitializer()) instanceof LiteralTree n)
                || !Integer.valueOf(0).equals(n.getValue()) || elem.apply(variable).asType().getKind()!=TypeKind.INT
                || loop.getCondition()==null || !(unwrap(loop.getCondition()) instanceof BinaryTree test)
                || test.getKind()!=Tree.Kind.LESS_THAN || loop.getUpdate().size()!=1) return null;
        var index=elem.apply(variable);
        if(!(unwrap(test.getLeftOperand()) instanceof IdentifierTree counter) || !index.equals(elem.apply(counter)))return null;
        var array=lengthOf(test.getRightOperand());
        if(array==null) return null;
        var increment=loop.getUpdate().get(0).getExpression();
        if(!(increment instanceof UnaryTree u) || (u.getKind()!=Tree.Kind.PREFIX_INCREMENT && u.getKind()!=Tree.Kind.POSTFIX_INCREMENT)
                || !(unwrap(u.getExpression()) instanceof IdentifierTree id) || !index.equals(elem.apply(id)))return null;
        var bound=new Binding(index,array,increment,"jindex"+(nextIndex++),slices.get(array)); inductions.put(index,bound); return bound;
    }
    void exit(Binding bound){if(bound!=null)inductions.remove(bound.index());}
    void write(Tree expression, Tree target){
        var symbol=elem.apply(target);
        if(slice(symbol)) throw error.apply(target,"a borrowed byte array cannot be reassigned");
        var bound=inductions.get(symbol);
        if(bound!=null && bound.increment()!=expression)
            throw error.apply(target,"array loop induction variable cannot be modified in the loop body");
    }
    String read(ArrayAccessTree access) {
        var array=sliceReference(access.getExpression());
        var at=unwrap(access.getIndex());
        if(!(at instanceof IdentifierTree id))throw error.apply(access,"array read requires a proven induction index");
        var bound=inductions.get(elem.apply(id));
        if(array==null || bound==null || !array.equals(bound.slice()))
            throw error.apply(access,"array read requires for (int i=0; i<array.length; i++) on the same array");
        // Blood stores octets; Java sign-extends byte before promotion. Do not zero-extend.
        return slices.get(array)+"["+bound.nativeIndex()+"].to_i8().to_i32()";
    }
}
