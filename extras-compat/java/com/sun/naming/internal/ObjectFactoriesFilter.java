package com.sun.naming.internal;

import java.security.Security;
import java.util.*;

/** Class allow/deny patterns used for JNDI object factories; does not deserialize arbitrary objects. */
public final class ObjectFactoriesFilter {
    private static final Rules GLOBAL=new Rules("jdk.jndi.object.factoriesFilter","*");
    private static final Rules LDAP=new Rules("jdk.jndi.ldap.object.factoriesFilter","java.naming/com.sun.jndi.ldap.**;!*");
    private static final Rules RMI=new Rules("jdk.jndi.rmi.object.factoriesFilter","jdk.naming.rmi/com.sun.jndi.rmi.**;!*");
    private ObjectFactoriesFilter() { }
    public static boolean checkGlobalFilter(Class<?> type){return GLOBAL.check(type)==1;}
    public static boolean checkLdapFilter(Class<?> type){return allowed(type,LDAP);}
    public static boolean checkRmiFilter(Class<?> type){return allowed(type,RMI);}
    private static boolean allowed(Class<?> type,Rules specialized){
        int global=GLOBAL.check(type),local=specialized.check(type);
        return global==1?local!=-1:global==0&&local==1;
    }
    static final class Rules {
        final List<String> patterns=new ArrayList<String>();
        final IllegalArgumentException error;
        boolean rejectDepth;
        Rules(String property,String fallback){
            String text=System.getProperty(property);if(text==null)text=Security.getProperty(property);if(text==null)text=fallback;
            IllegalArgumentException invalid=null;
            for(String token:text.split(";",-1)){
                if(token.isEmpty())continue;
                if(token.indexOf('=')>=0) {
                    String[] key=token.split("=",-1);
                    if(key.length!=2||!(key[0].equals("maxdepth")||key[0].equals("maxrefs")||key[0].equals("maxbytes")||key[0].equals("maxarray"))) {invalid=new IllegalArgumentException("invalid object factory filter: "+token);break;}
                    try{long limit=Long.parseLong(key[1]);if(limit<0)throw new NumberFormatException();if(key[0].equals("maxdepth")&&limit<1)rejectDepth=true;}catch(NumberFormatException e){invalid=new IllegalArgumentException("invalid filter limit: "+token);break;}
                    continue;
                }
                if(token.trim().length()!=token.length()||token.equals("!")){invalid=new IllegalArgumentException("invalid object factory filter: "+token);break;}
                patterns.add(token);
            }
            error=invalid;
        }
        int check(Class<?> type){
            Objects.requireNonNull(type);if(error!=null)throw error;if(rejectDepth)return -1;
            String name=type.getName();
            for(String pattern:patterns){
                boolean reject=pattern.startsWith("!");String rule=reject?pattern.substring(1):pattern;
                int slash=rule.indexOf('/');
                if(slash>=0){String module=rule.substring(0,slash);rule=rule.substring(slash+1);if(!module.equals(module(type)))continue;}
                if(matches(rule,name))return reject?-1:1;
            }
            return 0; // UNDECIDED: global-only checks deny; provider checks can combine both rules.
        }
        String module(Class<?> type){String name=type.getName();if(name.startsWith("com.sun.jndi.rmi."))return "jdk.naming.rmi";if(name.startsWith("javax.naming.")||name.startsWith("com.sun.jndi.")||name.startsWith("com.sun.naming."))return "java.naming";return "";}
        boolean matches(String rule,String name){
            if(rule.equals("*"))return true;
            if(rule.endsWith(".**"))return name.startsWith(rule.substring(0,rule.length()-2));
            if(rule.endsWith(".*")){String prefix=rule.substring(0,rule.length()-1);return name.startsWith(prefix)&&name.indexOf('.',prefix.length())<0;}
            if(rule.endsWith("*"))return name.startsWith(rule.substring(0,rule.length()-1));
            return rule.equals(name);
        }
    }
}
