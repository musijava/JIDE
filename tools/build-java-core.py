# !/usr/bin/env python3
"""造设备端编译用的 java-core.jar(android.jar 的 java.*/javax.* + JDK 21 的类定义)。

为什么要这个脚本(而不是直接 unzip android.jar 的 java/*):
    android.jar(API 33)的 java.* 停在 OpenJDK 11 一代, 缺 Java 15+ 的成员
    (`StringBuilder.isEmpty()`、`String.isBlank()`、`Stream.toList()` …), 于是工程里
    这些**合法的新写法**在编辑器/编译里全变成"undefined method"(负责人真机实测 71 条错)。

规则(单一来源, 可复核):
    1. **编译期给全 Java SE 的 `java.**` 与 `javax.**`**(负责人口径: "把 java. 的所有东西都放到编译器,
       让代码不报错") —— 类定义全部取 **JDK 21**, 于是新成员齐全, 也不再需要"Android 有没有这个包"的过滤;
       `jdk.internal.*` / `sun.*` 是**实现细节**(用户代码不会 import), 不放进来;
    2. JDK 里没有、android.jar 里有的类, 原样保留(AOSP 自己的补充);
    3. 打包必须保留 `java/` 前缀(类路径索引按 `java.lang.String` 查找)。

⚠ **编译通过 ≠ 能跑**: Android 运行时只提供 Java SE 的一个**子集**(实测: 没有 `java.net.http`,
也没有 awt/swing)。所以这份 jar 让"代码不报错、能打包"成立; 真要在手机上跑, 用到的类必须在运行时
确实存在。构建时脚本会报告"被引用但不在 jar 里"的类型, 便于发现缺口。

用法: tools/build-java-core.py <android.jar> <JDK 目录|自动探测> <输出 jar>
只探测 JDK: tools/build-java-core.py --find-jdk <JDK 目录|auto>
"""
import os, re, sys, glob, zipfile

def put(out, name, data):
    """写 zip 条目时**固定时间戳**(1980-01-01, zip 纪元): 内容一样则整包 md5 一样。

    为什么要这么做: 产物按**内容指纹**(md5 前 12 位)命名/缓存(设备侧 ToolchainJars 据此决定是否
    重新解包), 指纹随构建时间乱跳的话, 内容没变也会被判成"变了一个版本"。
    """
    zi = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
    zi.compress_type = zipfile.ZIP_STORED
    zi.external_attr = 0o644 << 16
    out.writestr(zi, data)


def fail(msg):
    sys.stderr.write("build-java-core: " + msg + "\n")
    sys.exit(1)

# 类定义取哪个 JDK: 上限跟着随包的 ECJ 走 —— ECJ 3.37 能读 Java 21 的类文件(major 65),
# 于是统一取 JDK 21 的定义(项目配置里的 jdk 可选 8/11/17/21, 取最高那份才不会"高级别缺 API")。
# 注意: JDK 22+ 的类文件 ECJ 3.37 读不动, 所以这里不能跟着本机最新 JDK 走。
MAX_JDK = 21

def jdk_version(path):
    """以 JDK release 的 JAVA_VERSION 为准, 旧安装缺少它时再读目录名。"""
    try:
        with open(os.path.join(path, "release"), encoding="utf-8") as f:
            for line in f:
                if line.startswith("JAVA_VERSION="):
                    value = line.split("=", 1)[1].strip().strip('"\'')
                    match = re.match(r"(?:1\.)?(\d+)(?:[.+_-]|$)", value)
                    if match:
                        return int(match.group(1))
    except OSError:
        pass
    match = re.search(r"(?:1\.)?(\d+)", os.path.basename(path.rstrip("/")))
    return int(match.group(1)) if match else 0

def find_jdk(explicit):
    """固定取 JDK 21; 显式路径不合格时直接失败, 自动探测兼容 Linux/Termux。"""
    if explicit:
        path = os.path.abspath(os.path.expanduser(explicit))
        if not glob.glob(os.path.join(path, "jmods", "*.jmod")):
            fail("显式 JDK 目录缺少 jmods/*.jmod: " + path)
        version = jdk_version(path)
        if version != MAX_JDK:
            fail("显式 JDK 版本为 " + ("Java " + str(version) if version else "未知")
                 + ", 需要 OpenJDK " + str(MAX_JDK) + ": " + path)
        return path
    cands = []
    if os.environ.get("JAVA_HOME"): cands.append(os.environ["JAVA_HOME"])
    for base in ("/usr/lib/jvm", "/data/data/com.termux/files/usr/lib/jvm"):
        cands += sorted(glob.glob(base + "/*"))
    for c in cands:
        if glob.glob(os.path.join(c, "jmods", "*.jmod")) and jdk_version(c) == MAX_JDK:
            return os.path.abspath(c)
    fail("找不到 OpenJDK " + str(MAX_JDK) + " 的 jmods 目录; 请安装该版本或显式传入 JDK 目录")

# android.jar(API 33)没有、但现代 Android 运行时确实有的包: 不补进来, 这些语言特性
# 在编译期就会缺类
# 只列"随语言特性一起进来的"包, 不做宽泛猜测。
# 现在 java./javax. 是全给的, 不需要白名单了; 保留这个常量只为闭合报告里区分
# "Android 有该包"的缺口(历史上漏过 java.lang.runtime / java.lang.constant / java.util.random)。
EXTRA_PACKAGES = set()

def package_of(entry):
    i = entry.rfind("/")
    return entry[:i].replace("/", ".") if i > 0 else ""

# 剥掉方法体(Code 属性)
# java-core.jar 只当编译期类路径: 设备上真正跑的是 ART 自带的 java.*, 这个 jar 里的方法体
# 永远不会被执行。ECJ 读类文件也只看常量池 + 成员签名(Code 里全是字节码/栈映射/行号表)。
# 所以把 Code 去掉, 体积能砍掉一半左右, 而"能编译什么"一模一样 —— 由 tools 的对照验证保证。
KEEP_METHOD_ATTRS = {b"Exceptions", b"Signature", b"AnnotationDefault", b"Deprecated"}
KEEP_FIELD_ATTRS = {b"ConstantValue", b"Signature", b"Deprecated"}
KEEP_CLASS_ATTRS = {b"Signature", b"InnerClasses", b"EnclosingMethod", b"NestHost", b"NestMembers",
                    b"PermittedSubclasses", b"Record", b"Deprecated"}

def _u1(b, i): return b[i], i + 1
def _u2(b, i): return (b[i] << 8) | b[i + 1], i + 2
def _u4(b, i): return int.from_bytes(b[i:i + 4], "big"), i + 4

def _skip_constant_pool(b, i):
    count, i = _u2(b, i)
    k = 1
    while k < count:
        tag = b[i]; i += 1
        if tag == 1:
            ln, i = _u2(b, i); i += ln
        elif tag in (7, 8, 16, 19, 20):
            i += 2
        elif tag in (15,):
            i += 3
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            i += 4
        elif tag in (5, 6):
            i += 8; k += 1        # long/double 占两个槽
        else:
            raise ValueError("未知常量池 tag " + str(tag))
        k += 1
    return i

def _copy_attrs(b, i, keep):
    count, i = _u2(b, i)
    kept = []
    for _ in range(count):
        name_idx, j = _u2(b, i)
        length, j = _u4(b, j)
        body = b[j:j + length]
        kept.append((name_idx, body))
        i = j + length
    # 按名字过滤需要常量池(名字是 UTF8 项) —— 调用方已把名字表传进来
    return kept, i

def _emit_attrs(out, kept, names, keep):
    use = [(idx, body) for idx, body in kept if names.get(idx) in keep]
    out += len(use).to_bytes(2, "big")
    for idx, body in use:
        out += idx.to_bytes(2, "big") + len(body).to_bytes(4, "big") + body
    return out

def strip_code(b):
    """返回去掉 Code(及无关属性)的类文件字节; 解析不动常量池, 只重写属性表"""
    if b[:4] != b"\xca\xfe\xba\xbe":
        raise ValueError("不是 class 文件")
    i = 4
    i += 2 + 2                              # minor, major
    cp_start = i
    i = _skip_constant_pool(b, i)
    # 常量池里的 UTF8 名字表: 属性名 -> 判定用
    names = {}
    j = cp_start
    count, j = _u2(b, j)
    k = 1
    while k < count:
        tag = b[j]; j += 1
        if tag == 1:
            ln, j = _u2(b, j)
            names[k] = b[j:j + ln]; j += ln
        elif tag in (7, 8, 16, 19, 20):
            j += 2
        elif tag in (15,):
            j += 3
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            j += 4
        elif tag in (5, 6):
            j += 8; k += 1
        k += 1
    out = bytearray(b[:cp_start])
    out += b[cp_start:i]
    out += b[i:i + 6]; i += 6                # access_flags, this_class, super_class(必须原样带上)
    ic, i = _u2(b, i)
    out += ic.to_bytes(2, "big") + b[i:i + ic * 2]; i += ic * 2
    for kind, keep in ((0, KEEP_FIELD_ATTRS), (1, KEEP_METHOD_ATTRS)):
        fc, i = _u2(b, i)
        out += fc.to_bytes(2, "big")
        for _ in range(fc):
            out += b[i:i + 6]; i += 6        # access, name, descriptor
            kept, i = _copy_attrs(b, i, keep)
            out = _emit_attrs(out, kept, names, keep)
    kept, i = _copy_attrs(b, i, KEEP_CLASS_ATTRS)
    out = _emit_attrs(out, kept, names, KEEP_CLASS_ATTRS)
    return bytes(out)

def referenced_names(data):
    """类文件里被引用的类型(常量池 CONSTANT_Class 项指向的 UTF8 名)"""
    i = 8
    count, i = _u2(data, i)
    utf8, cls = {}, {}
    k = 1
    while k < count:
        tag = data[i]; i += 1
        if tag == 1:
            ln, i = _u2(data, i)
            utf8[k] = data[i:i + ln].decode("utf-8", "replace"); i += ln
        elif tag == 7:
            v, i = _u2(data, i); cls[k] = v
        elif tag == 8 or tag == 16 or tag == 19 or tag == 20:
            i += 2
        elif tag == 15:
            i += 3
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            i += 4
        elif tag in (5, 6):
            i += 8; k += 1
        k += 1
    out = set()
    for idx in cls.values():
        n = utf8.get(idx)
        if n:
            out.add(n[1:] if n.startswith("[") else n.split("[")[0])
    return out

def report_missing(jar, android_pkgs):
    """
    引用闭合报告: 被 jar 内类引用、但 jar 里没有的类型。

    只报**Android 有该包**的缺口 —— 那才是"包过滤漏了"(如 java.lang.constant / java.lang.runtime), 
    直接可修; awt/swing 这类 Android 根本没有的包天然缺失, 只给个计数, 不刷屏。
    """
    present, refs = set(), set()
    with zipfile.ZipFile(jar) as z:
        names = [n for n in z.namelist() if n.endswith(".class")]
        present = set(n[:-6] for n in names)
        for n in names:
            try:
                refs |= referenced_names(z.read(n))
            except Exception:
                pass
    def clean(r):
        if not r or len(r) < 2:
            return None                      # 单字母 = 泛型类型变量名, 不是类型
        if r.startswith("L") and r.endswith(";"):
            r = r[1:-1]                      # 描述符形式 Ljava/lang/String;
        return r if "/" in r else None
    gaps = set()
    for r in refs:
        c = clean(r)
        if c and c not in present:
            gaps.add(c)
    actionable = sorted(g for g in gaps if package_of(g) in android_pkgs)
    other = len(gaps) - len(actionable)
    if actionable:
        print("  ⚠ %d 个被引用类型缺在 Android 有的包里(加进 EXTRA_PACKAGES): %d 个"
              % (len(actionable), len(actionable)))
        for g in actionable[:12]:
            print("    " + g)
    if other:
        print("  (另有 %d 个缺在 Android 没有的包(awt/swing 等), 属预期)" % other)

def main():
    if sys.argv[1:2] == ["--find-jdk"]:
        if len(sys.argv) != 3:
            fail("用法: build-java-core.py --find-jdk <JDK 目录|'auto'>")
        arg = sys.argv[2]
        print(find_jdk(None if arg in ("auto", "", "-") else arg))
        return
    if len(sys.argv) < 4:
        fail("用法: build-java-core.py <android.jar> <JDK 目录|'auto'> <输出 jar>")
    android_jar, jdk_arg, out_jar = sys.argv[1], sys.argv[2], sys.argv[3]
    if not os.path.isfile(android_jar):
        fail("android.jar 不存在: " + android_jar)
    jdk = find_jdk(None if jdk_arg in ("auto", "", "-") else jdk_arg)

    android = {}
    android_pkgs = set()
    with zipfile.ZipFile(android_jar) as z:
        for n in z.namelist():
            if not n.endswith(".class"):
                continue
            if not (n.startswith("java/") or n.startswith("javax/")):
                continue
            android[n] = z.read(n)
            android_pkgs.add(package_of(n))

    jdk_classes = {}          # 类路径 -> jmod
    with zipfile.ZipFile(android_jar):  # 占位, 保持打开顺序清晰
        pass
    for jm in glob.glob(os.path.join(jdk, "jmods", "*.jmod")):
        with zipfile.ZipFile(jm) as z:
            for n in z.namelist():
                if n.startswith("classes/") and n.endswith(".class"):
                    jdk_classes[n[len("classes/"):]] = jm

    taken_jdk, kept_android = 0, 0
    tmp = out_jar + ".tmp"
    open_jmods = {}          # jmod 路径 -> ZipFile(句柄缓存: 开着 jmod 反复读会慢一个数量级)
    def jmod(name):
        z = open_jmods.get(name)
        if z is None:
            z = zipfile.ZipFile(name)
            open_jmods[name] = z
        return z
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_STORED) as out:
        # ① java. 与 javax. 全给(JDK 17 的定义), 并剥掉方法体
        for n in sorted(jdk_classes):
            if not (n.startswith("java/") or n.startswith("javax/")):
                continue
            data = jmod(jdk_classes[n]).read("classes/" + n)
            try:
                data = strip_code(data)
            except Exception as ex:
                fail("剥方法体失败 %s: %s" % (n, ex))
            put(out, n, data)
            taken_jdk += 1
        # ② JDK 没有的、android.jar 里有的类原样保留
        jdk_names = set(jdk_classes)
        for n, data in sorted(android.items()):
            if n in jdk_names:
                continue
            put(out, n, data)
            kept_android += 1
    for z in open_jmods.values():
        z.close()
    os.replace(tmp, out_jar)
    report_missing(out_jar, android_pkgs | EXTRA_PACKAGES)
    print("java-core.jar: %d 个类(JDK %s 取 %d, android.jar 保留 %d), %d 字节"
          % (taken_jdk + kept_android, os.path.basename(jdk), taken_jdk, kept_android,
             os.path.getsize(out_jar)))

main()
