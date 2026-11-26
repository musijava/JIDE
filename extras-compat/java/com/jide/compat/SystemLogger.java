package com.jide.compat;

import java.util.ResourceBundle;
import java.util.function.Supplier;

/** Private bridge for relocated OpenJDK JMX logging; never changes System or global logging settings. */
public interface SystemLogger {
    enum Level { ALL, TRACE, DEBUG, INFO, WARNING, ERROR, OFF }
    String getName();
    boolean isLoggable(Level level);
    void log(Level level, ResourceBundle bundle, String message, Throwable error);
    void log(Level level, ResourceBundle bundle, String message, Object... parameters);
    default void log(Level level, String message) { log(level, null, message, new Object[0]); }
    default void log(Level level, String message, Throwable error) { log(level, null, message, error); }
    default void log(Level level, String message, Object... parameters) { log(level, null, message, parameters); }
    default void log(Level level, Supplier<String> message) { if (isLoggable(level)) log(level, message.get()); }
}
