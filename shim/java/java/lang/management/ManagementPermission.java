package java.lang.management;

/** Standard management permission names; BasicPermission provides implication semantics. */
public final class ManagementPermission extends java.security.BasicPermission {
    private static final long serialVersionUID = 1897496590799378737L;
    public ManagementPermission(String name) { this(name, null); }
    public ManagementPermission(String name, String actions) {
        super(name);
        if (!name.equals("control") && !name.equals("monitor"))
            throw new IllegalArgumentException("Invalid management permission: " + name);
        if (actions != null && actions.length() > 0)
            throw new IllegalArgumentException("Management permission actions must be empty");
    }
}
