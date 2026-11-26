package com.jide.compat;

import java.lang.reflect.*;
import java.util.*;
import java.util.stream.*;

/** Call-site bridges for newer APIs absent from Android API33. */
public final class RuntimeCalls {
    private RuntimeCalls() { }
    public static boolean isRecord(Class<?> type) {
        try{return (Boolean)Class.class.getMethod("isRecord").invoke(type);}
        catch(NoSuchMethodException missing){return false;}
        catch(ReflectiveOperationException error){throw new IllegalArgumentException(error);}
    }
    public static RecordComponent[] getRecordComponents(Class<?> type) {
        try {
            Object[] components=(Object[])Class.class.getMethod("getRecordComponents").invoke(type);
            if(components==null)return null;
            RecordComponent[] result=new RecordComponent[components.length];
            for(int i=0;i<result.length;i++)result[i]=new RecordComponent(components[i]);
            return result;
        } catch(NoSuchMethodException missing){return null;}
        catch(ReflectiveOperationException error){throw new IllegalArgumentException(error);}
    }
    public static final class RecordComponent {
        final Object component;
        RecordComponent(Object component){this.component=component;}
        Object invoke(String name) {
            try{return component.getClass().getMethod(name).invoke(component);}
            catch(ReflectiveOperationException error){throw new IllegalArgumentException(error);}
        }
        public String getName(){return (String)invoke("getName");}
        public Class<?> getType(){return (Class<?>)invoke("getType");}
        public Type getGenericType(){return (Type)invoke("getGenericType");}
    }
}
