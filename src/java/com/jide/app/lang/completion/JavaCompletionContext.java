package com.jide.app.lang.completion;

import com.jide.app.lang.JavaLexer;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.lang.ecj.EcjDiagnosticsCore;
import com.jide.app.lang.ecj.EcjOptions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalTokens;

public final class JavaCompletionContext {
    public enum Place { NONE, IMPORT, MEMBER, TOP_LEVEL, TYPE_HEADER, TYPE_BODY, STATEMENT, EXPRESSION, PARAMETER, TYPE, NAME }
    public enum TypeRole { ANY, CLASS_EXTENDS, INTERFACE, THROWABLE, ANNOTATION, CONSTRUCTOR, PERMITS }
    public final Place place;
    public final TypeRole typeRole;
    public final String enclosingType;
    private final Set<String> keywords;
    private static Set<String> words(String values) { return new HashSet<String>(Arrays.asList(values.split(" "))); }
    private static final Set<String> PRIMITIVES = words("boolean byte short int long char float double");
    private static final Set<String> MODIFIERS = words("public protected private abstract static final strictfp native synchronized transient volatile default sealed non-sealed");
    private static final Set<String> EXPRESSIONS = words("new this super true false null switch");
    private JavaCompletionContext(Place place, TypeRole role, String owner, Set<String> keywords, String previous) {
        this.place=place;this.typeRole=role;this.enclosingType=owner;this.keywords=keywords;
    }
    public boolean allowsKeyword(String keyword) {
        if ("else if".equals(keyword)) keyword="else";
        return keywords.contains(keyword);
    }
    public boolean accepts(int kind, String text) {
        if (place==Place.NONE || place==Place.NAME) return false;
        if (kind==EcjCompletionCore.K_KEYWORD) return allowsKeyword(text);
        if (place==Place.IMPORT) return true;
        if (place==Place.TOP_LEVEL || place==Place.TYPE_HEADER) return false;
        if (place==Place.TYPE || place==Place.PARAMETER || place==Place.TYPE_BODY)
            return kind==EcjCompletionCore.K_TYPE;
        return true;
    }
    private static final class Tok {
        final String text;final int start,end;
        Tok(String text,int start,int end){this.text=text;this.start=start;this.end=end;}
    }
    private static final class Frame {
        String kind,owner="",control="";int start,parenDepth;boolean enumMembers,boundary,method,staticContext,switchExpression,continuesExpression;
        Frame(String kind,int start){this.kind=kind;this.start=start;}
    }
    public static JavaCompletionContext at(String source,int caret) {
        return at(source,caret,true);
    }
    /**
     * UI 兜底: 只用 token 语法; 不在输入线程上额外解析一棵 AST。
     * UI fallback: use token grammar only; do not parse an additional AST on the input thread.
     */
    public static JavaCompletionContext atLexical(String source,int caret) {
        return at(source,caret,false);
    }
    private static JavaCompletionContext at(String source,int caret,boolean ast) {
        JavaCompletionContext result=classify(source,caret,ast);
        if(result.place==Place.EXPRESSION) {
            if(EcjOptions.projectJdk()<14)result.keywords.remove("switch");
            String tail=source==null?"":source.substring(Math.max(0,Math.min(caret,source.length()))).trim();
            if(tail.startsWith(".class")){result.keywords.addAll(PRIMITIVES);result.keywords.add("void");}
        }
        return result;
    }
    private static JavaCompletionContext classify(String source,int caret,boolean ast) {
        checkCancelled();
        if(source==null)source="";caret=Math.max(0,Math.min(caret,source.length()));
        int prefix=caret;while(prefix>0&&Character.isJavaIdentifierPart(source.charAt(prefix-1)))prefix--;
        List<Tok> tokens=new ArrayList<Tok>();
        for(JavaLexer.Token token:tokens(source)) {
            checkCancelled();
            if(token.kind==JavaLexer.T_EOF)break;
            if(token.kind==JavaLexer.T_COMMENT||token.kind==JavaLexer.T_STRING||token.kind==JavaLexer.T_CHAR) {
                if(token.start<caret&&(caret<token.end||caret==token.end&&unfinished(source,token)))
                    return context(Place.NONE,TypeRole.ANY,"",words(""),"");
                if(token.kind==JavaLexer.T_COMMENT)continue;
            }
            if(token.start>=prefix)break;
            tokens.add(new Tok(source.substring(token.start,Math.min(token.end,prefix)),token.start,Math.min(token.end,prefix)));
        }
        Map<Integer,String> astTypes=ast?typeBodies(source):new HashMap<Integer,String>();
        List<Frame> stack=new ArrayList<Frame>();stack.add(new Frame("root",0));
        Map<Integer,Frame> closed=new HashMap<Integer,Frame>();
        for(int i=0;i<tokens.size();i++) {
            checkCancelled();
            Tok token=tokens.get(i);String t=token.text;Frame frame=stack.get(stack.size()-1);
            if("{".equals(t)) {
                String kind=astTypes.get(token.start);String owner="";
                int declaration=lastDeclaration(tokens,frame.start,i);
                if(kind==null&&declaration>=0)kind=tokens.get(declaration).text;
                if("interface".equals(kind)&&declaration>0&&"@".equals(tokens.get(declaration-1).text))kind="annotation";
                if(kind!=null&&declaration>=0&&declaration+1<i)owner=tokens.get(declaration+1).text;
                if(kind==null&&contains(tokens,frame.start,i,"new")&&i>0&&")".equals(tokens.get(i-1).text)
                        &&!controlHeaderBeforeBrace(tokens,frame.start,i))kind="class";
                if(kind==null&&"enum".equals(frame.kind)&&!frame.enumMembers)kind="class";
                boolean method=type(frame.kind)&&!type(kind)&&methodHeader(tokens,frame.start,i);
                if(kind==null)kind=!method&&(contains(tokens,declarationStart(tokens,frame.start,i),i,"=")||frame.parenDepth>0)&&!contains(tokens,frame.start,i,"->")
                        &&!(i>0&&")".equals(tokens.get(i-1).text))?"array":"block";
                Frame next=new Frame(kind,i+1);next.owner=owner;
                int control=last(tokens,frame.start,i,"for","while","do","switch","if","else","try","catch","finally","synchronized");
                if(control>=0)next.control=tokens.get(control).text;
                next.method=method;
                if(next.method)next.control="";
                next.boundary=type(kind)||next.method||contains(tokens,frame.start,i,"->")&&!"switch".equals(frame.control);
                next.staticContext=(next.method||type(frame.kind))&&contains(tokens,frame.start,i,"static");
                next.switchExpression="switch".equals(next.control)&&(frame.parenDepth>0||contains(tokens,frame.start,control,"=","return","yield","->"));
                // 只有花括号的属主才能让外层表达式保持未完成;
                // 一个已完成声明或语句内部的赋值则不会。
                // Only the brace's owner can keep the enclosing expression unfinished;
                // assignments inside a completed declaration or statement cannot.
                next.continuesExpression="array".equals(kind)||type(kind)&&declaration<0||frame.parenDepth>0
                        ||i>frame.start&&"->".equals(tokens.get(i-1).text)&&!"switch".equals(frame.control)
                        ||next.switchExpression||i>frame.start&&"]".equals(tokens.get(i-1).text)&&contains(tokens,frame.start,i,"new");
                stack.add(next);
            } else if("}".equals(t)) {
                if(stack.size()>1)stack.remove(stack.size()-1);
                closed.put(i,frame);
                Frame parent=stack.get(stack.size()-1);
                if(!frame.continuesExpression)parent.start=i+1;
            } else if("(".equals(t))frame.parenDepth++;
            else if(")".equals(t))frame.parenDepth=Math.max(0,frame.parenDepth-1);
            else if(";".equals(t)&&frame.parenDepth==0) {frame.start=i+1;frame.enumMembers=true;}
            else if((":".equals(t)||"->".equals(t))&&"switch".equals(frame.control)&&frame.parenDepth==0)frame.start=i+1;
        }
        Frame frame=stack.get(stack.size()-1);int start=frame.start,end=tokens.size();
        int grammarStart=declarationStart(tokens,start,end);
        String prev=end==0?"":tokens.get(end-1).text;
        if("..".equals(prev)||"...".equals(prev)||".".equals(prev)&&end>1&&".".equals(tokens.get(end-2).text))
            return context(Place.NONE,TypeRole.ANY,"",words(""),prev);
        String owner="";for(int i=stack.size()-1;i>=0;i--)if(type(stack.get(i).kind)){owner=stack.get(i).owner;break;}
        boolean staticScope=type(frame.kind)&&contains(tokens,start,end,"static");
        for(int i=stack.size()-1;i>=0;i--){Frame scope=stack.get(i);if(type(scope.kind))break;if(scope.staticContext){staticScope=true;break;}if(scope.method)break;}
        Set<String> expressions=new HashSet<String>(EXPRESSIONS);
        if(staticScope)expressions.removeAll(words("this super"));
        List<Integer> parens=new ArrayList<Integer>();
        for(int i=start;i<end;i++){String t=tokens.get(i).text;if("(".equals(t))parens.add(i);else if(")".equals(t)&&!parens.isEmpty())parens.remove(parens.size()-1);}
        boolean inType=type(frame.kind),root="root".equals(frame.kind);
        if(root&&(contains(tokens,start,end,"import")||contains(tokens,start,end,"package")))
            return context(Place.IMPORT,TypeRole.ANY,owner,words("static"),prev);
        boolean member=".".equals(prev)||"::".equals(prev);
        if("@".equals(prev))return context(Place.TYPE,TypeRole.ANNOTATION,owner,root||inType?words("interface"):words(""),prev);
        int angle=last(tokens,start,end,"<");
        if(angle>=0&&angle>start&&identifier(tokens.get(angle-1).text)
                &&!contains(tokens,angle+1,end,">",">>",">>>",";","=")&&genericPosition(tokens,start,angle,inType,parens))
            return context(Place.TYPE,TypeRole.ANY,owner,"?".equals(prev)?words("extends super"):words(""),prev);
        int declaration=lastDeclaration(tokens,start,end);
        if(declaration>=0) {
            String kind=tokens.get(declaration).text;
            if(declaration==end-1)return context(Place.NAME,TypeRole.ANY,owner,words(""),prev);
            owner=tokens.get(declaration+1).text;
            int relation=last(tokens,declaration+1,end,"extends","implements","permits");
            if(relation>=0&&end>relation+1&&!",".equals(prev)&&!".".equals(prev)&&!"&".equals(prev)) {
                Set<String> allowed=words("");if("extends".equals(tokens.get(relation).text)&&!"interface".equals(kind))allowed.add("implements");
                if(EcjOptions.projectJdk()>=17&&contains(tokens,start,end,"sealed"))allowed.add("permits");
                return context(Place.TYPE_HEADER,TypeRole.ANY,owner,allowed,prev);
            }
            if(relation>=0)return context(Place.TYPE,"permits".equals(tokens.get(relation).text)?TypeRole.PERMITS
                    :"implements".equals(tokens.get(relation).text)||"interface".equals(kind)
                    ?TypeRole.INTERFACE:TypeRole.CLASS_EXTENDS,owner,words(""),prev);
            if("record".equals(kind)&&!parens.isEmpty())return parameter(tokens,parens.get(parens.size()-1)+1,end,owner,false);
            Set<String> allowed=words("implements");if("class".equals(kind)||"interface".equals(kind))allowed.add("extends");
            if(EcjOptions.projectJdk()>=17&&contains(tokens,start,end,"sealed"))allowed.add("permits");
            return context(Place.TYPE_HEADER,TypeRole.ANY,owner,allowed,prev);
        }
        int throwsAt=last(tokens,start,end,"throws");
        if(throwsAt>=0)return context(Place.TYPE,TypeRole.THROWABLE,owner,words(""),prev);
        int newAt=last(tokens,start,end,"new");
        if(newAt>=0&&!contains(tokens,newAt+1,end,"(","[","{"))
            return context(Place.TYPE,TypeRole.CONSTRUCTOR,owner,new HashSet<String>(PRIMITIVES),prev);
        if(member) {
            boolean typeQualifier=inType&&!contains(tokens,grammarStart,end,"=","(","new")
                    ||last(tokens,start,end,"instanceof")>=0;
            return context(typeQualifier?Place.TYPE:Place.MEMBER,TypeRole.ANY,owner,words(""),prev);
        }
        if(!parens.isEmpty()) {
            int open=parens.get(parens.size()-1);String before=open>start?tokens.get(open-1).text:"";
            if("catch".equals(before))return parameter(tokens,open+1,end,owner,true);
            if(annotationParen(tokens,start,open))
                return context(Place.EXPRESSION,TypeRole.ANY,owner,new HashSet<String>(expressions),prev);
            if(lambdaParameters(source,tokens.get(open).start)) {
                int comma=last(tokens,open+1,end,",");int parameterStart=comma<0?open+1:comma+1;
                if(!declarationPrefix(tokens,parameterStart,end))return context(Place.NAME,TypeRole.ANY,owner,words(""),prev);
                Set<String> allowed=words("final");allowed.addAll(PRIMITIVES);if(EcjOptions.projectJdk()>=11)allowed.add("var");
                return context(Place.PARAMETER,TypeRole.ANY,owner,withoutPresent(allowed,tokens,parameterStart,end),prev);
            }
            if(inType&&!contains(tokens,grammarStart,open,"=")&&!contains(tokens,grammarStart,open,"new"))
                return parameter(tokens,open+1,end,owner,false);
            if("for".equals(before)&&!contains(tokens,open+1,end,"=")) {
                Set<String> allowed=new HashSet<String>(PRIMITIVES);allowed.add("final");if(EcjOptions.projectJdk()>=10)allowed.add("var");
                return context(Place.STATEMENT,TypeRole.ANY,owner,allowed,prev);
            }
            if("try".equals(before)&&!contains(tokens,open+1,end,"=")) {
                Set<String> allowed=words("final");if(EcjOptions.projectJdk()>=10)allowed.add("var");
                return context(Place.STATEMENT,TypeRole.ANY,owner,allowed,prev);
            }
            if(open>start+1&&"@".equals(tokens.get(open-2).text))
                return context(Place.EXPRESSION,TypeRole.ANY,owner,new HashSet<String>(expressions),prev);
            return expression(tokens,start,end,owner,prev,expressions);
        }
        if("new".equals(prev))return context(Place.TYPE,TypeRole.CONSTRUCTOR,owner,new HashSet<String>(PRIMITIVES),prev);
        if("instanceof".equals(prev))return context(Place.TYPE,TypeRole.ANY,owner,words(""),prev);
        if(root) {
            Set<String> allowed=words("package import public abstract final strictfp class interface enum");
            if(EcjOptions.projectJdk()>=16)allowed.add("record");if(EcjOptions.projectJdk()>=17)allowed.add("sealed");
            if(start>0||contains(tokens,0,start,"package"))allowed.remove("package");
            return context(Place.TOP_LEVEL,TypeRole.ANY,owner,withoutPresent(allowed,tokens,start,end),prev);
        }
        boolean inlineLoop=false;
        if(!inType) {
            int close=last(tokens,start,end,")");int inline=last(tokens,start,end,"if","for","while","synchronized");
            if(inline>=0&&close>inline&&declarationPrefix(tokens,close+1,end)) {
                inlineLoop="for".equals(tokens.get(inline).text)||"while".equals(tokens.get(inline).text);start=close+1;
            }
            if(start<end&&("else".equals(tokens.get(start).text)||"do".equals(tokens.get(start).text))) {
                inlineLoop|="do".equals(tokens.get(start).text);start++;
            }
        }
        boolean expression=contains(tokens,Math.max(start,grammarStart),end,"=","return","throw","->","assert",":","?","+","-","*","/","&&","||","==","!=");
        if(expression||"array".equals(frame.kind))return expression(tokens,start,end,owner,prev,expressions);
        if(inType) {
            if("enum".equals(frame.kind)&&!frame.enumMembers)return context(Place.NAME,TypeRole.ANY,owner,words(""),prev);
            if(contains(tokens,grammarStart,end,")")&&!contains(tokens,grammarStart,end,"="))
                return context(Place.TYPE_HEADER,TypeRole.ANY,owner,"annotation".equals(frame.kind)?words("default"):words("throws"),prev);
            Set<String> allowed=new HashSet<String>(PRIMITIVES);allowed.addAll(words("public protected private abstract static final strictfp native synchronized transient volatile void class interface enum"));
            if("interface".equals(frame.kind)) {allowed.removeAll(words("protected native synchronized transient volatile"));allowed.add("default");if(EcjOptions.projectJdk()<9)allowed.remove("private");}
            if("annotation".equals(frame.kind))allowed.removeAll(words("protected private abstract native synchronized transient volatile void default"));
            if("record".equals(frame.kind))allowed.removeAll(words("abstract native transient volatile"));
            if(EcjOptions.projectJdk()>=16)allowed.add("record");if(EcjOptions.projectJdk()>=17)allowed.add("sealed");
            if(!declarationPrefix(tokens,start,end))return context(Place.NAME,TypeRole.ANY,owner,words(""),prev);
            return context(Place.TYPE_BODY,TypeRole.ANY,owner,withoutPresent(allowed,tokens,start,end),prev);
        }
        if(completeTypePrefix(tokens,start,end))return context(Place.NAME,TypeRole.ANY,owner,words(""),prev);
        if(!declarationPrefix(tokens,start,end))return expression(tokens,start,end,owner,prev,expressions);
        Set<String> allowed=new HashSet<String>(PRIMITIVES);allowed.addAll(expressions);
        allowed.addAll(words("final abstract strictfp class if for while do try switch synchronized return throw assert"));
        if(EcjOptions.projectJdk()>=10)allowed.add("var");if(EcjOptions.projectJdk()>=16)allowed.addAll(words("enum record interface"));
        if(inlineLoop||enclosed(stack,"for","while","do","switch"))allowed.add("break");
        if(inlineLoop||enclosed(stack,"for","while","do"))allowed.add("continue");
        if("switch".equals(frame.control))allowed.addAll(words("case default"));
        if(EcjOptions.projectJdk()>=14&&switchExpression(stack))allowed.add("yield");
        if(start>0&&closed.containsKey(start-1)){
            Frame preceding=closed.get(start-1);
            if("if".equals(preceding.control))allowed.add("else");
            if("try".equals(preceding.control)||"catch".equals(preceding.control))allowed.addAll(words("catch finally"));
        }
        boolean returnAllowed=false,statics=false;
        for(int i=stack.size()-1;i>=0;i--){Frame scope=stack.get(i);if(type(scope.kind))break;if(scope.boundary){returnAllowed=scope.method||"block".equals(scope.kind);statics=scope.staticContext;break;}}
        if(!returnAllowed)allowed.remove("return");if(statics)allowed.removeAll(words("this super"));
        return context(Place.STATEMENT,TypeRole.ANY,owner,withoutPresent(allowed,tokens,start,end),prev);
    }
    private static JavaCompletionContext parameter(List<Tok> tokens,int start,int end,String owner,boolean caught) {
        int comma=last(tokens,start,end,",");if(comma>=0)start=comma+1;
        int union=caught?last(tokens,start,end,"|"):-1;if(union>=0)start=union+1;
        if(!declarationPrefix(tokens,start,end))return context(Place.NAME,TypeRole.ANY,owner,words(""),"");
        Set<String> allowed=caught?words(""):new HashSet<String>(PRIMITIVES);if(union<0)allowed.add("final");
        return context(Place.PARAMETER,caught?TypeRole.THROWABLE:TypeRole.ANY,owner,withoutPresent(allowed,tokens,start,end),"");
    }
    private static JavaCompletionContext expression(List<Tok> tokens,int start,int end,String owner,String previous,Set<String> expressions) {
        if("new".equals(previous))return context(Place.TYPE,TypeRole.CONSTRUCTOR,owner,new HashSet<String>(PRIMITIVES),previous);
        if("instanceof".equals(previous))return context(Place.TYPE,TypeRole.ANY,owner,words(""),previous);
        Set<String> allowed=new HashSet<String>(expressions);
        if(end>start&&(identifier(previous)||")".equals(previous)||"]".equals(previous)))allowed.add("instanceof");
        // 基本类型与 void 的 class 字面量同样是表达式; 具体插入位置由后缀来区分。
        // Primitive and void class literals are expressions too; the suffix disambiguates insertion.
        return context(Place.EXPRESSION,TypeRole.ANY,owner,allowed,previous);
    }
    private static JavaCompletionContext context(Place place,TypeRole role,String owner,Set<String> allowed,String previous) {
        return new JavaCompletionContext(place,role,owner,allowed,previous);
    }
    private static Set<String> withoutPresent(Set<String> allowed,List<Tok> tokens,int start,int end) {
        for(int i=start;i<end;i++){String t=tokens.get(i).text;if(MODIFIERS.contains(t))allowed.remove(t);
            if("public".equals(t)||"private".equals(t)||"protected".equals(t))allowed.removeAll(words("public protected private"));
            if("final".equals(t))allowed.removeAll(words("abstract sealed volatile"));if("volatile".equals(t))allowed.remove("final");
            if("abstract".equals(t))allowed.removeAll(words("final native synchronized"));
            if("static".equals(t))allowed.remove("default");if("default".equals(t))allowed.removeAll(words("abstract static private"));}
        return allowed;
    }
    private static boolean declarationPrefix(List<Tok> tokens,int start,int end) {
        return declarationStart(tokens,start,end)==end;
    }
    private static boolean completeTypePrefix(List<Tok> tokens,int start,int end) {
        start=declarationStart(tokens,start,end);
        if(start==end)return false;boolean generic=false;
        for(int i=start;i<end;i++){String t=tokens.get(i).text;if("<".equals(t))generic=true;
            else if(">".equals(t)||">>".equals(t)||">>>".equals(t)){if(!generic)return false;}
            else if(!identifier(t)&&!".".equals(t)&&!"[".equals(t)&&!"]".equals(t)&&!",".equals(t))return false;}
        return true;
    }
    private static int declarationStart(List<Tok> tokens,int start,int end) {
        while(start<end) {
            if(MODIFIERS.contains(tokens.get(start).text)){start++;continue;}
            if("@".equals(tokens.get(start).text)) {
                start++;if(start==end)return start;start++;
                while(start+1<end&&".".equals(tokens.get(start).text))start+=2;
                if(start<end&&"(".equals(tokens.get(start).text)) {
                    int depth=0;do{String t=tokens.get(start++).text;if("(".equals(t))depth++;else if(")".equals(t))depth--;}while(start<end&&depth>0);
                }
                continue;
            }
            if("<".equals(tokens.get(start).text)) {
                int depth=0;do{String t=tokens.get(start++).text;if("<".equals(t))depth++;else if(">".equals(t))depth--;else if(">>".equals(t))depth-=2;else if(">>>".equals(t))depth-=3;}while(start<end&&depth>0);
                if(depth>0)return start-1;
                continue;
            }
            return start;
        }
        return start;
    }
    private static boolean genericPosition(List<Tok> tokens,int start,int angle,boolean typeBody,List<Integer> parens) {
        if(!parens.isEmpty()) {
            int open=parens.get(parens.size()-1);String before=open>start?tokens.get(open-1).text:"";
            if(words("if while for switch assert synchronized").contains(before))return false;
            if(!typeBody&&open>start&&identifier(before)&&!"return".equals(before)&&!"throw".equals(before))return false;
            return true;
        }
        return !contains(tokens,start,angle,"=","return","throw","+","-","?",":");
    }
    private static boolean type(String kind){return "class".equals(kind)||"interface".equals(kind)||"enum".equals(kind)||"record".equals(kind)||"annotation".equals(kind);}
    private static boolean methodHeader(List<Tok> tokens,int start,int end) {
        // 注解与参数内容不会改变所属的可调用体。
        // Annotations and parameter contents do not change the enclosing callable.
        int depth=0;boolean declarator=false;
        for(int i=start;i<end;i++) {
            checkCancelled();String t=tokens.get(i).text;
            if("@".equals(t)){i=declarationStart(tokens,i,end)-1;continue;}
            if(depth==0&&("=".equals(t)||"new".equals(t)||"->".equals(t)||declarator&&"default".equals(t)))return false;
            if("(".equals(t)){if(depth==0&&i>start&&identifier(tokens.get(i-1).text))declarator=true;depth++;}
            else if(")".equals(t))depth--;
        }
        return declarator&&depth==0;
    }
    private static boolean controlHeaderBeforeBrace(List<Tok> tokens,int start,int end) {
        int depth=0;
        for(int i=end-1;i>=start;i--){checkCancelled();String t=tokens.get(i).text;
            if(")".equals(t))depth++;
            else if("(".equals(t)&&--depth==0)return i>start&&words("for if while switch try catch synchronized").contains(tokens.get(i-1).text);}
        return false;
    }
    private static boolean identifier(String text){return text.length()>0&&Character.isJavaIdentifierStart(text.charAt(0))&&!MODIFIERS.contains(text);}
    private static void checkCancelled(){if(Thread.currentThread().isInterrupted())throw new CancellationException();}
    private static int last(List<Tok> tokens,int start,int end,String... words){for(int i=end-1;i>=start;i--){checkCancelled();for(String word:words)if(word.equals(tokens.get(i).text))return i;}return -1;}
    private static int lastDeclaration(List<Tok> tokens,int start,int end){
        int head=declarationStart(tokens,start,end);
        for(int i=end-1;i>=start;i--)if(words("class interface enum record").contains(tokens.get(i).text)
                &&(!"record".equals(tokens.get(i).text)||i==head&&(i+1==end
                    ||identifier(tokens.get(i+1).text)&&!"instanceof".equals(tokens.get(i+1).text)))
                &&!(i>start&&(".".equals(tokens.get(i-1).text)||"::".equals(tokens.get(i-1).text))))return i;
        return -1;
    }
    private static boolean annotationParen(List<Tok> tokens,int start,int open){int name=open-1;while(name-2>=start&&".".equals(tokens.get(name-1).text))name-=2;return name>start&&"@".equals(tokens.get(name-1).text);}
    private static boolean contains(List<Tok> tokens,int start,int end,String... words){return last(tokens,start,end,words)>=0;}
    private static boolean enclosed(List<Frame> stack,String... words){for(int i=stack.size()-1;i>=0;i--){Frame frame=stack.get(i);if(frame.switchExpression)return false;for(String word:words)if(word.equals(frame.control))return true;if(frame.boundary)return false;}return false;}
    private static boolean switchExpression(List<Frame> stack){for(int i=stack.size()-1;i>=0;i--){Frame frame=stack.get(i);if(frame.switchExpression)return true;if(frame.boundary)return false;}return false;}
    private static boolean lambdaParameters(String source,int open){int depth=0;for(JavaLexer.Token token:tokens(source.substring(open))){String t=source.substring(open+token.start,open+token.end);if("(".equals(t))depth++;else if(")".equals(t)&&--depth==0){String rest=source.substring(open+token.end).trim();return rest.startsWith("->");}}return false;}
    /**
     * ECJ 扫描能处理多行文本块, 不会把它们后面的代码一并吞掉。
     * ECJ scanning handles multiline text blocks without swallowing the code following them.
     */
    private static List<JavaLexer.Token> tokens(String source) {
        List<JavaLexer.Token> result=new ArrayList<JavaLexer.Token>();
        Scanner scanner=new Scanner(true,false,false,ClassFileConstants.JDK21,ClassFileConstants.JDK21,null,null,true,false);
        scanner.setSource(source.toCharArray());
        while(scanner.currentPosition<source.length()) {
            checkCancelled();
            int before=scanner.currentPosition,token;
            try{token=scanner.getNextToken();}catch(org.eclipse.jdt.core.compiler.InvalidInputException malformed){token=-1;}
            if(token==TerminalTokens.TokenNameEOF)break;
            int start=Math.max(0,scanner.startPosition),end=Math.min(source.length(),scanner.currentPosition);
            if(end<=before){scanner.currentPosition=before+1;continue;}
            int kind=JavaLexer.T_OP;
            if(token==TerminalTokens.TokenNameCOMMENT_LINE||token==TerminalTokens.TokenNameCOMMENT_BLOCK||token==TerminalTokens.TokenNameCOMMENT_JAVADOC)kind=JavaLexer.T_COMMENT;
            else if(token==TerminalTokens.TokenNameStringLiteral||token==TerminalTokens.TokenNameTextBlock)kind=JavaLexer.T_STRING;
            else if(token==TerminalTokens.TokenNameCharacterLiteral)kind=JavaLexer.T_CHAR;
            else if(token==-1&&start<source.length()) {
                if(source.charAt(start)=='"')kind=JavaLexer.T_STRING;
                else if(source.charAt(start)=='\'')kind=JavaLexer.T_CHAR;
                else if(source.startsWith("/*",start))kind=JavaLexer.T_COMMENT;
            }
            result.add(new JavaLexer.Token(start,end,kind));
        }
        return result;
    }
    private static boolean unfinished(String source,JavaLexer.Token token) {
        String text=source.substring(token.start,token.end);
        if(token.kind==JavaLexer.T_COMMENT)return text.startsWith("//")?!text.endsWith("\n")&&!text.endsWith("\r"):!text.endsWith("*/");
        char quote=token.kind==JavaLexer.T_CHAR?'\'':'"';return text.length()<2||text.charAt(text.length()-1)!=quote;
    }
    private static Map<Integer,String> typeBodies(final String source) {
        final Map<Integer,String> result=new HashMap<Integer,String>();
        try {
            checkCancelled();
            CompilationUnitDeclaration unit=EcjDiagnosticsCore.parseAst(source);if(unit==null)return result;
            checkCancelled();
            unit.traverse(new ASTVisitor(){
                private boolean add(TypeDeclaration type){checkCancelled();int pos=Math.max(0,type.bodyStart-1);
                    if(pos<source.length()&&source.charAt(pos)=='{'){
                        int kind=TypeDeclaration.kind(type.modifiers);result.put(pos,kind==TypeDeclaration.INTERFACE_DECL?"interface":kind==TypeDeclaration.ENUM_DECL?"enum":kind==TypeDeclaration.RECORD_DECL?"record":kind==TypeDeclaration.ANNOTATION_TYPE_DECL?"annotation":"class");}
                    return true;}
                @Override public boolean visit(TypeDeclaration type,CompilationUnitScope scope){return add(type);}
                @Override public boolean visit(TypeDeclaration type,ClassScope scope){return add(type);}
                @Override public boolean visit(TypeDeclaration type,BlockScope scope){return add(type);}
            },unit.scope);
        }catch(CancellationException cancelled){throw cancelled;}catch(Throwable ignored){ }
        return result;
    }
}
