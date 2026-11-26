package com.jide.app.lang.completion;

import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.env.IBinaryField;
import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;

import java.util.ArrayList;
import java.util.List;
import com.jide.app.lang.JType;

public final class ClassSignatures {

    public static final class MethodInfo {
        public final String name;
        public final String descriptor; // 无泛型签名时的描述符。 / Descriptor without a generic signature.
        public final String signature;  // 泛型签名（可空）。 / Generic signature (may be null).
        public final int modifiers;
        public final boolean constructor;
        MethodInfo(String name, String descriptor, String signature, int modifiers,
                boolean constructor) {
            this.name = name;
            this.descriptor = descriptor;
            this.signature = signature;
            this.modifiers = modifiers;
            this.constructor = constructor;
        }

        /**
         * 形参类型：优先泛型签名，退化用描述符。
         * Parameter types: the generic signature when present, the descriptor otherwise.
         */
        public JType[] parameterTypes() {
            if (signature != null) {
                SignatureParser.MethodSignature ms = SignatureParser.parseMethodSignature(signature);
                if (ms != null) return ms.parameters;
            }
            return SignatureParser.parseDescriptorParameters(descriptor);
        }

        public JType returnType() {
            if (signature != null) {
                SignatureParser.MethodSignature ms = SignatureParser.parseMethodSignature(signature);
                if (ms != null) return ms.returnType;
            }
            return SignatureParser.parseDescriptorReturn(descriptor);
        }

        /**
         * 方法自身的类型参数名（泛型方法）。
         * Type parameter names of the method itself (a generic method).
         */
        public String[] typeParams() {
            if (signature == null) return null;
            SignatureParser.MethodSignature ms = SignatureParser.parseMethodSignature(signature);
            return ms != null ? ms.typeParams : null;
        }
    }

    public static final class FieldInfo {
        public final String name;
        public final String descriptor;
        public final String signature;
        public final int modifiers;
        FieldInfo(String name, String descriptor, String signature, int modifiers) {
            this.name = name;
            this.descriptor = descriptor;
            this.signature = signature;
            this.modifiers = modifiers;
        }

        public JType type() {
            if (signature != null) {
                int[] pos = new int[1];
                JType t = SignatureParser.parseType(signature, pos);
                if (t != null) return t;
            }
            int[] pos = new int[1];
            return SignatureParser.parseType(descriptor, pos);
        }
    }

    public static final class ClassInfo {
        // 点分全限定名（嵌套类含 '$'）。
        // Dot-separated fully qualified name (nested classes contain '$').
        public final String name;
        public final String superName;    // 点分，可空。 / Dot-separated, may be null.
        public final String[] interfaces; // 点分。 / Dot-separated.
        public final String signature;    // 类泛型签名（可空）。 / Class generic signature (may be null).
        public final int modifiers;
        public final MethodInfo[] methods;
        /**
         * 二进制嵌套元数据；合法顶层名字里的 '$' 并不表示嵌套。
         * Binary nesting metadata; a '$' in a legal top-level name does not imply nesting.
         */
        public final boolean nested;
        /**
         * 构造器（`<init>`，名字归一成空串、由调用方接管显示）：参数提示要用，成员补全不用。
         * Constructors (named `<init>`, with the name normalized to an empty string for the caller to
         * display): used by parameter hints, not by member completion.
         */
        public final MethodInfo[] constructors;
        public final FieldInfo[] fields;
        private String[] typeParams;
        private JType[] typeBounds;
        private SignatureParser.ClassSignature classSig;
        private boolean parsed;

        ClassInfo(String name, String superName, String[] interfaces, String signature,
                int modifiers, MethodInfo[] methods, FieldInfo[] fields) {
            this(name, superName, interfaces, signature, modifiers, methods, fields, null);
        }

        ClassInfo(String name, String superName, String[] interfaces, String signature,
                int modifiers, MethodInfo[] methods, FieldInfo[] fields,
                MethodInfo[] constructors) {
            this(name, superName, interfaces, signature, modifiers, methods, fields, constructors, false);
        }

        ClassInfo(String name, String superName, String[] interfaces, String signature,
                int modifiers, MethodInfo[] methods, FieldInfo[] fields,
                MethodInfo[] constructors, boolean nested) {
            this.name = name;
            this.superName = superName;
            this.interfaces = interfaces;
            this.signature = signature;
            this.modifiers = modifiers;
            this.methods = methods;
            this.fields = fields;
            this.constructors = constructors;
            this.nested = nested;
        }

        /**
         * 类的类型参数名（无泛型签名时为 null）。
         * Type parameter names of the class (null when there is no generic signature).
         */
        public String[] typeParams() {
            ensureParsed();
            return typeParams;
        }

        /**
         * 类的类型参数上界（与 typeParams 对应）。
         * Type parameter upper bounds of the class (indexed like typeParams).
         */
        public JType[] typeBounds() {
            ensureParsed();
            return typeBounds;
        }

        /**
         * 类签名（解析一次后缓存）：成员查找每次补全都用，不能重复解析。
         * Class signature, parsed once and cached: every member lookup during completion uses it, so it
         * must not be parsed repeatedly.
         */
        public SignatureParser.ClassSignature classSignature() {
            ensureParsed();
            return classSig;
        }

        private void ensureParsed() {
            if (parsed) return;
            parsed = true;
            classSig = SignatureParser.parseClassSignature(signature);
            if (classSig != null) {
                typeParams = classSig.typeParams;
                typeBounds = classSig.bounds;
            }
        }

        public List<MethodInfo> methodsNamed(String n) {
            List<MethodInfo> out = new ArrayList<MethodInfo>();
            if (methods == null) return out;
            for (MethodInfo m : methods) {
                if (m != null && n.equals(m.name)) out.add(m);
            }
            return out;
        }

        public FieldInfo fieldNamed(String n) {
            if (fields == null) return null;
            for (FieldInfo f : fields) {
                if (f != null && n.equals(f.name)) return f;
            }
            return null;
        }
    }

    private ClassSignatures() { }

    /**
     * 从类文件读签名；失败返回 null。
     * Read the signature from a class file; returns null on failure.
     */
    public static ClassInfo read(ClassFileReader r) {
        if (r == null) return null;
        try {
            String name = dotted(r.getName());
            String sup = (r.getSuperclassName() != null) ? dotted(r.getSuperclassName()) : null;
            char[][] itfs = r.getInterfaceNames();
            String[] interfaces = new String[itfs == null ? 0 : itfs.length];
            for (int i = 0; i < interfaces.length; i++) interfaces[i] = dotted(itfs[i]);
            String sig = (r.getGenericSignature() != null) ? new String(r.getGenericSignature()) : null;
            MethodInfo[] ms = null;
            MethodInfo[] ctors = null;
            IBinaryMethod[] bms = r.getMethods();
            if (bms != null) {
                List<MethodInfo> list = new ArrayList<MethodInfo>(bms.length);
                List<MethodInfo> ctorList = new ArrayList<MethodInfo>(4);
                for (IBinaryMethod bm : bms) {
                    if (bm == null) continue;
                    String sel = (bm.getSelector() != null) ? new String(bm.getSelector()) : "";
                    // `<init>` 是构造器：成员补全不用它，但参数提示（`new Foo(`）要用，故单列一份；
                    // `<clinit>` 是静态初始化块，谁都不用。
                    // `<init>` is a constructor that member completion does not use but parameter
                    // hints (`new Foo(`) do, so it gets its own list; `<clinit>` is a static initializer
                    // nobody uses.
                    MethodInfo mi = new MethodInfo(sel,
                            (bm.getMethodDescriptor() != null) ? new String(bm.getMethodDescriptor()) : "",
                            (bm.getGenericSignature() != null) ? new String(bm.getGenericSignature()) : null,
                            bm.getModifiers(), bm.isConstructor());
                    if (sel.equals("<init>")) { ctorList.add(mi); continue; }
                    if (sel.startsWith("<")) continue;
                    list.add(mi);
                }
                ms = list.toArray(new MethodInfo[0]);
                ctors = ctorList.toArray(new MethodInfo[0]);
            }
            FieldInfo[] fs = null;
            IBinaryField[] bfs = r.getFields();
            if (bfs != null) {
                List<FieldInfo> list = new ArrayList<FieldInfo>(bfs.length);
                for (IBinaryField bf : bfs) {
                    if (bf == null || bf.getName() == null) continue;
                    list.add(new FieldInfo(new String(bf.getName()),
                            (bf.getTypeName() != null) ? new String(bf.getTypeName()) : "",
                            (bf.getGenericSignature() != null) ? new String(bf.getGenericSignature()) : null,
                            bf.getModifiers()));
                }
                fs = list.toArray(new FieldInfo[0]);
            }
            return new ClassInfo(name, sup, interfaces, sig, r.getModifiers(), ms, fs, ctors,
                    r.isNestedType());
        } catch (Throwable t) {
            return null;
        }
    }

    private static String dotted(char[] binaryName) {
        return (binaryName == null) ? null : new String(binaryName).replace('/', '.');
    }
}
