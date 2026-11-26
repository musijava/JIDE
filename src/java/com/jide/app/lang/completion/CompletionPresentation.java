package com.jide.app.lang.completion;

import com.jide.app.lang.ecj.EcjCompletionCore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CompletionPresentation {
    public static final int CLASS = 0, METHOD = 1, FIELD = 2, VARIABLE = 3, KEYWORD = 4;

    public static final class Row {
        public final String name, parameters, tail, type;
        public final int icon;
        public final boolean staticMember;
        public final boolean boldName;
        private final String rawParameters, rawType, classIdentity;

        public Row(String name, String detail, String parameters, int kind, String owner,
                boolean staticMember) {
            this(name,detail,parameters,kind,owner,staticMember,false);
        }

        public Row(String name, String detail, String parameters, int kind, String owner,
                boolean staticMember, boolean directMember) {
            this(name,detail,parameters,kind,owner,staticMember,directMember,detail,parameters);
        }

        public Row(String name, String detail, String parameters, int kind, String owner,
                boolean staticMember, boolean directMember, String fullDetail, String fullParameters) {
            this.name = value(name);
            this.parameters = parameters == null ? "" : "(" + parameters + ")";
            rawParameters = parameters==null?null:fullParameters==null?parameters:fullParameters;
            rawType = fullDetail==null?value(detail):fullDetail;
            classIdentity = kind==EcjCompletionCore.K_TYPE?rawType:"";
            this.staticMember = staticMember;
            if (kind == EcjCompletionCore.K_TYPE) {
                icon = CLASS;
                String qualified = value(detail);
                int nested = qualified.indexOf('$');
                if (nested >= 0) qualified = qualified.substring(0, nested);
                int end = qualified.lastIndexOf('.');
                tail = end > 0 ? " " + qualified.substring(0, end) : "";
                type = "";
            } else {
                icon = kind == EcjCompletionCore.K_KEYWORD ? KEYWORD
                        : parameters != null ? METHOD
                        : kind == EcjCompletionCore.K_VAR ? VARIABLE : FIELD;
                type = icon == KEYWORD ? "" : value(detail);
                tail = "";
            }
            boldName = directMember && (icon == METHOD || icon == FIELD);
        }

        private Row(Row row,String parameters,String type) {
            name=row.name;this.parameters=parameters;tail=row.tail;this.type=type;
            icon=row.icon;staticMember=row.staticMember;boldName=row.boldName;
            rawParameters=row.rawParameters;rawType=row.rawType;classIdentity=row.classIdentity;
        }

        public String label() { return name + parameters + tail; }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Row)) return false;
            Row r = (Row) other;
            return icon == r.icon && staticMember == r.staticMember && boldName == r.boldName && name.equals(r.name)
                    && parameters.equals(r.parameters) && tail.equals(r.tail) && type.equals(r.type);
        }

        @Override public int hashCode() { return (label().hashCode() * 31 + type.hashCode()) * 31 + (boldName ? 1 : 0); }
    }

    /**
     * 在整个候选集合内缩短显示签名；标识冲突的项保留其限定部分。
     * Shorten display signatures across the whole lookup; conflicting identities keep their
     * qualifiers.
     */
    public static List<Row> compactTypes(List<Row> rows) {
        if(rows==null||rows.isEmpty())return Collections.emptyList();
        Map<String,Set<String>> identities=new HashMap<String,Set<String>>();
        List<List<TypeName>> parameterNames=new ArrayList<List<TypeName>>(),typeNames=new ArrayList<List<TypeName>>();
        for(Row row:rows){
            List<TypeName> parameters=new ArrayList<TypeName>(),types=new ArrayList<TypeName>();
            if(row!=null){
                if(row.icon!=KEYWORD){
                    parameters=new TypeReader(value(row.rawParameters)).parameters();
                    if(row.icon==CLASS){
                        String identity=row.classIdentity.isEmpty()||"class".equals(row.classIdentity)?row.name:row.classIdentity;
                        for(TypeName type:new TypeReader(identity).single())register(identities,type);
                    }else types=new TypeReader(row.rawType).single();
                    for(TypeName type:parameters)register(identities,type);
                    for(TypeName type:types)register(identities,type);
                }
            }
            parameterNames.add(parameters);typeNames.add(types);
        }
        List<Row> out=new ArrayList<Row>(rows.size());
        for(int i=0;i<rows.size();i++){
            Row row=rows.get(i);
            if(row==null||row.icon==KEYWORD){out.add(row);continue;}
            String parameters=row.rawParameters==null?"":"("+compact(row.rawParameters,parameterNames.get(i),identities)+")";
            String type=row.icon==CLASS?row.type:compact(row.rawType,typeNames.get(i),identities);
            out.add(parameters.equals(row.parameters)&&type.equals(row.type)?row:new Row(row,parameters,type));
        }
        return out;
    }

    private static final class TypeName {
        final int start,end;final String display;String identity,simple;
        TypeName(int start,int end,String text){this.start=start;this.end=end;identity=text.replace('$','.');int dot=identity.lastIndexOf('.');simple=identity.substring(dot+1);display=simple;}
    }
    private static void register(Map<String,Set<String>> identities,TypeName name){
        Set<String> names=identities.get(name.simple);if(names==null){names=new HashSet<String>();identities.put(name.simple,names);}names.add(name.identity);
    }
    private static String compact(String text,List<TypeName> names,Map<String,Set<String>> identities){
        StringBuilder out=new StringBuilder();int previous=0;
        for(TypeName name:names){out.append(text,previous,name.start);Set<String> all=identities.get(name.simple);
            out.append(all!=null&&all.size()==1?name.display:text.substring(name.start,name.end));previous=name.end;}
        return out.append(text,previous,text.length()).toString();
    }

    /**
     * 小型类型签名读取器: 参数标识符有意不当作类型引用。
     * Small type-signature reader: parameter identifiers are deliberately not type references.
     */
    private static final class TypeReader {
        final String text;final List<TypeName> names=new ArrayList<TypeName>();int at;
        TypeReader(String text){this.text=text;}
        List<TypeName> single(){type(0);return names;}
        List<TypeName> parameters(){
            while(at<text.length()){
                int before=at;type(0);space();
                // 可选的源码参数名与尾随数组维度不属于类标识。
                // Optional source parameter name and trailing array dimensions are not class identities.
                identifier();space();while(at<text.length()&&text.charAt(at)!=',')at++;
                if(at<text.length())at++;if(at<=before)at=before+1;
            }
            return names;
        }
        void type(int depth){
            if(depth>64)return;space();annotations();space();
            if(word("final")){space();annotations();space();}
            if(take('?')){space();if(word("extends")||word("super"))type(depth+1);return;}
            int start=at;if(!identifier())return;
            while(at<text.length()&&text.charAt(at)=='.'&&at+1<text.length()&&Character.isJavaIdentifierStart(text.charAt(at+1))){at++;identifier();}
            String name=text.substring(start,at);
            TypeName declared=primitive(name)?null:new TypeName(start,at,name);
            if(declared!=null)names.add(declared);
            arguments(depth);space();
            // 带类型实参的外层类型(如 pkg.Outer<T>.Inner<U>)保留其嵌套写法。
            // Parameterized owners, e.g. pkg.Outer<T>.Inner<U>, retain their nesting syntax.
            while(at+1<text.length()&&text.charAt(at)=='.'&&Character.isJavaIdentifierStart(text.charAt(at+1))){
                at++;int nested=at;identifier();if(declared!=null){declared.simple=text.substring(nested,at);declared.identity+="."+declared.simple;}
                arguments(depth);space();
            }
            while(at<text.length()){
                if(take('[')){space();take(']');space();}
                else if(text.startsWith("...",at)){at+=3;space();}
                else break;
            }
            if(take('&'))type(depth+1);
        }
        void arguments(int depth){space();if(!take('<'))return;
            while(at<text.length()){
                int before=at;type(depth+1);space();if(take('>'))return;if(take(','))continue;
                if(at<=before)at++;else if(at<text.length()&&text.charAt(at)!='>')at++;
            }
        }
        void annotations(){space();while(take('@')){
            identifier();while(take('.'))identifier();space();if(take('(')){
                int depth=1;char quote=0;
                while(at<text.length()&&depth>0){char c=text.charAt(at++);
                    if(quote!=0){if(c=='\\'&&at<text.length())at++;else if(c==quote)quote=0;}
                    else if(c=='\''||c=='"')quote=c;else if(c=='(')depth++;else if(c==')')depth--;}
            }space();}}
        boolean identifier(){if(at>=text.length()||!Character.isJavaIdentifierStart(text.charAt(at)))return false;at++;while(at<text.length()&&Character.isJavaIdentifierPart(text.charAt(at)))at++;return true;}
        boolean word(String word){int end=at+word.length();if(text.startsWith(word,at)&&(end==text.length()||!Character.isJavaIdentifierPart(text.charAt(end)))){at=end;return true;}return false;}
        boolean take(char c){if(at<text.length()&&text.charAt(at)==c){at++;return true;}return false;}
        void space(){while(at<text.length()&&Character.isWhitespace(text.charAt(at)))at++;}
        static boolean primitive(String name){return " boolean byte short int long char float double void var ".contains(" "+name+" ");}
    }

    /**
     * CompletionCore 与 CompletionReuse 接受字面前缀，并遵守大小写设置。
     * CompletionCore and CompletionReuse accept literal prefixes, honoring the case setting.
     */
    public static int matchingPrefixLength(String name, String prefix, boolean caseSensitive) {
        if (name == null || prefix == null || prefix.length() == 0 || prefix.length() > name.length()) return 0;
        return (caseSensitive ? name.startsWith(prefix)
                : name.regionMatches(true, 0, prefix, 0, prefix.length())) ? prefix.length() : 0;
    }

    private static String value(String text) { return text == null ? "" : text; }
    private CompletionPresentation() { }
}
