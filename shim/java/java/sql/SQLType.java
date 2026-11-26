package java.sql;

/** JDBC 4.2 type metadata for Android runtimes without this interface. */
public interface SQLType {
    String getName();
    String getVendor();
    Integer getVendorTypeNumber();
}
