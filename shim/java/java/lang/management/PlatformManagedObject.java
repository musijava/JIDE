package java.lang.management;

/** The standard platform MXBean identity contract. */
public interface PlatformManagedObject {
    javax.management.ObjectName getObjectName();
}
