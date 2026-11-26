package com.jide.compat;

import java.io.*;
import java.lang.annotation.Annotation;
import java.lang.reflect.*;
import java.security.*;

/** The few portable operations requested by relocated JMX/JNDI; does not emulate VM internals. */
public final class SharedSecrets {
    private SharedSecrets() { }
    public interface JavaBeansAccess {
        Method getReadMethod(Class<?> type, String property) throws Exception;
        String[] getConstructorPropertiesValue(Constructor<?> constructor);
    }
    public interface JavaLangAccess { Thread newThreadWithAcc(Runnable runnable, AccessControlContext context); }
    public interface JavaObjectInputStreamAccess { void checkArray(ObjectInputStream input,Class<?> type,int length) throws InvalidObjectException; }
    public interface JavaSecurityAccess {
        <T> T doIntersectionPrivilege(PrivilegedAction<T> action,AccessControlContext first,AccessControlContext second);
    }
    public static JavaBeansAccess getJavaBeansAccess() {
        return new JavaBeansAccess() {
            public Method getReadMethod(Class<?> type,String property) throws Exception {
                if(property.isEmpty()) return null;
                String suffix=Character.toUpperCase(property.charAt(0))+property.substring(1);
                try {Method method=type.getMethod("is"+suffix);if(method.getReturnType()==boolean.class)return method;}catch(NoSuchMethodException ignored) { }
                try {Method method=type.getMethod("get"+suffix);return method.getReturnType()==void.class?null:method;}catch(NoSuchMethodException ignored) {return null;}
            }
            public String[] getConstructorPropertiesValue(Constructor<?> constructor) {
                for(Annotation annotation:constructor.getAnnotations()) {
                    if(annotation.annotationType().getName().equals("java.beans.ConstructorProperties")) {
                        try {return ((String[])annotation.annotationType().getMethod("value").invoke(annotation)).clone();}
                        catch(ReflectiveOperationException error) {throw new IllegalArgumentException("invalid ConstructorProperties",error);}
                    }
                }
                return null;
            }
        };
    }
    public static JavaLangAccess getJavaLangAccess() {
        return (runnable,context) -> new Thread(() -> AccessController.doPrivileged((PrivilegedAction<Void>)() -> {runnable.run();return null;},context));
    }
    public static JavaObjectInputStreamAccess getJavaObjectInputStreamAccess() {
        return (input,type,length) -> {
            if(length<0 || type==null || !type.isArray())throw new InvalidObjectException("invalid deserialized array");
            // Keep allocation validation even on ART without the OpenJDK deserialization filter hook.
            if((long)length > Runtime.getRuntime().maxMemory()/4)throw new InvalidObjectException("deserialized array exceeds available heap");
        };
    }
    public static JavaSecurityAccess getJavaSecurityAccess() {
        return new JavaSecurityAccess() {
            public <T> T doIntersectionPrivilege(PrivilegedAction<T> action,AccessControlContext first,AccessControlContext second) {
                if(System.getSecurityManager()!=null)throw new UnsupportedOperationException("VM security-context intersection is unavailable");
                return action.run();
            }
        };
    }
}
