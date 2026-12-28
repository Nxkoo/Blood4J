package dev.nxkoo.blood.reverse;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import java.util.*;

/** Typed lowering for the scalar kernel profile; all unlisted syntax is rejected. */
final class KernelEmitter {
    private final JavaToBlood.Profile profile;
    private final ByteKernelProfile bytes;
    private final Trees trees;
    private final CompilationUnitTree unit;
    private final Map<String,ExecutableElement> methods;
    private final Map<VariableElement,Object> constants;
    private final MethodTree method;
    private final ExecutableElement element;
    private final StringBuilder out;
    private final Set<ExecutableElement> calls = new LinkedHashSet<>();
    private final Map<Tree,TreePath> paths = new IdentityHashMap<>();
    private final Map<Element,String> locals = new HashMap<>();
    private final Deque<List<? extends ExpressionStatementTree>> updates = new ArrayDeque<>();
    private int indent;
    private boolean usesMismatch;
    boolean needsMismatch() { return usesMismatch; }
    private boolean usesEquality;
    boolean needsEquality() { return usesEquality; }

    KernelEmitter(Trees trees, CompilationUnitTree unit, Map<String,ExecutableElement> methods,
                  Map<VariableElement,Object> constants, TreePath path, ExecutableElement element,
                  StringBuilder out, JavaToBlood.Profile profile) {
        this.trees=trees; this.unit=unit; this.methods=methods; this.constants=constants; this.element=element; this.out=out;
        this.profile=profile; this.bytes=new ByteKernelProfile(this::elem,this::bad);
        method=(MethodTree)path.getLeaf();
        paths.put(method,path);
        new TreePathScanner<Void,Void>() {
            @Override public Void scan(Tree tree, Void v) {
                if(tree!=null) paths.put(tree,new TreePath(getCurrentPath(),tree));
                return super.scan(tree,v);
            }
        }.scan(path,null);
    }
    void emit() {
        var e=element;
        String sym="j2b_"+e.getSimpleName();
        boolean exported=e.getModifiers().contains(Modifier.PUBLIC);
        out.append('\n');

        line("@overflow(wrap)");
        var params=new StringJoiner(", ");
        for(int i=0;i<e.getParameters().size();i++){
            var p=e.getParameters().get(i);
            if(ByteKernelProfile.byteArray(profile,p.asType())){
                bytes.register(p,"p"+i);
                params.add("p"+i+": [u8]");
            } else params.add("p"+i+": "+type(method.getParameters().get(i),p.asType().getKind()));
        }
        if(exported) {
            // Blood allows an FFI declaration to be called only by a root or test.
            // Keep every translated Java call on the plain Blood implementation instead.
            line("@export(\""+sym+"\")");
            line("pub fn "+sym+"("+params+") -> "+type(method,e.getReturnType().getKind())+bytes.precondition()+" {");
            var args=new StringJoiner(", ");
            for(int i=0;i<e.getParameters().size();i++) args.add("p"+i);
            indent++; line("return jimpl_"+e.getSimpleName()+"("+args+")"); indent--; line("}");
            line("@overflow(wrap)");
        }
        line("priv fn jimpl_"+e.getSimpleName()+"("+params+") -> "+type(method,e.getReturnType().getKind())+" {");
        indent++;
        for(int i=0;i<e.getParameters().size();i++){
            // Java parameters are assignable; Blood parameters are read borrows.
            var p=e.getParameters().get(i);
            if(bytes.slice(p)) continue;
            line("let "+declare(p)+": "+type(method,p.asType().getKind())+" = p"+i);
        }
        body(method.getBody());
        indent--; line("}");
    }
    Set<ExecutableElement> callees() { return Set.copyOf(calls); }
    private void line(String s) {out.append("    ".repeat(indent)).append(s).append('\n');}
    private String declare(Element e) {
        var n="v"+locals.size();
        if(locals.putIfAbsent(e,n)!=null) throw new IllegalStateException("duplicate local symbol");
        return n;
    }
    private IllegalArgumentException bad(Tree t,String msg) {return JavaToBlood.bad(trees,unit,t,msg);}
    private String type(Tree t,TypeKind k){return JavaToBlood.type(trees,unit,t,k);}
    private TypeKind kind(Tree t){return trees.getTypeMirror(paths.get(t)).getKind();}
    private Element elem(Tree t){return trees.getElement(paths.get(t));}
    private String local(Tree t) {
        var key=elem(t);
        if(t.getKind()!=Tree.Kind.IDENTIFIER || key==null || !locals.containsKey(key))
            throw bad(t,"expected a scalar local or parameter");
        return locals.get(key);
    }
    private void body(StatementTree s) {
        if(s instanceof BlockTree block) for(var child:block.getStatements()) statement(child);
        else statement(s);
    }
    private void statement(StatementTree t) {
        switch(t.getKind()) {
            case BLOCK -> {line("{");indent++;body(t);indent--;line("}");}
            case VARIABLE -> {
                var v=(VariableTree)t;
                if(!v.getModifiers().getAnnotations().isEmpty() || v.getInitializer()==null)
                    throw bad(t,"locals require an initializer and cannot use annotations");
                var e=elem(t);
                var k=e.asType().getKind();
                String init=convert(v.getInitializer(),k);
                line("let "+declare(e)+": "+type(t,k)+" = "+init);
            }
            case RETURN -> {
                var r=((ReturnTree)t).getExpression();
                if(r==null) throw bad(t,"return requires a scalar value");
                line("return "+convert(r,element.getReturnType().getKind()));
            }
            case IF -> {
                var i=(IfTree)t;
                if (profile == JavaToBlood.Profile.SCALAR_BRANCHLESS_V1 && tryBlend(i)) return;
                line("if "+expr(i.getCondition())+" {");indent++;body(i.getThenStatement());indent--;
                if(i.getElseStatement()!=null){line("} else {");indent++;body(i.getElseStatement());indent--;}
                line("}");
            }
            case WHILE_LOOP -> {
                var w=(WhileLoopTree)t;
                loop(w.getCondition(),w.getStatement(),List.of());
            }
            case FOR_LOOP -> {
                var f=(ForLoopTree)t;
                var bound=bytes.enter(f);
                if(bound==null) {
                    for(var s:f.getInitializer()) statement(s);
                    loop(f.getCondition(),f.getStatement(),f.getUpdate());
                } else {
                    // A proven array induction is a native, zero-based, immutable u64 range.
                    // This removes repeated signed conversions/checks without changing the
                    // Java int visible in the loop; continue advances the range exactly once.
                    line("for "+bound.nativeIndex()+" in 0u64.."+bound.nativeSlice()+".len() {");
                    indent++; updates.push(List.of());
                    line("let "+declare(bound.index())+": i32 = "+bound.nativeIndex()+".to_i32()");
                    body(f.getStatement());
                    updates.pop(); indent--; line("}");
                    bytes.exit(bound);
                }
            }
            case CONTINUE -> {
                if(((ContinueTree)t).getLabel()!=null || updates.isEmpty()) throw bad(t,"only unlabeled loop continue is supported");
                for(var s:updates.peek()) action(s.getExpression());
                line("continue");
            }
            case BREAK -> {
                if(((BreakTree)t).getLabel()!=null || updates.isEmpty()) throw bad(t,"only unlabeled loop break is supported");
                line("break");
            }
            case EXPRESSION_STATEMENT -> action(((ExpressionStatementTree)t).getExpression());
            case EMPTY_STATEMENT -> { }
            default -> throw bad(t,"unsupported statement: "+t.getKind());
        }
    }
    // Experimental: if-convert only total scalar expressions assigning the same local.
    private int blendSequence;

    private record BlendArm(ExpressionTree left, ExpressionTree right, Tree.Kind operator, Tree source) {}

    private boolean tryBlend(IfTree root) {
        var conditions = new ArrayList<ExpressionTree>();
        var arms = new ArrayList<BlendArm>();
        StatementTree cursor = root;
        // Require a complete short chain with one assignment in every arm.
        while (cursor instanceof IfTree branch) {
            if (conditions.size() == 4 || !totalScalar(branch.getCondition())) return false;
            var arm = blendArm(branch.getThenStatement());
            if (arm == null || !totalScalar(arm.right())) return false;
            conditions.add(branch.getCondition());
            arms.add(arm);
            cursor = branch.getElseStatement();
        }
        var last = blendArm(cursor);
        if (last == null || !totalScalar(last.right())) return false;
        arms.add(last);
        Element target = elem(last.left());
        TypeKind k = kind(last.left());
        if (!numeric(k) || !locals.containsKey(target)) return false;
        // Comparing javac symbols (rather than text) excludes shadowing and any write to
        // a second state variable. No branch is allowed to execute a call or read a slice.
        for (var arm : arms) {
            if (elem(arm.left()) != target || kind(arm.left()) != k) return false;
        }
        String type = type(last.left(), k);
        String prefix = "b4j_blend_" + blendSequence++ + "_";
        String remaining = prefix + "remaining";
        line("let " + remaining + ": " + type + " = -1" + type);
        var terms = new StringJoiner(" | ");
        for (int i = 0; i < conditions.size(); i++) {
            String mask = prefix + "mask" + i;
            line("let " + mask + ": " + type + " = (" + remaining + " & (if "
                    + expr(conditions.get(i)) + " { -1" + type + " } else { 0" + type + " }))");
            terms.add("(" + blendValue(arms.get(i), k) + " & " + mask + ")");
            line(remaining + " = (" + remaining + " & ~" + mask + ")");
        }
        terms.add("(" + blendValue(last, k) + " & " + remaining + ")");
        line(local(last.left()) + " = (" + terms + ")");
        return true;
    }

    private String blendValue(BlendArm arm, TypeKind k) {
        if (arm.operator() == Tree.Kind.ASSIGNMENT) return convert(arm.right(), k);
        TypeKind promoted = shift(arm.operator()) ? kind(arm.left()) : common(arm.left(), arm.right());
        return cast(arm.source(), binary(arm.source(), arm.operator(), arm.left(), arm.right()), promoted, k);
    }

    private BlendArm blendArm(StatementTree statement) {
        if (statement instanceof BlockTree block) {
            if (block.getStatements().size() != 1) return null;
            statement = block.getStatements().getFirst();
        }
        if (!(statement instanceof ExpressionStatementTree exprStatement)) return null;
        ExpressionTree expression = exprStatement.getExpression();
        ExpressionTree left, right;
        Tree.Kind operator;
        if (expression instanceof AssignmentTree a) {
            left = a.getVariable(); right = a.getExpression(); operator = Tree.Kind.ASSIGNMENT;
        } else if (expression instanceof CompoundAssignmentTree a) {
            left = a.getVariable(); right = a.getExpression();
            operator = switch (expression.getKind()) {
                case PLUS_ASSIGNMENT -> Tree.Kind.PLUS;
                case MINUS_ASSIGNMENT -> Tree.Kind.MINUS;
                case MULTIPLY_ASSIGNMENT -> Tree.Kind.MULTIPLY;
                case AND_ASSIGNMENT -> Tree.Kind.AND;
                case OR_ASSIGNMENT -> Tree.Kind.OR;
                case XOR_ASSIGNMENT -> Tree.Kind.XOR;
                case LEFT_SHIFT_ASSIGNMENT -> Tree.Kind.LEFT_SHIFT;
                case RIGHT_SHIFT_ASSIGNMENT -> Tree.Kind.RIGHT_SHIFT;
                case UNSIGNED_RIGHT_SHIFT_ASSIGNMENT -> Tree.Kind.UNSIGNED_RIGHT_SHIFT;
                default -> null;
            };
            if (operator == null) return null; // Exclude division/remainder even when literal.
        } else return null;
        if (left.getKind() != Tree.Kind.IDENTIFIER || !locals.containsKey(elem(left))) return null;
        return new BlendArm(left, right, operator, expression);
    }

    private boolean totalScalar(ExpressionTree e) {
        TypeKind k = kind(e);
        if (!numeric(k) && k != TypeKind.BOOLEAN) return false;
        // An explicit allowlist excludes all invocations, member/array reads, mutation,
        // allocation, division/remainder, and every other potentially failing/effectful node.
        return switch (e.getKind()) {
            case INT_LITERAL, LONG_LITERAL, BOOLEAN_LITERAL -> true;
            case IDENTIFIER -> locals.containsKey(elem(e));
            case PARENTHESIZED -> totalScalar(((ParenthesizedTree)e).getExpression());
            case UNARY_MINUS, UNARY_PLUS, BITWISE_COMPLEMENT, LOGICAL_COMPLEMENT ->
                    totalScalar(((UnaryTree)e).getExpression());
            case TYPE_CAST -> totalScalar(((TypeCastTree)e).getExpression());
            case PLUS, MINUS, MULTIPLY, AND, OR, XOR, EQUAL_TO, NOT_EQUAL_TO,
                 LESS_THAN, LESS_THAN_EQUAL, GREATER_THAN, GREATER_THAN_EQUAL,
                 LEFT_SHIFT, RIGHT_SHIFT, UNSIGNED_RIGHT_SHIFT, CONDITIONAL_AND, CONDITIONAL_OR -> {
                var b = (BinaryTree)e;
                yield totalScalar(b.getLeftOperand()) && totalScalar(b.getRightOperand());
            }
            default -> false;
        };
    }

    private void loop(ExpressionTree cond, StatementTree body, List<? extends ExpressionStatementTree> update) {
        line("while "+(cond==null?"true":expr(cond))+" {");indent++;updates.push(update);
        body(body);
        for(var s:update) action(s.getExpression());
        updates.pop();indent--;line("}");
    }
    private void action(ExpressionTree t) {
        if(t instanceof AssignmentTree a) {
            bytes.write(t,a.getVariable());
            line(local(a.getVariable())+" = "+convert(a.getExpression(),kind(a.getVariable())));
        } else if(t instanceof CompoundAssignmentTree a) {
            var l=a.getVariable(); var r=a.getExpression(); bytes.write(t,l);
            String n=local(l);
            var op=switch(t.getKind()){
                case PLUS_ASSIGNMENT->Tree.Kind.PLUS; case MINUS_ASSIGNMENT->Tree.Kind.MINUS;
                case MULTIPLY_ASSIGNMENT->Tree.Kind.MULTIPLY; case DIVIDE_ASSIGNMENT->Tree.Kind.DIVIDE;
                case REMAINDER_ASSIGNMENT->Tree.Kind.REMAINDER; case AND_ASSIGNMENT->Tree.Kind.AND;
                case OR_ASSIGNMENT->Tree.Kind.OR; case XOR_ASSIGNMENT->Tree.Kind.XOR;
                case LEFT_SHIFT_ASSIGNMENT->Tree.Kind.LEFT_SHIFT; case RIGHT_SHIFT_ASSIGNMENT->Tree.Kind.RIGHT_SHIFT;
                case UNSIGNED_RIGHT_SHIFT_ASSIGNMENT->Tree.Kind.UNSIGNED_RIGHT_SHIFT;
                default->throw bad(t,"unsupported assignment");
            };
            TypeKind promoted=shift(op)?kind(l):common(l,r);
            line(n+" = "+cast(t,binary(t,op,l,r),promoted,kind(l)));
        } else if(t instanceof UnaryTree u && switch(t.getKind()){
            case POSTFIX_INCREMENT,PREFIX_INCREMENT,POSTFIX_DECREMENT,PREFIX_DECREMENT -> true;default->false;}) {
            var e=u.getExpression(); bytes.write(t,e); String n=local(e);
            var operator=t.getKind()==Tree.Kind.PREFIX_INCREMENT||t.getKind()==Tree.Kind.POSTFIX_INCREMENT?"+":"-";
            line(n+" = ("+n+" "+operator+" 1"+type(t,kind(e))+")");
        } else throw bad(t,"only assignment, compound assignment or standalone increment/decrement is supported here");
    }
    private String convert(ExpressionTree e,TypeKind k){return cast(e,expr(e),kind(e),k);}
    private String cast(Tree t,String s,TypeKind from,TypeKind to) {
        if (from==TypeKind.BYTE && profile.supportsBytes()) from=TypeKind.INT;
        if(from==to){type(t,to);return s;}
        if(numeric(from)&&numeric(to)) return "("+s+").to_"+type(t,to)+"()";
        throw bad(t,"unsupported conversion: "+from+" to "+to);
    }
    private static boolean numeric(TypeKind k){return k==TypeKind.INT || k==TypeKind.LONG;}
    private TypeKind promoted(Tree t) {
        var k=kind(t);
        return k==TypeKind.BYTE && profile.supportsBytes() ? TypeKind.INT : k;
    }
    private TypeKind common(Tree l,Tree r) {
        var a=promoted(l); var b=promoted(r);
        if(a==b){type(l,a);return a;}
        if(numeric(a)&&numeric(b))return TypeKind.LONG;
        throw bad(l,"unsupported operand types "+a+" and "+b);
    }
    private String expr(ExpressionTree t) {
        var k=kind(t);
        if(profile.supportsBytes()) {
            if(t instanceof ArrayAccessTree access) {
                if(k!=TypeKind.BYTE) throw bad(t,"only borrowed Java byte[] is supported");
                return bytes.read(access);
            }
            if(t instanceof ParenthesizedTree p && k==TypeKind.BYTE) return "("+expr(p.getExpression())+")";
            if(t instanceof MemberSelectTree) {
                var length=bytes.length(t);
                if(length!=null) return length;
            }
        }
        type(t,k); // no silent boxing or string concatenation
        if(t instanceof LiteralTree literal) {
            var v=literal.getValue();
            return v instanceof Boolean?v.toString():v.toString()+type(t,k);
        }
        if(t instanceof ParenthesizedTree p) return "("+expr(p.getExpression())+")";
        if(t instanceof TypeCastTree c) return convert(c.getExpression(),k);
        if(t instanceof ConditionalExpressionTree c)
            return "(if "+expr(c.getCondition())+" { "+convert(c.getTrueExpression(),k)+" } else { "+convert(c.getFalseExpression(),k)+" })";
        if(t instanceof BinaryTree b) return binary(t,t.getKind(),b.getLeftOperand(),b.getRightOperand());
        if(t instanceof UnaryTree u) {
            var op=switch(t.getKind()){
                case UNARY_MINUS->"-";case UNARY_PLUS->"";case LOGICAL_COMPLEMENT->"!";case BITWISE_COMPLEMENT->"~";
                default->throw bad(t,"side effects in value expressions are not supported");};
            return "("+op+expr(u.getExpression())+")";
        }
        if(t instanceof MethodInvocationTree call) {
            var target=elem(call.getMethodSelect());
            TypeKind trailingZeros = ScalarJdkIntrinsic.trailingZeroOperand(target);
            if (trailingZeros != TypeKind.NONE) {
                if (!call.getTypeArguments().isEmpty() || call.getArguments().size()!=1)
                    throw bad(t,"trailing-zero intrinsic requires exactly one scalar argument");
                qualifier(call.getMethodSelect());
                String input=convert(call.getArguments().getFirst(), trailingZeros);
                String width=trailingZeros==TypeKind.INT?"32":"64";
                return "std.u"+width+".trailing_zeros(("+input+").to_u"+width+"()).to_i32()";
            }
            if (profile.supportsEquality() && ByteEqualityIntrinsic.matches(target)) {
                if (!call.getTypeArguments().isEmpty() || call.getArguments().size()!=2)
                    throw bad(t,"equals accepts only two read-only byte arrays");
                qualifier(call.getMethodSelect());
                String left=bytes.argument(call.getArguments().get(0),"equals");
                String right=bytes.argument(call.getArguments().get(1),"equals");
                if(left.equals(right)) return "true";
                usesEquality=true;
                return "jrt_bytes_equals("+left+", "+right+")";
            }
            if (profile.supportsMismatch() && ByteMismatchIntrinsic.matches(target)) {
                if (!call.getTypeArguments().isEmpty() || call.getArguments().size()!=2)
                    throw bad(t,"mismatch accepts only two read-only byte arrays");
                qualifier(call.getMethodSelect()); // never drop evaluation of an instance expression
                String left=bytes.argument(call.getArguments().get(0),"mismatch");
                String right=bytes.argument(call.getArguments().get(1),"mismatch");
                // Attributed parameter symbols map one-to-one to emitted names; same argument is
                // already known non-null and immutable under the profile contract.
                if(left.equals(right)) return "-1i32";
                usesMismatch=true;
                return "jrt_bytes_mismatch("+left+", "+right+")";
            }
            if(!(target instanceof ExecutableElement e) || !e.equals(methods.get(e.getSimpleName().toString()))
                    || !call.getTypeArguments().isEmpty())
                throw bad(t,"only static calls to methods in this kernel are supported");
            qualifier(call.getMethodSelect());
            calls.add(e);
            var args=new StringJoiner(", ");
            for(int i=0;i<call.getArguments().size();i++)
                args.add(convert(call.getArguments().get(i),e.getParameters().get(i).asType().getKind()));
            return "jimpl_"+e.getSimpleName()+"("+args+")";
        }
        if(t.getKind()==Tree.Kind.IDENTIFIER || t.getKind()==Tree.Kind.MEMBER_SELECT) {
            if(t.getKind()==Tree.Kind.IDENTIFIER && locals.containsKey(elem(t))) return local(t);
            Object constant=fieldConstant(t);
            if(constant!=null){qualifier(t);return constant instanceof Boolean?constant.toString():constant+type(t,k);}
            throw bad(t,"field access requires a declared primitive compile-time constant or Integer/Long MIN_VALUE/MAX_VALUE");
        }
        throw bad(t,"unsupported expression: "+t.getKind());
    }
    // Static calls/fields can be spelled through an instance in Java, which still evaluates
    // that instance expression. Dropping this evaluation would silently change behavior.
    private void qualifier(Tree select) {
        if(select instanceof MemberSelectTree s && !(elem(s.getExpression()) instanceof TypeElement))
            throw bad(s,"static member must be qualified by a type, not by an expression");
    }
    private static boolean shift(Tree.Kind op){
        return op==Tree.Kind.LEFT_SHIFT || op==Tree.Kind.RIGHT_SHIFT || op==Tree.Kind.UNSIGNED_RIGHT_SHIFT;
    }
    private String binary(Tree at,Tree.Kind op,ExpressionTree l,ExpressionTree r) {
        if(shift(op)) {
            var k=promoted(l);
            String width=k==TypeKind.INT?"32":"64", mask=k==TypeKind.INT?"31":"63";
            String count="("+convert(r,k)+" & "+mask+"i"+width+")";
            if(op==Tree.Kind.UNSIGNED_RIGHT_SHIFT)
                return "(("+expr(l)+").to_u"+width+"() >> "+count+".to_u"+width+"()).to_i"+width+"()";
            return "("+expr(l)+(op==Tree.Kind.LEFT_SHIFT?" << ":" >> ")+count+")";
        }
        var k=common(l,r);
        String a=convert(l,k);
        String b=convert(r,k);
        if(op==Tree.Kind.DIVIDE || op==Tree.Kind.REMAINDER) {
            Long c=constant(r);
            if(c==null || c==0) throw bad(r,"division/remainder requires a known nonzero integer constant divisor");
            // LLVM sdiv/srem of signed minimum / -1 are not defined; Java explicitly wraps.
            if(c==-1L) return op==Tree.Kind.DIVIDE?"(-("+a+"))":"("+a+" & 0"+type(at,k)+")";
        }
        if(k==TypeKind.BOOLEAN) {
            // Use explicit short-circuit control flow, not a language-specific eager binary op.
            if(op==Tree.Kind.CONDITIONAL_AND) return "(if "+a+" { "+b+" } else { false })";
            if(op==Tree.Kind.CONDITIONAL_OR) return "(if "+a+" { true } else { "+b+" })";
            // All callees can loop: preserve eager evaluation, even for AND/OR.
            if(op==Tree.Kind.AND || op==Tree.Kind.OR)
                return "(((if "+a+" { 1u8 } else { 0u8 }) "+(op==Tree.Kind.AND?"&":"|")+" (if "+b+" { 1u8 } else { 0u8 })) != 0u8)";
            if(op==Tree.Kind.XOR) return "("+a+" != "+b+")";
        }
        String operator=switch(op){
            case PLUS->"+";case MINUS->"-";case MULTIPLY->"*";case DIVIDE->"/";case REMAINDER->"%";
            case AND->"&";case OR->"|";case XOR->"^";case EQUAL_TO->"==";case NOT_EQUAL_TO->"!=";
            case LESS_THAN->"<";case GREATER_THAN->">";case LESS_THAN_EQUAL->"<=";case GREATER_THAN_EQUAL->">=";
            default->throw bad(at,"unsupported binary operator: "+op);};
        return "("+a+" "+operator+" "+b+")";
    }
    private Long constant(ExpressionTree t) {
        if(t instanceof ParenthesizedTree p)return constant(p.getExpression());
        if(t instanceof LiteralTree l && l.getValue() instanceof Number n)return n.longValue();
        if(t instanceof UnaryTree u && (t.getKind()==Tree.Kind.UNARY_PLUS || t.getKind()==Tree.Kind.UNARY_MINUS)){
            Long v=constant(u.getExpression()); if(v==null)return null;
            long w=t.getKind()==Tree.Kind.UNARY_MINUS?-v:v;return kind(t)==TypeKind.INT?(long)(int)w:w;
        }
        Object value=fieldConstant(t);
        return value instanceof Number n?n.longValue():null;
    }

    private Object fieldConstant(Tree t) {
        if (!(elem(t) instanceof VariableElement v)) return null;
        Object own=constants.get(v);
        if (own!=null) return own;
        if (v.getEnclosingElement() instanceof TypeElement owner
                && (owner.getQualifiedName().contentEquals("java.lang.Integer") || owner.getQualifiedName().contentEquals("java.lang.Long"))
                && (v.getSimpleName().contentEquals("MIN_VALUE") || v.getSimpleName().contentEquals("MAX_VALUE"))
                && v.getConstantValue() instanceof Number n) return n;
        return null;
    }
}
