"""扫描 dex：找出「被引用但未在任何 dex 中定义」的类，等价于运行期 NoClassDefFoundError 风险点。"""
import struct, sys, zipfile, os

def read_dex(data):
    if data[:4] != b'dex\n':
        raise ValueError('not dex')
    size = struct.unpack_from('<I', data, 0x20)[0]        # file_size
    string_ids_size, string_ids_off = struct.unpack_from('<II', data, 0x38)
    type_ids_size, type_ids_off = struct.unpack_from('<II', data, 0x40)
    class_defs_size, class_defs_off = struct.unpack_from('<II', data, 0x60)

    def get_string(idx):
        off = struct.unpack_from('<I', data, string_ids_off + idx * 4)[0]
        # uleb128 length
        p = off
        while data[p] & 0x80:
            p += 1
        p += 1
        end = data.index(b'\x00', p)
        return data[p:end].decode('utf-8', 'replace')

    types = []
    for i in range(type_ids_size):
        sidx = struct.unpack_from('<I', data, type_ids_off + i * 4)[0]
        types.append(get_string(sidx))

    defined = set()
    for i in range(class_defs_size):
        tidx = struct.unpack_from('<I', data, class_defs_off + i * 32)[0]
        defined.add(types[tidx])

    return types, defined, size

def main(apk):
    z = zipfile.ZipFile(apk)
    all_types = set()
    all_defined = set()
    for n in z.namelist():
        if n.endswith('.dex'):
            types, defined, _ = read_dex(z.read(n))
            all_types |= set(types)
            all_defined |= {d[1:-1].replace('/', '.') if d.startswith('L') and d.endswith(';') else d for d in defined}
    referenced = set()
    for t in all_types:
        if t.startswith('L') and t.endswith(';'):
            referenced.add(t[1:-1].replace('/', '.'))
    missing = sorted(x for x in referenced - all_defined
                     if not x.startswith(('java.', 'javax.', 'android.', 'kotlin.', 'dalvik.', 'org.intellij.', 'org.jetbrains.annotations')))
    print(f'dex 定义类 {len(all_defined)}，引用类 {len(referenced)}，可疑缺失 {len(missing)}')
    for m in missing:
        print('  MISSING', m)

if __name__ == '__main__':
    main(sys.argv[1])
