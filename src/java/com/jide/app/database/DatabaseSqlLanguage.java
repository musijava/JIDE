package com.jide.app.database;

import com.jide.app.lang.JavaHighlighter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class DatabaseSqlLanguage {
    public static final int NORMAL=0, BLOCK_COMMENT=1, SINGLE_QUOTE=3, DOUBLE_QUOTE=4, BACKTICK=5;
    private static final int WORD=1, NUMBER=2, STRING=3, IDENTIFIER=4, COMMENT=5, SYMBOL=6, SPACE=7;
    private static final int MAX_ISSUES=100,MAX_COMPLETIONS=100;
    private static final String KEYWORD_TEXT="SELECT FROM WHERE INSERT INTO VALUES UPDATE SET DELETE CREATE ALTER DROP TABLE DATABASE SCHEMA INDEX VIEW SHOW DESCRIBE DESC EXPLAIN USE WITH RECURSIVE AS JOIN INNER LEFT RIGHT FULL CROSS OUTER ON USING AND OR NOT NULL IS IN EXISTS LIKE BETWEEN CASE WHEN THEN ELSE END DISTINCT ALL UNION INTERSECT EXCEPT GROUP BY HAVING ORDER ASC LIMIT OFFSET FOR SHARE LOCK OF NOWAIT SKIP LOCKED REPLACE TRUNCATE RENAME COLUMN ADD MODIFY CHANGE PRIMARY KEY FOREIGN REFERENCES CONSTRAINT UNIQUE DEFAULT AUTO_INCREMENT GENERATED ALWAYS STORED VIRTUAL IF TEMPORARY IGNORE DUPLICATE RETURNING OVER PARTITION ROWS RANGE CURRENT ROW PRECEDING FOLLOWING WINDOW TRUE FALSE BEGIN START TRANSACTION COMMIT ROLLBACK SAVEPOINT RELEASE GRANT REVOKE CALL PROCEDURE FUNCTION TRIGGER EVENT DELIMITER ANALYZE OPTIMIZE FLUSH KILL CHARACTER COLLATE ENGINE INT INTEGER BIGINT SMALLINT TINYINT MEDIUMINT DECIMAL NUMERIC DOUBLE FLOAT REAL BOOLEAN BIT CHAR VARCHAR TEXT LONGTEXT MEDIUMTEXT TINYTEXT BINARY VARBINARY BLOB LONGBLOB DATE TIME DATETIME TIMESTAMP YEAR JSON ENUM UNSIGNED SIGNED ZEROFILL NATURAL STRAIGHT_JOIN FORCE SQL_CALC_FOUND_ROWS SQL_NO_CACHE SQL_CACHE HIGH_PRIORITY LOW_PRIORITY QUICK CASCADE RESTRICT CHECK REFERENCES OUTFILE INFILE LOAD DATA LOCAL ESCAPED TERMINATED ENCLOSED LINES REPLACE";
    private static final Set<String> KEYWORDS=Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(KEYWORD_TEXT.split(" "))));
    private static final String[] FUNCTIONS={"COUNT","SUM","AVG","MIN","MAX","COALESCE","IFNULL","NULLIF","CONCAT","CONCAT_WS","SUBSTRING","TRIM","LOWER","UPPER","LENGTH","CHAR_LENGTH","ROUND","ABS","CEIL","FLOOR","NOW","CURRENT_TIMESTAMP","CURRENT_DATE","CURRENT_TIME","DATE_FORMAT","DATEDIFF","TIMESTAMPDIFF","DATE_ADD","DATE_SUB","CAST","CONVERT","JSON_EXTRACT","JSON_UNQUOTE","JSON_OBJECT","JSON_ARRAY","GROUP_CONCAT","ROW_NUMBER","RANK","DENSE_RANK","LAG","LEAD","IF","DATABASE","VERSION","UUID","LAST_INSERT_ID"};
    private static final Map<String,String> HEAD_TYPOS=new HashMap<String,String>();
    static {
        typo("SELECT","SELEC","SELET","SELCT","SLECT","SELEECT");
        typo("UPDATE","UPDTE","UDPATE","UPATE");typo("INSERT","INSER","INSRET","INSET");
        typo("DELETE","DELET","DELTE");typo("CREATE","CREAT","CRAETE");
        typo("ALTER","ALTR");typo("DROP","DORP");typo("EXPLAIN","EXPLIN");
        typo("DESCRIBE","DESCIRBE","DESCRBE");
    }
    private DatabaseSqlLanguage(){}
    private static void typo(String correct,String...words){for(String word:words)HEAD_TYPOS.put(word,correct);}
    public static Set<String> keywords(){return KEYWORDS;}

    public static final class Issue {
        public final int start,end;
        public final String message,replacement;
        public Issue(int start,int end,String message,String replacement){this.start=start;this.end=end;this.message=message;this.replacement=replacement;}
    }
    private static final class Token {
        final int start,end,kind;final String text;final boolean closed,lineComment;
        Token(int start,int end,int kind,String text,boolean closed){this(start,end,kind,text,closed,false);}
        Token(int start,int end,int kind,String text,boolean closed,boolean lineComment){
            this.start=start;this.end=end;this.kind=kind;this.text=text;this.closed=closed;this.lineComment=lineComment;
        }
        String upper(){return text.toUpperCase(Locale.ROOT);}
    }
    private static final class Scan {
        final List<Token> tokens=new ArrayList<Token>();int endState;
    }
    private static Scan scan(String text,int initial){
        Scan result=new Scan();int i=0,state=initial==BLOCK_COMMENT||initial==SINGLE_QUOTE||initial==DOUBLE_QUOTE||initial==BACKTICK?initial:NORMAL;
        while(i<text.length()){
            int start=i;char c=text.charAt(i);
            if(state==BLOCK_COMMENT||c=='/'&&i+1<text.length()&&text.charAt(i+1)=='*'){
                int body=state==BLOCK_COMMENT?i:i+2;int close=text.indexOf("*/",body);
                i=close<0?text.length():close+2;state=close<0?BLOCK_COMMENT:NORMAL;
                result.tokens.add(new Token(start,i,COMMENT,text.substring(start,i),close>=0));continue;
            }
            if(state==SINGLE_QUOTE||state==DOUBLE_QUOTE||state==BACKTICK||c=='\''||c=='"'||c=='`'){
                char quote=state==SINGLE_QUOTE?'\'':state==DOUBLE_QUOTE?'"':state==BACKTICK?'`':c;
                boolean continuation=state!=NORMAL;int content=continuation?i:i+1;i=content;boolean closed=false;
                while(i<text.length()){
                    char current=text.charAt(i++);
                    if(current=='\\'&&quote!='`'&&i<text.length()){i++;continue;}
                    if(current==quote){if(i<text.length()&&text.charAt(i)==quote){i++;continue;}closed=true;break;}
                }
                state=closed?NORMAL:quote=='\''?SINGLE_QUOTE:quote=='"'?DOUBLE_QUOTE:BACKTICK;
                result.tokens.add(new Token(start,i,quote=='`'?IDENTIFIER:STRING,text.substring(start,i),closed));continue;
            }
            if(c=='#'||c=='-'&&i+1<text.length()&&text.charAt(i+1)=='-'&&(i+2==text.length()||Character.isWhitespace(text.charAt(i+2))||Character.isISOControl(text.charAt(i+2)))){
                while(i<text.length()&&text.charAt(i)!='\n'&&text.charAt(i)!='\r')i++;
                result.tokens.add(new Token(start,i,COMMENT,text.substring(start,i),true,true));continue;
            }
            if(Character.isWhitespace(c)){
                while(i<text.length()&&Character.isWhitespace(text.charAt(i)))i++;
                result.tokens.add(new Token(start,i,SPACE,text.substring(start,i),true));continue;
            }
            if(identifierStart(c)){
                i++;while(i<text.length()&&identifierPart(text.charAt(i)))i++;
                result.tokens.add(new Token(start,i,WORD,text.substring(start,i),true));continue;
            }
            if(Character.isDigit(c)||c=='.'&&i+1<text.length()&&Character.isDigit(text.charAt(i+1))){
                i++;
                while(i<text.length()){
                    char current=text.charAt(i);
                    if(Character.isDigit(current)||current=='.'||current=='x'||current=='X'||current=='b'||current=='B'
                            ||current>='a'&&current<='f'||current>='A'&&current<='F'){i++;continue;}
                    if((current=='+'||current=='-')&&i>start&&(text.charAt(i-1)=='e'||text.charAt(i-1)=='E')){i++;continue;}
                    break;
                }
                result.tokens.add(new Token(start,i,NUMBER,text.substring(start,i),true));continue;
            }
            i++;result.tokens.add(new Token(start,i,SYMBOL,text.substring(start,i),true));
        }
        result.endState=state;return result;
    }
    private static boolean identifierStart(char value){return Character.isLetter(value)||value=='_'||value=='$';}
    private static boolean identifierPart(char value){return Character.isLetterOrDigit(value)||value=='_'||value=='$';}

    public static JavaHighlighter.LineTokens highlightLine(CharSequence line,int startState,JavaHighlighter.Token[] reuse){
        Scan scanned=scan(line.toString(),startState);
        JavaHighlighter.Token[] result=reuse==null?new JavaHighlighter.Token[Math.max(8,scanned.tokens.size())]:reuse;
        if(result.length<scanned.tokens.size())result=Arrays.copyOf(result,scanned.tokens.size());
        int count=0;
        for(Token token:scanned.tokens){
            int kind=token.kind==COMMENT?JavaHighlighter.T_COMMENT:token.kind==STRING||token.kind==IDENTIFIER?JavaHighlighter.T_STRING
                    :token.kind==NUMBER?JavaHighlighter.T_NUMBER:token.kind==WORD&&KEYWORDS.contains(token.upper())?JavaHighlighter.T_KEYWORD:JavaHighlighter.T_PLAIN;
            JavaHighlighter.Token paintToken=kind==JavaHighlighter.T_COMMENT||kind==JavaHighlighter.T_STRING
                    ?JavaHighlighter.Token.nonCode(token.start,token.end,kind,token.start==0&&startState!=NORMAL,
                            !token.closed||token.lineComment)
                    :new JavaHighlighter.Token(token.start,token.end,kind);
            result[count++]=paintToken;
        }
        return new JavaHighlighter.LineTokens(result,count,scanned.endState);
    }
    private static List<Token> significant(Scan scan){
        List<Token> result=new ArrayList<Token>();for(Token token:scan.tokens)if(token.kind!=SPACE&&token.kind!=COMMENT)result.add(token);return result;
    }
    public static List<Issue> analyze(String input){
        String text=input==null?"":input;Scan scanned=scan(text,NORMAL);List<Issue> issues=new ArrayList<Issue>();
        for(Token token:scanned.tokens)if(!token.closed){
            String ending=token.kind==COMMENT?"*/":token.kind==IDENTIFIER?"`":token.text.startsWith("\"")?"\"":"'";
            issues.add(new Issue(token.start,token.end,token.kind==COMMENT?"块注释缺少 */":token.kind==IDENTIFIER?"字段或表名缺少结束反引号":"字符串缺少结束引号",token.text+ending));
        }
        List<Token> tokens=significant(scanned);List<Token> parentheses=new ArrayList<Token>();boolean head=true;
        for(int i=0;i<tokens.size()&&issues.size()<MAX_ISSUES;i++){
            Token token=tokens.get(i);
            if(token.kind==SYMBOL&&token.text.equals(";")){head=true;continue;}
            if(head&&token.kind==WORD){String replacement=HEAD_TYPOS.get(token.upper());if(replacement!=null)issues.add(new Issue(token.start,token.end,"SQL 关键字可能应为 "+replacement,replacement));head=false;}
            else if(token.kind!=COMMENT)head=false;
            if(token.kind==SYMBOL&&token.text.equals("("))parentheses.add(token);
            else if(token.kind==SYMBOL&&token.text.equals(")")){
                if(parentheses.isEmpty())issues.add(new Issue(token.start,token.end,"没有对应左括号的 )",""));
                else parentheses.remove(parentheses.size()-1);
            }
            if(i>=2&&token.kind==WORD&&(token.upper().equals("FORM")||token.upper().equals("FRM"))
                    &&tokens.get(i-1).text.equals("*")&&tokens.get(i-2).upper().equals("SELECT"))
                issues.add(new Issue(token.start,token.end,"SELECT * 后应使用 FROM","FROM"));
        }
        if(!parentheses.isEmpty()&&issues.size()<MAX_ISSUES){
            StringBuilder closing=new StringBuilder();for(int i=0;i<parentheses.size();i++)closing.append(')');
            issues.add(new Issue(text.length(),text.length(),"缺少 "+parentheses.size()+" 个右括号",closing.toString()));
        }
        return Collections.unmodifiableList(issues);
    }
    /**
     * 仅在一次新的边界插入后修正完整且无歧义的关键字。
     * 替换内容、撤销、标识符、字面量与未完成的 token 一律不修正。
     * Correct only a completed, unambiguous keyword after a fresh boundary insertion.
     * Replacements, undo, identifiers, literals and incomplete tokens never qualify.
     */
    public static Issue automaticCorrection(String before,String text,int cursor){
        if(before==null||text==null||cursor<=0||cursor>text.length())return null;
        int added=text.length()-before.length(),at=cursor-added;
        if(added<=0||added>64||at<0||!Character.isWhitespace(text.charAt(cursor-1))
                ||!text.regionMatches(0,before,0,at)
                ||!text.substring(cursor).equals(before.substring(at)))return null;
        int end=cursor;while(end>0&&Character.isWhitespace(text.charAt(end-1)))end--;
        List<Token> tokens=significant(scan(text,NORMAL));boolean head=true;
        for(int i=0;i<tokens.size();i++){
            Token token=tokens.get(i);
            if(token.kind==SYMBOL&&token.text.equals(";")){head=true;continue;}
            if(token.end==end&&token.kind==WORD){
                String replacement=head?HEAD_TYPOS.get(token.upper()):null;
                if(replacement==null&&i>=2&&(token.upper().equals("FORM")||token.upper().equals("FRM"))
                        &&tokens.get(i-1).text.equals("*")&&tokens.get(i-2).upper().equals("SELECT"))replacement="FROM";
                return replacement==null?null:new Issue(token.start,token.end,"SQL 关键字已修正为 "+replacement,replacement);
            }
            head=false;
        }
        return null;
    }
    public static int[] statementAt(String input,int cursor){
        String text=input==null?"":input;int position=Math.max(0,Math.min(text.length(),cursor));
        List<int[]> spans=new ArrayList<int[]>();int start=0;
        for(Token token:scan(text,NORMAL).tokens)if(token.kind==SYMBOL&&token.text.equals(";")){spans.add(trim(text,start,token.start));start=token.end;}
        spans.add(trim(text,start,text.length()));
        int[] previous=null;
        for(int[] span:spans){
            if(position<=span[1]){if(span[0]<span[1])return span;return previous==null?span:previous;}
            if(span[0]<span[1])previous=span;
        }
        return previous==null?new int[]{position,position}:previous;
    }
    /**
     * 复合例程体无法安全沿用控制台简单的分号选区规则。
     * Compound routine bodies cannot safely use the console's simple semicolon selection.
     */
    public static boolean requiresExplicitSelection(String input){
        boolean declaration=false;
        for(Token token:scan(input==null?"":input,NORMAL).tokens){
            if(token.kind==SYMBOL&&token.text.equals(";")){declaration=false;continue;}
            if(token.kind!=WORD)continue;
            String word=token.upper();
            if(word.equals("DELIMITER"))return true;
            if(word.equals("CREATE")){declaration=true;continue;}
            if(!declaration)continue;
            if(word.equals("PROCEDURE")||word.equals("FUNCTION")||word.equals("TRIGGER")||word.equals("EVENT"))return true;
            // 在其他 CREATE 对象类型处停止，位置在其名字或表达式之前。
            // Stop at other CREATE object types, before their names or expressions.
            if(word.equals("TABLE")||word.equals("VIEW")||word.equals("DATABASE")||word.equals("SCHEMA")
                    ||word.equals("INDEX")||word.equals("USER")||word.equals("ROLE")||word.equals("SERVER")
                    ||word.equals("TABLESPACE")||word.equals("SEQUENCE")||word.equals("PACKAGE"))declaration=false;
        }
        return false;
    }
    /**
     * 一条成功的 USE 语句可以更新控制台使用的显式数据库上下文。
     * A single successful USE statement can update the console's explicit database context.
     */
    public static String selectedSchema(String input){
        List<Token> tokens=significant(scan(input==null?"":input,NORMAL));
        if(tokens.size()==3&&tokens.get(2).kind==SYMBOL&&tokens.get(2).text.equals(";"))tokens.remove(2);
        if(tokens.size()!=2||tokens.get(0).kind!=WORD||!tokens.get(0).upper().equals("USE")
                ||!identifier(tokens.get(1))||!tokens.get(1).closed)return null;
        String value=name(tokens.get(1));return value.isEmpty()?null:value;
    }
    private static int[] trim(String text,int start,int end){while(start<end&&Character.isWhitespace(text.charAt(start)))start++;while(end>start&&Character.isWhitespace(text.charAt(end-1)))end--;return new int[]{start,end};}
    private static boolean identifier(Token token){return token.kind==WORD||token.kind==IDENTIFIER;}
    private static String name(Token token){return token.kind==IDENTIFIER?token.text.substring(1,token.closed?token.text.length()-1:token.text.length()).replace("``","`"):token.text;}
    private static final class Reference{final String table,alias;Reference(String table,String alias){this.table=table;this.alias=alias;}}
    private static List<Reference> references(List<Token> tokens){
        List<Reference> result=new ArrayList<Reference>();int depth=0;
        Map<Integer,String> commands=new HashMap<Integer,String>();Set<Integer> fromDepths=new HashSet<Integer>();
        for(int i=0;i<tokens.size();i++){
            Token token=tokens.get(i);String word=token.upper();
            if(token.kind==SYMBOL&&token.text.equals(";")){commands.clear();fromDepths.clear();depth=0;continue;}
            if(token.text.equals("(")){depth++;continue;}if(token.text.equals(")")){commands.remove(depth);fromDepths.remove(depth);depth=Math.max(0,depth-1);continue;}
            String command=commands.get(depth);boolean introducing=false;
            if(token.kind==WORD){
                if(word.equals("SELECT")){commands.put(depth,word);command=word;}
                else if(command==null&&(word.equals("INSERT")||word.equals("REPLACE")||word.equals("DELETE")||word.equals("UPDATE"))){
                    commands.put(depth,word);command=word;introducing=word.equals("UPDATE")||word.equals("INSERT")||word.equals("REPLACE");
                    if(word.equals("UPDATE"))fromDepths.add(depth);
                }
                if(word.equals("FROM")&&( "SELECT".equals(command)||"DELETE".equals(command))){introducing=true;fromDepths.add(depth);}
                else if((word.equals("JOIN")||word.equals("STRAIGHT_JOIN"))&&fromDepths.contains(depth))introducing=true;
                else if(word.equals("INTO")&&("INSERT".equals(command)||"REPLACE".equals(command)))introducing=true;
                if(word.equals("WHERE")||word.equals("GROUP")||word.equals("ORDER")||word.equals("HAVING")||word.equals("LIMIT")||word.equals("SET")||word.equals("VALUES")||word.equals("UNION"))fromDepths.remove(depth);
            }
            if(!introducing&&!(fromDepths.contains(depth)&&token.text.equals(",")))continue;
            int next=i+1;
            while(next<tokens.size()&&tokens.get(next).kind==WORD&&(tokens.get(next).upper().equals("LOW_PRIORITY")||tokens.get(next).upper().equals("HIGH_PRIORITY")||tokens.get(next).upper().equals("DELAYED")||tokens.get(next).upper().equals("IGNORE")))next++;
            if((word.equals("INSERT")||word.equals("REPLACE"))&&next<tokens.size()&&tokens.get(next).upper().equals("INTO"))continue;
            if(next>=tokens.size()||!identifier(tokens.get(next)))continue;
            StringBuilder table=new StringBuilder(name(tokens.get(next++)));
            while(next+1<tokens.size()&&tokens.get(next).text.equals(".")&&identifier(tokens.get(next+1))){table.append('.').append(name(tokens.get(next+1)));next+=2;}
            if(next<tokens.size()&&tokens.get(next).text.equals("(")&&!word.equals("INTO")&&!word.equals("INSERT")&&!word.equals("REPLACE"))continue;
            if(next<tokens.size()&&tokens.get(next).upper().equals("AS"))next++;
            String alias=next<tokens.size()&&identifier(tokens.get(next))&&!KEYWORDS.contains(tokens.get(next).upper())?name(tokens.get(next)):null;
            result.add(new Reference(table.toString(),alias));
        }
        return result;
    }
    public static List<String> referencedTables(String input){
        List<Token> tokens=significant(scan(input==null?"":input,NORMAL)),statement=new ArrayList<Token>();
        Set<String> names=new LinkedHashSet<String>();
        for(Token token:tokens){if(token.kind==SYMBOL&&token.text.equals(";")){physicalTables(statement,names);statement.clear();}else statement.add(token);}
        physicalTables(statement,names);
        return Collections.unmodifiableList(new ArrayList<String>(names));
    }
    private static void physicalTables(List<Token> tokens,Set<String> names){Set<String> ctes=cteNames(tokens);for(Reference reference:references(tokens))if(!ctes.contains(reference.table.toLowerCase(Locale.ROOT)))names.add(reference.table);}
    private static Set<String> cteNames(List<Token> tokens){
        Set<String> names=new HashSet<String>();int at=0;
        if(tokens.isEmpty()||!tokens.get(0).upper().equals("WITH"))return names;
        at++;if(at<tokens.size()&&tokens.get(at).upper().equals("RECURSIVE"))at++;
        while(at<tokens.size()&&identifier(tokens.get(at))){
            String name=name(tokens.get(at++));
            if(at<tokens.size()&&tokens.get(at).text.equals("(")){at=afterParentheses(tokens,at);}
            if(at>=tokens.size()||!tokens.get(at).upper().equals("AS"))break;
            at++;if(at>=tokens.size()||!tokens.get(at).text.equals("("))break;
            names.add(name.toLowerCase(Locale.ROOT));at=afterParentheses(tokens,at);
            if(at>=tokens.size()||!tokens.get(at).text.equals(","))break;at++;
        }
        return names;
    }
    private static int afterParentheses(List<Token> tokens,int at){int depth=0;for(;at<tokens.size();at++){if(tokens.get(at).text.equals("("))depth++;else if(tokens.get(at).text.equals(")")&&--depth==0)return at+1;}return at;}
    public static List<String> complete(String input,int cursor,Map<String,List<String>> metadata){
        String text=input==null?"":input;int position=Math.max(0,Math.min(text.length(),cursor));Scan scanned=scan(text,NORMAL);
        int begin=0,end=text.length();
        for(Token token:scanned.tokens)if(token.kind==SYMBOL&&token.text.equals(";")){
            if(token.start<position)begin=token.end;else{end=token.start;break;}
        }
        text=text.substring(begin,end);position-=begin;scanned=scan(text,NORMAL);
        // 编辑器替换不带引号的词前缀，绝不部分替换带引号的名称。
        // The editor replaces an unquoted word prefix. Never partially replace quoted names.
        for(Token token:scanned.tokens)if(position>token.start&&position<=token.end&&(token.kind==COMMENT||token.kind==STRING||token.kind==IDENTIFIER))return Collections.emptyList();
        int start=position;while(start>0&&identifierPart(text.charAt(start-1)))start--;
        String prefix=text.substring(start,position);int dot=start-1;String qualifier=null;
        if(dot>=0&&text.charAt(dot)=='.'){
            int beginning=dot;while(beginning>0&&(identifierPart(text.charAt(beginning-1))||text.charAt(beginning-1)=='.'||text.charAt(beginning-1)=='`'))beginning--;
            qualifier=text.substring(beginning,dot).replace("`","");
        }
        Map<String,List<String>> schema=metadata==null?Collections.<String,List<String>>emptyMap():metadata;
        List<Token> tokens=significant(scanned);Map<String,String> aliases=new LinkedHashMap<String,String>();
        for(Reference reference:references(tokens))if(reference.alias!=null)aliases.put(reference.alias.toLowerCase(Locale.ROOT),reference.table);
        LinkedHashSet<String> candidates=new LinkedHashSet<String>();
        if(qualifier!=null){
            String table=aliases.containsKey(qualifier.toLowerCase(Locale.ROOT))?aliases.get(qualifier.toLowerCase(Locale.ROOT)):qualifier;
            for(Map.Entry<String,List<String>> entry:schema.entrySet()){
                if(entry.getKey().equalsIgnoreCase(table)||simple(entry.getKey()).equalsIgnoreCase(table))add(candidates,entry.getValue());
                int last=entry.getKey().lastIndexOf('.');if(last>0&&entry.getKey().substring(0,last).equalsIgnoreCase(qualifier))candidates.add(sqlIdentifier(entry.getKey().substring(last+1)));
            }
        }else{
            String previous="";for(Token token:tokens)if(token.end<=start)previous=token.upper();
            boolean tables=previous.equals("FROM")||previous.equals("JOIN")||previous.equals("UPDATE")||previous.equals("INTO")||previous.equals("TABLE");
            if(!tables){candidates.addAll(KEYWORDS);candidates.addAll(Arrays.asList(FUNCTIONS));}
            Set<String> referenced=new LinkedHashSet<String>();for(Reference reference:references(tokens))referenced.add(reference.table.toLowerCase(Locale.ROOT));
            for(Map.Entry<String,List<String>> entry:schema.entrySet()){
                candidates.add(sqlIdentifier(simple(entry.getKey())));
                if(entry.getKey().contains(".")){StringBuilder qualified=new StringBuilder();for(String part:entry.getKey().split("\\.")){if(qualified.length()>0)qualified.append('.');qualified.append(sqlIdentifier(part));}candidates.add(qualified.toString());}
                if(!tables&&(referenced.isEmpty()||referenced.contains(entry.getKey().toLowerCase(Locale.ROOT))||referenced.contains(simple(entry.getKey()).toLowerCase(Locale.ROOT))))add(candidates,entry.getValue());
            }
        }
        List<String> result=new ArrayList<String>();Set<String> unique=new HashSet<String>();
        for(String candidate:candidates)if(candidate!=null&&candidate.replace("`","").toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))&&unique.add(candidate.toLowerCase(Locale.ROOT)))result.add(candidate);
        Collections.sort(result,new Comparator<String>(){public int compare(String one,String two){return one.compareToIgnoreCase(two);}});
        if(result.size()>MAX_COMPLETIONS)result=new ArrayList<String>(result.subList(0,MAX_COMPLETIONS));
        return Collections.unmodifiableList(result);
    }
    private static String simple(String name){int dot=name.lastIndexOf('.');return dot<0?name:name.substring(dot+1);}
    private static String sqlIdentifier(String value){boolean plain=!value.isEmpty()&&identifierStart(value.charAt(0));for(int i=1;i<value.length();i++)plain&=identifierPart(value.charAt(i));return plain&&!KEYWORDS.contains(value.toUpperCase(Locale.ROOT))?value:"`"+value.replace("`","``")+"`";}
    private static void add(Set<String> target,List<String> values){if(values!=null)for(String value:values)if(value!=null)target.add(sqlIdentifier(value));}
}
