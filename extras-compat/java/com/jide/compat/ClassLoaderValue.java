package com.jide.compat;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.function.BiFunction;

/** Per loader factory cache without a VM hook or a strong loader/value retention cycle. */
public final class ClassLoaderValue<V> {
    private final Map<ClassLoader,Map<Object,WeakReference<V>>> values = new WeakHashMap<ClassLoader,Map<Object,WeakReference<V>>>();
    public Sub<V> sub(Object key) { return new Sub<V>(this, key); }
    public static final class Sub<V> {
        private final ClassLoaderValue<V> owner;
        private final Object key;
        Sub(ClassLoaderValue<V> owner,Object key) { this.owner=owner; this.key=key; }
        public Object key() { return key; }
        public V computeIfAbsent(ClassLoader loader, BiFunction<? super ClassLoader,? super Sub<V>,? extends V> factory) {
            synchronized(owner.values) {
                Map<Object,WeakReference<V>> cache=owner.values.get(loader);
                if(cache==null) {cache=new HashMap<Object,WeakReference<V>>();owner.values.put(loader,cache);}
                WeakReference<V> ref=cache.get(key);V value=ref==null?null:ref.get();
                if(value==null) {value=Objects.requireNonNull(factory.apply(loader,this));cache.put(key,new WeakReference<V>(value));}
                return value;
            }
        }
    }
}
