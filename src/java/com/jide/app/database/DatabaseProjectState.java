package com.jide.app.database;

import java.io.File;
import java.io.IOException;

public final class DatabaseProjectState {
    private DatabaseProjectState() { }
    public static String identity(File root) {
        if (root == null) return "";
        try { return root.getCanonicalPath(); }
        catch (IOException failure) { return root.getAbsolutePath(); }
    }
    public static String key(File root, String section) {
        if (root == null) throw new IllegalArgumentException("数据库需要打开项目");
        return "database.project:" + identity(root) + ":" + section;
    }
    public static boolean same(File one, File two) {
        return one != null && two != null && identity(one).equals(identity(two));
    }
}
