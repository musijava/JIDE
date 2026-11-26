package com.jide.compat;

import java.io.*;
import java.net.URL;
import java.util.*;
import java.util.stream.*;

/** Classpath service providers with lazy discovery/instantiation, for imported JNDI/JMX only. */
public final class ServiceLoaderCompat<S> implements Iterable<S> {
    public interface Provider<S> { Class<? extends S> type(); S get(); }
    final Class<S> service;
    final ClassLoader loader;
    final Map<Class<?>,S> instances=new LinkedHashMap<Class<?>,S>();
    private ServiceLoaderCompat(Class<S> service,ClassLoader loader){this.service=Objects.requireNonNull(service);this.loader=loader;}
    public static <S> ServiceLoaderCompat<S> load(Class<S> service){return load(service,Thread.currentThread().getContextClassLoader());}
    public static <S> ServiceLoaderCompat<S> load(Class<S> service,ClassLoader loader){return new ServiceLoaderCompat<S>(service,loader);}
    public static <S> ServiceLoaderCompat<S> loadInstalled(Class<S> service){
        ClassLoader loader=ClassLoader.getSystemClassLoader();while(loader!=null&&loader.getParent()!=null)loader=loader.getParent();return load(service,loader);
    }
    public Stream<Provider<S>> stream(){return StreamSupport.stream(Spliterators.spliteratorUnknownSize(providerIterator(),Spliterator.ORDERED|Spliterator.NONNULL),false);}
    public Iterator<S> iterator(){
        Iterator<Provider<S>> providers=providerIterator();
        return new Iterator<S>(){public boolean hasNext(){return providers.hasNext();}public S next(){return providers.next().get();}};
    }
    public void reload(){synchronized(instances){instances.clear();}}
    private Iterator<Provider<S>> providerIterator(){
        final Enumeration<URL> resources;
        try{String name="META-INF/services/"+service.getName();resources=loader==null?ClassLoader.getSystemResources(name):loader.getResources(name);}
        catch(IOException error){throw failure("provider configuration lookup failed",error);}
        return new Iterator<Provider<S>>(){
            final LinkedHashSet<String> names=new LinkedHashSet<String>();
            final ArrayDeque<String> pending=new ArrayDeque<String>();
            public boolean hasNext(){
                while(pending.isEmpty()&&resources.hasMoreElements())read(resources.nextElement());
                return !pending.isEmpty();
            }
            void read(URL url){
                try(BufferedReader reader=new BufferedReader(new InputStreamReader(url.openStream(),"UTF-8"))){
                    String line;int number=0;
                    while((line=reader.readLine())!=null){
                        number++;int comment=line.indexOf('#');if(comment>=0)line=line.substring(0,comment);line=line.trim();if(line.isEmpty())continue;
                        if(!validName(line))throw failure("illegal provider name in "+url+":"+number,null);
                        if(names.add(line))pending.add(line);
                    }
                }catch(IOException error){throw failure("cannot read provider configuration "+url,error);}
            }
            public Provider<S> next(){
                if(!hasNext())throw new NoSuchElementException();String name=pending.remove();final Class<? extends S> type;
                try {Class<?> candidate=Class.forName(name,false,loader);if(!service.isAssignableFrom(candidate))throw failure(name+" is not a "+service.getName(),null);type=candidate.asSubclass(service);}
                catch(ClassNotFoundException error){throw failure("provider not found: "+name,error);}
                return new Provider<S>(){
                    public Class<? extends S> type(){return type;}
                    public S get(){
                        synchronized(instances){
                            S value=instances.get(type);if(value!=null)return value;
                            try{value=type.getConstructor().newInstance();instances.put(type,value);return value;}
                            catch(ReflectiveOperationException error){throw failure("provider cannot be constructed: "+type.getName(),error);}
                        }
                    }
                };
            }
        };
    }
    private boolean validName(String name){
        if(!Character.isJavaIdentifierStart(name.charAt(0)))return false;
        for(int i=1;i<name.length();i++){char c=name.charAt(i);if(c!='.'&&!Character.isJavaIdentifierPart(c))return false;}
        return true;
    }
    private ServiceConfigurationError failure(String message,Throwable error){return new ServiceConfigurationError(service.getName()+": "+message,error);}
}
