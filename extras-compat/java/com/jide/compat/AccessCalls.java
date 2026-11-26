package com.jide.compat;

import java.security.*;
import java.util.Objects;

/** ART has no JVM permission-intersection hook; reject a SecurityManager rather than weakening checks. */
public final class AccessCalls {
    private AccessCalls() { }
    public static <T> T doPrivileged(PrivilegedAction<T> action,AccessControlContext context,Permission... permissions){
        Objects.requireNonNull(action);Objects.requireNonNull(permissions);for(Permission permission:permissions)Objects.requireNonNull(permission);
        if(System.getSecurityManager()!=null)throw new UnsupportedOperationException("limited JVM privilege contexts are unavailable");
        return action.run();
    }
}
