package com.jide.app.toolchain;

import java.io.*;
import java.util.HashSet;
import java.util.Set;

public final class CodeSourceCalls {
    private CodeSourceCalls() { }
    public static byte[] adapt(byte[] input) throws IOException {
        byte[] domain = adaptCall(input, "java/lang/Class", "getProtectionDomain",
                "()Ljava/security/ProtectionDomain;", "(Ljava/lang/Class;)Ljava/security/ProtectionDomain;");
        return adaptCall(domain, "java/security/ProtectionDomain", "getCodeSource",
                "()Ljava/security/CodeSource;", "(Ljava/security/ProtectionDomain;)Ljava/security/CodeSource;");
    }
    private static byte[] adaptCall(byte[] input, String owner, String method, String descriptor, String bridgeDescriptor) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(input));
        if (in.readInt() != 0xcafebabe) throw new IOException("Invalid class");
        in.readInt(); int count = in.readUnsignedShort();
        String[] utf = new String[count]; int[] a = new int[count], b = new int[count], tags = new int[count];
        for (int i=1;i<count;i++) {
            int tag=tags[i]=in.readUnsignedByte();
            switch(tag) {
                case 1: utf[i]=in.readUTF(); break;
                case 7: case 8: case 16: case 19: case 20: a[i]=in.readUnsignedShort(); break;
                case 9: case 10: case 11: case 12: case 17: case 18: a[i]=in.readUnsignedShort(); b[i]=in.readUnsignedShort(); break;
                case 3: case 4: in.readInt(); break;
                case 5: case 6: in.readLong(); i++; break;
                case 15: in.readUnsignedByte(); in.readUnsignedShort(); break;
                default: throw new IOException("Unknown constant " + tag);
            }
        }
        int end=input.length-in.available();
        Set<Integer> refs=new HashSet<Integer>();
        for(int i=1;i<count;i++) if(tags[i]==10 && owner.equals(utf[a[a[i]]])
                && method.equals(utf[a[b[i]]])
                && descriptor.equals(utf[b[b[i]]])) refs.add(i);
        if(refs.isEmpty()) return input;
        if(count+6>65535)throw new IOException("Class constant pool full");
        byte[] body=input.clone();
        Cursor c=new Cursor(body,end);
        c.skip(6);int interfaces=c.u2();c.skip(2*interfaces);
        int fields=c.u2(); for(int i=0;i<fields;i++) member(c,utf,refs,count+5,false);
        int methods=c.u2();for(int i=0;i<methods;i++) member(c,utf,refs,count+5,true);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream(input.length+128);
        DataOutputStream out=new DataOutputStream(bytes);
        out.write(input,0,8);out.writeShort(count+6);out.write(input,10,end-10);
        out.writeByte(1);out.writeUTF("com/jide/app/toolchain/RuntimeCodeSource");
        out.writeByte(7);out.writeShort(count);
        out.writeByte(1);out.writeUTF(method);
        out.writeByte(1);out.writeUTF(bridgeDescriptor);
        out.writeByte(12);out.writeShort(count+2);out.writeShort(count+3);
        out.writeByte(10);out.writeShort(count+1);out.writeShort(count+4);
        out.write(body,end,body.length-end);
        return bytes.toByteArray();
    }
    private static void member(Cursor c,String[] utf,Set<Integer> refs,int bridge,boolean method) throws IOException {
        c.skip(6);int n=c.u2();
        for(int i=0;i<n;i++) {
            int name=c.u2(),len=c.u4(),start=c.p;
            if(method && "Code".equals(utf[name])) {
                c.skip(4);int size=c.u4();rewrite(c.data,c.p,size,refs,bridge);
            }
            c.p=start;c.skip(len);
        }
    }
    private static void rewrite(byte[] data,int start,int size,Set<Integer> refs,int bridge) throws IOException {
        int end=start+size;
        for(int p=start;p<end;) {
            int op=data[p]&255,len=1;
            if(op==182 && refs.contains(((data[p+1]&255)<<8)|(data[p+2]&255))) {
                data[p]=(byte)184;data[p+1]=(byte)(bridge>>8);data[p+2]=(byte)bridge;
            }
            if(op==170 || op==171) {
                int q=p+1;while((q-start)%4!=0)q++;
                if(op==170) {int low=u4(data,q+4),high=u4(data,q+8);len=q-p+12+4*(high-low+1);}
                else len=q-p+8+8*u4(data,q+4);
            } else if(op==196)len=(data[p+1]&255)==132?6:4;
            else if(op==185 || op==186 || op==200 || op==201)len=5;
            else if(op==197)len=4;
            else if(op==17 || op==19 || op==20 || op==132 || (op>=153 && op<=168)
                    || (op>=178 && op<=184) || op==187 || op==189 || op==192 || op==193 || op==198 || op==199)len=3;
            else if(op==16 || op==18 || (op>=21 && op<=25) || (op>=54 && op<=58) || op==169 || op==188)len=2;
            if(len<=0 || p+len>end)throw new IOException("Invalid bytecode");p+=len;
        }
    }
    private static int u4(byte[] d,int p) {return ((d[p]&255)<<24)|((d[p+1]&255)<<16)|((d[p+2]&255)<<8)|(d[p+3]&255);}
    private static final class Cursor {
        final byte[] data;int p;Cursor(byte[] data,int p){this.data=data;this.p=p;}
        int u2() throws IOException {check(2);int v=((data[p]&255)<<8)|(data[p+1]&255);p+=2;return v;}
        int u4() throws IOException {check(4);int v=CodeSourceCalls.u4(data,p);p+=4;return v;}
        void skip(int n) throws IOException {check(n);p+=n;}
        void check(int n)throws IOException{if(n<0 || p>data.length-n)throw new IOException("Truncated class");}
    }
}
