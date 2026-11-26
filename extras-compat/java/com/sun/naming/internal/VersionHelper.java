package com.sun.naming.internal;

import java.io.*;
import java.net.*;
import java.util.*;
import javax.naming.*;

/** JNDI class/resources loading through ordinary class loaders, without the Java module runtime. */
public final class VersionHelper {
    private static final VersionHelper helper=new VersionHelper();
    static final String[] PROPS={Context.INITIAL_CONTEXT_FACTORY,Context.OBJECT_FACTORIES,Context.URL_PKG_PREFIXES,
        Context.STATE_FACTORIES,Context.PROVIDER_URL,Context.DNS_URL,"java.naming.factory.control"};
    public static final int INITIAL_CONTEXT_FACTORY=0,OBJECT_FACTORIES=1,URL_PKG_PREFIXES=2,STATE_FACTORIES=3,
        PROVIDER_URL=4,DNS_URL=5,CONTROL_FACTORIES=6;
    private VersionHelper() { }
    public static VersionHelper getVersionHelper(){return helper;}
    public Class<?> loadClass(String name)throws ClassNotFoundException{return loadClass(name,getContextClassLoader());}
    public Class<?> loadClassWithoutInit(String name)throws ClassNotFoundException{return loadClass(name,false,getContextClassLoader());}
    public Class<?> loadClass(String name,String codebase)throws ClassNotFoundException,MalformedURLException {
        if(!Boolean.parseBoolean(System.getProperty("com.sun.jndi.ldap.object.trustURLCodebase","false")))return null;
        StringTokenizer words=new StringTokenizer(codebase);List<URL> urls=new ArrayList<URL>();
        while(words.hasMoreTokens())urls.add(new URL(words.nextToken()));
        return loadClass(name,URLClassLoader.newInstance(urls.toArray(new URL[0]),getContextClassLoader()));
    }
    Class<?> loadClass(String name,boolean initialize,ClassLoader loader)throws ClassNotFoundException{return Class.forName(name,initialize,loader);}
    Class<?> loadClass(String name,ClassLoader loader)throws ClassNotFoundException{return loadClass(name,true,loader);}
    String getJndiProperty(int index){try{return System.getProperty(PROPS[index]);}catch(SecurityException denied){return null;}}
    String[] getJndiProperties(){String[] result=new String[PROPS.length];for(int i=0;i<result.length;i++)result[i]=getJndiProperty(i);return result;}
    InputStream getResourceAsStream(Class<?> type,String name){return type.getResourceAsStream(name);}
    InputStream getJavaHomeConfStream(String name){
        try {String home=System.getProperty("java.home");return home==null?null:new FileInputStream(new File(new File(home,"conf"),name));}
        catch(IOException|SecurityException missing){return null;}
    }
    NamingEnumeration<InputStream> getResources(ClassLoader loader,String name)throws IOException {
        Enumeration<URL> urls=loader==null?ClassLoader.getSystemResources(name):loader.getResources(name);
        return new NamingEnumeration<InputStream>() {
            InputStream next;
            public boolean hasMore(){
                if(next!=null)return true;
                while(urls.hasMoreElements())try{next=urls.nextElement().openStream();return true;}catch(IOException missing){ }
                return false;
            }
            public InputStream next(){if(!hasMore())throw new NoSuchElementException();InputStream result=next;next=null;return result;}
            public boolean hasMoreElements(){return hasMore();}
            public InputStream nextElement(){return next();}
            public void close()throws NamingException{if(next!=null)try{next.close();}catch(IOException error){NamingException exception=new NamingException(error.toString());exception.setRootCause(error);throw exception;}finally{next=null;}}
        };
    }
    ClassLoader getContextClassLoader(){ClassLoader loader=Thread.currentThread().getContextClassLoader();return loader==null?ClassLoader.getSystemClassLoader():loader;}
}
