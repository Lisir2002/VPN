#!/usr/bin/env python3
"""改写 ELF 的 DT_NEEDED 依赖名（只改字符串内容，不改表结构）。

用法: patch-elf-needed.py <elf> 原名=新名 [原名=新名 ...]
依赖名必须不更长；更短的部分用 NUL 补齐，原地覆盖 .dynstr 里的字符串。
"""
import struct
import sys


def load(path):
    with open(path, 'rb') as f:
        return bytearray(f.read())


def elf64_info(b):
    if b[:4] != b'\x7fELF' or b[4] != 2:
        raise SystemExit('只支持 64 位小端 ELF: ' + path)
    e_phoff = struct.unpack_from('<Q', b, 32)[0]
    e_phentsize = struct.unpack_from('<H', b, 54)[0]
    e_phnum = struct.unpack_from('<H', b, 56)[0]
    loads, dyn = [], None
    for i in range(e_phnum):
        o = e_phoff + i * e_phentsize
        p_type = struct.unpack_from('<I', b, o)[0]
        p_offset = struct.unpack_from('<Q', b, o + 8)[0]
        p_vaddr = struct.unpack_from('<Q', b, o + 16)[0]
        p_filesz = struct.unpack_from('<Q', b, o + 32)[0]
        if p_type == 1:
            loads.append((p_vaddr, p_filesz, p_offset))
        elif p_type == 2:
            dyn = (p_offset, p_vaddr)
    return loads, dyn


def vaddr_to_off(loads, vaddr):
    for base, size, off in loads:
        if base <= vaddr < base + size:
            return off + (vaddr - base)
    raise SystemExit('找不到虚拟地址对应的文件偏移: %x' % vaddr)


def needed_list(b, loads, dyn):
    dyn_off, _ = dyn
    ents = []
    off = dyn_off
    while True:
        tag = struct.unpack_from('<Q', b, off)[0]
        val = struct.unpack_from('<Q', b, off + 8)[0]
        ents.append((tag, val))
        if tag == 0:
            break
        off += 16
    strtab = next((v for t, v in ents if t == 5), None)
    strsz = next((v for t, v in ents if t == 10), 0)
    if strtab is None:
        return [], None
    str_off = vaddr_to_off(loads, strtab)
    out = []
    for tag, val in ents:
        if tag == 1:
            end = b.index(b'\x00', str_off + val)
            out.append((str_off + val, bytes(b[str_off + val:end])))
    return out, (str_off, strsz)


def undefined_symbols(b, loads, dyn):
    """列出未定义符号，用来确认替换掉的库没有独占符号被用到"""
    dyn_off, _ = dyn
    ents = []
    off = dyn_off
    while True:
        tag = struct.unpack_from('<Q', b, off)[0]
        val = struct.unpack_from('<Q', b, off + 8)[0]
        ents.append((tag, val))
        if tag == 0:
            break
        off += 16
    symtab = next((v for t, v in ents if t == 6), None)
    strtab = next((v for t, v in ents if t == 5), None)
    if symtab is None or strtab is None:
        return []
    sym_off = vaddr_to_off(loads, symtab)
    str_off = vaddr_to_off(loads, strtab)
    out = []
    step = 24
    while True:
        st_name = struct.unpack_from('<I', b, sym_off)[0]
        st_shndx = struct.unpack_from('<H', b, sym_off + 6)[0]
        if st_name == 0 and st_shndx == 0:
            break
        if st_shndx == 0:
            end = b.index(b'\x00', str_off + st_name)
            out.append(bytes(b[str_off + st_name:end]).decode())
        sym_off += step
    return out


def main():
    path = sys.argv[1]
    list_only = '--list' in sys.argv[2:]
    rules = []
    for arg in sys.argv[2:]:
        if arg.startswith('--'):
            continue
        old, new = arg.split('=', 1)
        rules.append((old.encode(), new.encode()))
    b = load(path)
    loads, dyn = elf64_info(b)
    if dyn is None:
        raise SystemExit('这个 ELF 没有动态段（静态链接，无需处理）')
    needs, _ = needed_list(b, loads, dyn)
    names = [n.decode() for _, n in needs]
    print('%s 依赖: %s' % (path, ', '.join(names)))
    if list_only:
        print('未定义符号: %s' % ', '.join(sorted(set(undefined_symbols(b, loads, dyn)))))
        return
    changed = False
    for off, old in needs:
        for old_b, new_b in rules:
            if old != old_b:
                continue
            if len(new_b) > len(old_b):
                raise SystemExit('新依赖名比原来的长，无法原地改写: %s -> %s' % (old_b.decode(), new_b.decode()))
            b[off:off + len(old_b)] = new_b + b'\x00' * (len(old_b) - len(new_b))
            print('  已把 %s 改写为 %s' % (old_b.decode(), new_b.decode()))
            changed = True
    if not changed:
        print('  没有需要改写的依赖')
        return
    with open(path, 'wb') as f:
        f.write(bytes(b))


if __name__ == '__main__':
    main()
