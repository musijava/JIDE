package com.jide.app.toolchain;

import java.io.*;

public final class HikariJdbcCompat {
    private HikariJdbcCompat() { }
    public static byte[] adapt(String name, byte[] bytes) throws IOException {
        if (!"com/zaxxer/hikari/pool/PoolBase.class".equals(name)) return bytes;
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(bytes.length);
        DataOutputStream out = new DataOutputStream(buffer);
        int magic = in.readInt();
        if (magic != 0xcafebabe) throw new IOException("Invalid Hikari class header");
        out.writeInt(magic); out.writeShort(in.readUnsignedShort()); out.writeShort(in.readUnsignedShort());
        int count = in.readUnsignedShort(); out.writeShort(count);
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte(); out.writeByte(tag);
            int length;
            switch (tag) {
                case 1:
                    String value = in.readUTF();
                    // AbstractMethodError 与 NoSuchMethodError 共用这个方法解析的父类。
                    // AbstractMethodError and NoSuchMethodError share this method-resolution parent.
                    if ("java/lang/AbstractMethodError".equals(value)) value = "java/lang/IncompatibleClassChangeError";
                    out.writeUTF(value); continue;
                case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18: length = 4; break;
                case 5: case 6: length = 8; i++; break;
                case 7: case 8: case 16: case 19: case 20: length = 2; break;
                case 15: length = 3; break;
                default: throw new IOException("Unknown class constant: " + tag);
            }
            for (int j = 0; j < length; j++) out.writeByte(in.readUnsignedByte());
        }
        byte[] rest = new byte[16384]; int n;
        while ((n = in.read(rest)) != -1) out.write(rest, 0, n);
        return buffer.toByteArray();
    }
}
