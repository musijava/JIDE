"""Relocate only imported OpenJDK implementation calls, keeping public SE APIs intact."""
import struct

PREFIX = 'com/jide/compat/'
TYPE_MAP = {
    'java/lang/System$Logger$Level': PREFIX + 'SystemLogger$Level',
    'java/lang/System$Logger': PREFIX + 'SystemLogger',
    'sun/reflect/misc/ReflectUtil': PREFIX + 'ReflectUtil',
    'sun/reflect/misc/MethodUtil': PREFIX + 'MethodUtil',
    'sun/reflect/misc/ConstructorUtil': PREFIX + 'ConstructorUtil',
    'jdk/internal/access/JavaBeansAccess': PREFIX + 'SharedSecrets$JavaBeansAccess',
    'jdk/internal/access/JavaLangAccess': PREFIX + 'SharedSecrets$JavaLangAccess',
    'jdk/internal/access/JavaObjectInputStreamAccess': PREFIX + 'SharedSecrets$JavaObjectInputStreamAccess',
    'jdk/internal/access/JavaSecurityAccess': PREFIX + 'SharedSecrets$JavaSecurityAccess',
    'jdk/internal/access/SharedSecrets': PREFIX + 'SharedSecrets',
    'jdk/internal/loader/AbstractClassLoaderValue$Sub': PREFIX + 'ClassLoaderValue$Sub',
    'jdk/internal/loader/AbstractClassLoaderValue': PREFIX + 'ClassLoaderValue',
    'jdk/internal/loader/ClassLoaderValue': PREFIX + 'ClassLoaderValue',
    'java/util/ServiceLoader$Provider': PREFIX + 'ServiceLoaderCompat$Provider',
    'java/util/ServiceLoader': PREFIX + 'ServiceLoaderCompat',
    'java/lang/reflect/RecordComponent': PREFIX + 'RuntimeCalls$RecordComponent',
}
CALLS = {
    ('java/lang/System', 'getLogger', '(Ljava/lang/String;)Ljava/lang/System$Logger;'):
        (PREFIX + 'SystemLoggerFactory', 'getLogger', '(Ljava/lang/String;)Ljava/lang/System$Logger;', False),
    ('java/security/AccessController', 'doPrivileged', '(Ljava/security/PrivilegedAction;Ljava/security/AccessControlContext;[Ljava/security/Permission;)Ljava/lang/Object;'):
        (PREFIX + 'AccessCalls', 'doPrivileged', '(Ljava/security/PrivilegedAction;Ljava/security/AccessControlContext;[Ljava/security/Permission;)Ljava/lang/Object;', False),
    ('java/lang/Class', 'isRecord', '()Z'):
        (PREFIX + 'RuntimeCalls', 'isRecord', '(Ljava/lang/Class;)Z', True),
    ('java/lang/Class', 'getRecordComponents', '()[Ljava/lang/reflect/RecordComponent;'):
        (PREFIX + 'RuntimeCalls', 'getRecordComponents', '(Ljava/lang/Class;)[Ljava/lang/reflect/RecordComponent;', True),
}

def map_text(text):
    for old, new in sorted(TYPE_MAP.items(), key=lambda item: -len(item[0])):
        text = text.replace(old, new)
    return text


def adapt(name, data):
    """Return class bytes; rewrite equal-sized invoke bytecodes and update pool references."""
    local_type_map = dict(TYPE_MAP)
    local_calls = dict(CALLS)
    # The provider classifier only needs the true unnamed class-loader ownership;
    # RMI's module creation/export protocol is deliberately outside this portable bridge.
    if name == 'javax/management/remote/JMXConnectorFactory.class':
        local_type_map['java/lang/Module'] = PREFIX + 'ClassModule'
        local_calls[('java/lang/Class', 'getModule', '()Ljava/lang/Module;')] = (
            PREFIX + 'ClassModule', 'of', '(Ljava/lang/Class;)Ljava/lang/Module;', True)
    def local_map_text(text):
        for old, new in sorted(local_type_map.items(), key=lambda item: -len(item[0])):
            text = text.replace(old, new)
        return text
    if data[:4] != b'\xca\xfe\xba\xbe':
        raise ValueError('invalid class: ' + name)
    count = struct.unpack_from('>H', data, 8)[0]
    pool = [None] * count
    tags = [0] * count
    raw = [b''] * count
    offset, index = 10, 1
    while index < count:
        start = offset
        tag = tags[index] = data[offset]
        offset += 1
        if tag == 1:
            length = struct.unpack_from('>H', data, offset)[0]
            offset += 2
            # JVM modified UTF-8: preserve original bytes, map ASCII internal names only.
            pool[index] = data[offset:offset + length]
            offset += length
        elif tag in (7, 8, 16, 19, 20):
            pool[index] = struct.unpack_from('>H', data, offset)[0]
            offset += 2
        elif tag in (9, 10, 11, 12, 17, 18):
            pool[index] = struct.unpack_from('>HH', data, offset)
            offset += 4
        elif tag in (3, 4):
            offset += 4
        elif tag in (5, 6):
            offset += 8
        elif tag == 15:
            pool[index] = struct.unpack_from('>BH', data, offset)
            offset += 3
        else:
            raise ValueError('unknown constant: ' + str(tag))
        raw[index] = data[start:offset]
        index += 2 if tag in (5, 6) else 1
    body = bytearray(data[offset:])
    def utf(index): return pool[index].decode('utf8')
    def owner(index): return utf(pool[index])
    appended = []
    def add(tag, value):
        index = count + len(appended)
        if tag == 1:
            value = local_map_text(value).encode('utf8')
            rawvalue = bytes([1]) + struct.pack('>H', len(value)) + value
        elif tag == 7:
            rawvalue = bytes([7]) + struct.pack('>H', value)
        else:
            rawvalue = bytes([tag]) + struct.pack('>HH', *value)
        appended.append(rawvalue)
        return index
    replacements = {}
    for index, tag in enumerate(tags):
        if tag != 10: continue
        klass, nat = pool[index]
        method, descriptor = pool[nat]
        key = owner(klass), utf(method), utf(descriptor)
        bridge = local_calls.get(key)
        if bridge is None: continue
        target, targetmethod, targetdesc, virtual = bridge
        classindex = add(7, add(1, target))
        natindex = add(12, (add(1, targetmethod), add(1, targetdesc)))
        reference = add(10, (classindex, natindex))
        replacements[index] = reference, virtual
    def rewrite(start, size):
        end, pos = start + size, start
        while pos < end:
            op, length = body[pos], 1
            if op in (182, 184):
                index = struct.unpack_from('>H', body, pos + 1)[0]
                replacement = replacements.get(index)
                if replacement:
                    reference, virtual = replacement
                    body[pos] = 184
                    struct.pack_into('>H', body, pos + 1, reference)
            if op in (170, 171):
                q = pos + 1
                while (q - start) % 4: q += 1
                if op == 170:
                    low, high = struct.unpack_from('>ii', body, q + 4)
                    length = q - pos + 12 + 4 * (high - low + 1)
                else: length = q - pos + 8 + 8 * struct.unpack_from('>i', body, q + 4)[0]
            elif op == 196: length = 6 if body[pos + 1] == 132 else 4
            elif op in (185, 186, 200, 201): length = 5
            elif op == 197: length = 4
            elif op in (17, 19, 20, 132, 187, 189, 192, 193, 198, 199) or 153 <= op <= 168 or 178 <= op <= 184: length = 3
            elif op in (16, 18, 169, 188) or 21 <= op <= 25 or 54 <= op <= 58: length = 2
            if length <= 0 or pos + length > end: raise ValueError('invalid bytecode: ' + name)
            pos += length
    if replacements:
        p = 6
        interfaces = struct.unpack_from('>H', body, p)[0]
        p += 2 + 2 * interfaces
        for kind in ('field', 'method'):
            n = struct.unpack_from('>H', body, p)[0]
            p += 2
            for _ in range(n):
                attributes = struct.unpack_from('>H', body, p + 6)[0]
                p += 8
                for _ in range(attributes):
                    attribute, size = struct.unpack_from('>HI', body, p)
                    p += 6
                    if kind == 'method' and utf(attribute) == 'Code':
                        codesize = struct.unpack_from('>I', body, p + 4)[0]
                        rewrite(p + 8, codesize)
                    p += size
        # Handles in bootstrap tables must also call static bridges with the receiver argument.
        for index, tag in enumerate(tags):
            if tag == 15:
                kind, reference = pool[index]
                if reference in replacements:
                    raw[index] = bytes([15, 6]) + struct.pack('>H', replacements[reference][0])
    for index, tag in enumerate(tags):
        if tag == 1:
            value = pool[index]
            for old, new in sorted(local_type_map.items(), key=lambda item: -len(item[0])):
                value = value.replace(old.encode(), new.encode())
            raw[index] = bytes([1]) + struct.pack('>H', len(value)) + value
    if count + len(appended) >= 65535: raise ValueError('constant pool overflow: ' + name)
    return data[:8] + struct.pack('>H', count + len(appended)) + b''.join(raw[1:]) + b''.join(appended) + body
