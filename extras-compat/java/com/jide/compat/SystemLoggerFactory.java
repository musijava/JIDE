package com.jide.compat;

import java.util.Objects;
import java.util.ResourceBundle;
import java.util.logging.Logger;
import java.util.logging.LogRecord;

public final class SystemLoggerFactory {
    private SystemLoggerFactory() { }
    public static SystemLogger getLogger(String name) {
        final Logger logger = Logger.getLogger(Objects.requireNonNull(name));
        return new SystemLogger() {
            public String getName() { return logger.getName(); }
            public boolean isLoggable(Level level) { return logger.isLoggable(convert(level)); }
            public void log(Level level, ResourceBundle bundle, String message, Throwable error) {
                LogRecord record = new LogRecord(convert(level), message);
                record.setLoggerName(getName()); record.setResourceBundle(bundle); record.setThrown(error); logger.log(record);
            }
            public void log(Level level, ResourceBundle bundle, String message, Object... parameters) {
                LogRecord record = new LogRecord(convert(level), message);
                record.setLoggerName(getName()); record.setResourceBundle(bundle); record.setParameters(parameters); logger.log(record);
            }
        };
    }
    private static java.util.logging.Level convert(SystemLogger.Level level) {
        switch(Objects.requireNonNull(level)) {
            case ALL: return java.util.logging.Level.ALL;
            case TRACE: return java.util.logging.Level.FINER;
            case DEBUG: return java.util.logging.Level.FINE;
            case INFO: return java.util.logging.Level.INFO;
            case WARNING: return java.util.logging.Level.WARNING;
            case ERROR: return java.util.logging.Level.SEVERE;
            default: return java.util.logging.Level.OFF;
        }
    }
}
