# !/usr/bin/env python3
"""Package reusable JDK 17 JMX/JNDI/XA classes with portable helper adapters.

Public SE classes retain their JDK bytecode. Targeted implementation references
are relocated to public-API bridges; resources and naming helpers are included.
This is not an implementation of unavailable ART/JVM internals or remote RMI.

Usage: build-java-se-extras.py <JDK directory|auto> <output jar> [--report]
"""
import os, re, sys, glob, zipfile, collections, subprocess, tempfile
from pathlib import Path
import importlib.util

ROOTS = ["javax/management/", "com/sun/jmx/", "javax/naming/", "com/sun/jndi/",
         "com/sun/naming/internal/", "javax/transaction/"]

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
    sys.stderr.write("build-java-se-extras: " + msg + "\n"); sys.exit(1)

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

def find_jdk(arg):
    # 运行期实现固定取已经验证过的 JDK 17; 编译期 java-core 才使用 JDK 21。
    if arg and arg not in ("auto", "-"):
        path = os.path.abspath(os.path.expanduser(arg))
        if not glob.glob(os.path.join(path, "jmods", "*.jmod")):
            fail("显式 JDK 目录缺少 jmods/*.jmod: " + path)
        version = jdk_version(path)
        if version != 17:
            fail("显式 JDK 版本为 " + ("Java " + str(version) if version else "未知")
                 + ", 需要 OpenJDK 17(运行期实现版): " + path)
        return path
    cands = []
    if os.environ.get("JAVA_HOME"): cands.append(os.environ["JAVA_HOME"])
    for base in ("/usr/lib/jvm", "/data/data/com.termux/files/usr/lib/jvm"):
        cands += sorted(glob.glob(base + "/*"))
    for c in cands:
        if glob.glob(os.path.join(c, "jmods", "*.jmod")) and jdk_version(c) == 17:
            return os.path.abspath(c)
    fail("找不到 OpenJDK 17(运行期实现版)的 jmods 目录; 请安装该版本或显式传入 JDK 目录")

def main():
    if sys.argv[1:2] == ["--find-jdk"]:
        if len(sys.argv) != 3:
            fail("用法: build-java-se-extras.py --find-jdk <JDK 目录|'auto'>")
        print(find_jdk(sys.argv[2]))
        return
    if len(sys.argv) < 3: fail("用法: build-java-se-extras.py <JDK|auto> <输出 jar> [--report]")
    jdk, out_jar = sys.argv[1], sys.argv[2]
    report = "--report" in sys.argv
    jdk = find_jdk(jdk)

    idx = {}
    for jm in glob.glob(os.path.join(jdk, "jmods", "*.jmod")):
        with zipfile.ZipFile(jm) as z:
            for n in z.namelist():
                if n.startswith("classes/") and n.endswith(".class"):
                    idx[n[len("classes/"):]] = jm

    picked = sorted(n for n in idx if any(n.startswith(p) for p in ROOTS))
    if not picked: fail("no Java SE extras classes found")
    compat = Path(__file__).resolve().parent.parent / "extras-compat"
    spec = importlib.util.spec_from_file_location("extras_adapt", compat / "adapt.py")
    adapter = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(adapter)
    temporary = os.environ.get("TMPDIR", str(Path(out_jar).resolve().parent / ".extras-tmp"))
    Path(temporary).mkdir(parents=True, exist_ok=True)
    entries = {}
    opened = {}
    try:
        for n in picked:
            jm = idx[n]
            if jm not in opened: opened[jm] = zipfile.ZipFile(jm)
            entries[n] = opened[jm].read("classes/" + n)
        # Providers discover these through ClassLoader.getResource, after DEX conversion.
        for archive in opened.values():
            for n in archive.namelist():
                relative = n[len("classes/"):] if n.startswith("classes/") else ""
                if any(relative.startswith(p) for p in ROOTS) and not relative.endswith((".class", "/")):
                    entries[relative] = archive.read(n)
    finally:
        for archive in opened.values(): archive.close()
    with tempfile.TemporaryDirectory(prefix="java-extras-", dir=temporary) as work:
        work = Path(work)
        raw = work / "original.jar"
        with zipfile.ZipFile(raw, "w", zipfile.ZIP_STORED) as archive:
            for n, data in sorted(entries.items()): put(archive, n, data)
        classes = work / "classes"
        classes.mkdir()
        sources = sorted((compat / "java").rglob("*.java"))
        if not sources: fail("missing Java SE adapter sources")
        subprocess.run(["javac", "-J-XX:-UsePerfData", "-J-Djava.io.tmpdir=" + temporary,
                        "--release", "8", "-encoding", "UTF-8", "-classpath", str(raw),
                        "-d", str(classes)] + [str(p) for p in sources], check=True)
        # Replace an entire adapter family, including obsolete JDK nested classes.
        families = [p.relative_to(compat / "java").as_posix()[:-5] for p in sources]
        entries = {n: data for n, data in entries.items() if not any(
            n == family + ".class" or n.startswith(family + "$") for family in families)}
        for p in classes.rglob("*.class"): entries[p.relative_to(classes).as_posix()] = p.read_bytes()
        os.makedirs(os.path.dirname(os.path.abspath(out_jar)), exist_ok=True)
        tmp = out_jar + ".tmp"
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_STORED) as archive:
            for n, data in sorted(entries.items()):
                put(archive, n, adapter.adapt(n, data) if n.endswith(".class") else data)
        os.replace(tmp, out_jar)
    class_count = sum(n.endswith(".class") for n in entries)
    print("java-se-extras: %d classes, %d resources, portable helpers -> %s" %
          (class_count, len(entries) - class_count, out_jar))
    if report:
        for p, c in collections.Counter(n.rsplit("/", 1)[0] for n in entries if n.endswith(".class")).most_common(12):
            print("    %-38s %d" % (p, c))

main()
