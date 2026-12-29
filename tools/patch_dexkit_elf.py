#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""适配 Android NDK 版 libdexkit.so 在 Linux JVM 上加载。

做两件事：
1. 中和 GNU 符号版本要求。Android bionic 的 libc.so 提供 `LIBC` 版本节点，
   而 Linux glibc 的 libc.so.6 没有该节点；直接加载会报
   `version `LIBC' not found`。把 .dynamic 中 DT_VERNEED / DT_VERNEEDNUM /
   DT_VERSYM / DT_VERDEF / DT_VERDEFNUM 标签替换为无害的 DT_DEBUG 后，
   动态链接器按无版本符号解析。
2. 去掉 libdexkit.so 对 bionic 私有符号 `__sF`（FILE 数组，bionic stdio 用）
   的动态重定位，避免 glibc 下报 `undefined symbol: __sF`。

命令行：
    patch_dexkit_elf.py --strip-symbol __sF <libdexkit.so> [--apply FILE]
    patch_dexkit_elf.py <libdexkit.so>              # 仅做第 1 步（兼容旧用法）

配合 patchelf 先把 libc.so/libm.so/libdl.so/libz.so 映射到系统库名。
"""
import struct
import sys

VERSION_TAGS = {
    0x6FFFFFF0,  # DT_VERSYM
    0x6FFFFFFC,  # DT_VERDEF
    0x6FFFFFFD,  # DT_VERDEFNUM
    0x6FFFFFFE,  # DT_VERNEED
    0x6FFFFFFF,  # DT_VERNEEDNUM
}
DT_DEBUG = 21

SHT_RELA = 4
SHT_REL = 9
R_X86_64_GLOB_DAT = 6
R_X86_64_JUMP_SLOT = 7
R_X86_64_RELATIVE = 8


def neutralise_version_tags(data: bytearray) -> int:
    e_shoff, = struct.unpack_from("<Q", data, 0x28)
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 0x3A)
    secs = []
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        sh = struct.unpack_from("<IIQQQQIIQQ", data, off)
        secs.append({"sh_name": sh[0], "typ": sh[1], "off": sh[4], "size": sh[5],
                     "link": sh[6], "info": sh[7], "entsize": sh[9]})
    shstr = secs[e_shstrndx]

    def get_str(base: int, offset: int) -> str:
        end = data.index(b"\0", base + offset)
        return data[base + offset:end].decode("utf-8", "replace")

    dynamic = None
    for s in secs:
        if get_str(shstr["off"], s["sh_name"]) == ".dynamic":
            dynamic = s
            break
    if dynamic is None:
        raise SystemExit("未找到 .dynamic 段")

    patched = 0
    off = dynamic["off"]
    end = off + dynamic["size"]
    while off + 16 <= end:
        tag, val = struct.unpack_from("<qQ", data, off)
        if tag == 0:
            break
        if tag in VERSION_TAGS:
            struct.pack_into("<qQ", data, off, DT_DEBUG, 0)
            patched += 1
        off += 16
    return patched


def get_sections(data: bytearray):
    e_shoff, = struct.unpack_from("<Q", data, 0x28)
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 0x3A)
    secs = []
    for i in range(e_shnum):
        o = e_shoff + i * e_shentsize
        sh = struct.unpack_from("<IIQQQQIIQQ", data, o)
        secs.append({"sh_name": sh[0], "typ": sh[1], "off": sh[4], "size": sh[5],
                     "link": sh[6], "info": sh[7], "entsize": sh[9]})
    shstr = secs[e_shstrndx]

    def get_str(base: int, offset: int) -> str:
        end = data.index(b"\0", base + offset)
        return data[base + offset:end].decode("utf-8", "replace")

    for s in secs:
        s["name"] = get_str(shstr["off"], s["sh_name"])
    return secs, get_str


def strip_symbol(data: bytearray, symbol: str) -> int:
    """去掉所有对 `symbol` 的动态重定位，返回处理的槽位数。"""
    secs, _ = get_sections(data)
    dynsym = next(s for s in secs if s["name"] == ".dynsym")
    dynstr = next(s for s in secs if s["name"] == ".dynstr")
    strtab = data

    def sym_name(off: int) -> str:
        end = strtab.index(b"\0", off)
        return strtab[off:end].decode("utf-8", "replace")

    target_idx = None
    n = dynsym["size"] // dynsym["entsize"]
    for i in range(n):
        o = dynsym["off"] + i * dynsym["entsize"]
        name_off, info, other, shndx, val, sz = struct.unpack_from("<IBBHQQ", data, o)
        if name_off and shndx == 0 and sym_name(dynstr["off"] + name_off) == symbol:
            target_idx = i
            break
    if target_idx is None:
        return 0

    patched = 0
    for s in secs:
        if s["typ"] not in (SHT_RELA, SHT_REL):
            continue
        if s["link"] != secs.index(dynsym):
            continue
        entsize = s["entsize"] or (24 if s["typ"] == SHT_RELA else 16)
        o = s["off"]
        end = o + s["size"]
        while o < end:
            if s["typ"] == SHT_RELA:
                r_offset, r_info, r_addend = struct.unpack_from("<QQq", data, o)
            else:
                r_offset, r_info = struct.unpack_from("<QQ", data, o)
            sym_idx = r_info >> 32
            rtype = r_info & 0xFFFFFFFF
            if sym_idx == target_idx and rtype in (R_X86_64_GLOB_DAT, R_X86_64_JUMP_SLOT):
                # 改写为 R_X86_64_RELATIVE：槽位 = 加载基址 + addend（addend 0 即 NULL）
                new_info = (0 << 32) | R_X86_64_RELATIVE
                struct.pack_into("<QQ", data, o, r_offset, new_info)
                if s["typ"] == SHT_RELA:
                    struct.pack_into("<q", data, o + 16, 0)
                patched += 1
            o += entsize
    return patched


def main(argv) -> None:
    args = argv[1:]
    strip = None
    apply_path = None
    path = None
    i = 0
    while i < len(args):
        a = args[i]
        if a == "--strip-symbol":
            strip = args[i + 1]
            i += 2
        elif a == "--apply":
            apply_path = args[i + 1]
            i += 2
        else:
            path = a
            i += 1
    if not path:
        raise SystemExit(__doc__)

    with open(path, "r+b") as f:
        data = bytearray(f.read())
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        raise SystemExit("仅支持 ELF64 小端文件")

    n = neutralise_version_tags(data)
    total = n
    if strip:
        total += strip_symbol(data, strip)
    with open(path, "wb") as f:
        f.write(data)
    print(f"已中和 {n} 个 GNU 符号版本标签"
          + (f"，去掉 {strip} 重定位 {total - n} 处" if strip else "")
          + f": {path}")

    if apply_path:
        with open(apply_path, "w") as f:
            f.write(
                "#include <stdarg.h>\n#include <stdio.h>\n#include <stdlib.h>\n"
                "#include <fcntl.h>\n#include <errno.h>\n"
                "int __android_log_print(int prio, const char *tag, const char *fmt, ...) {\n"
                "    (void)prio; (void)tag; (void)fmt; return 0;\n}\n"
                "int *__errno(void) { return &errno; }\n"
                "void __assert2(const char *file, int line, const char *func, const char *expr) {\n"
                "    fprintf(stderr, \"assertion failed: %s:%d %s: %s\\n\", file, line, func, expr);\n"
                "    abort();\n}\n"
                "int __open_2(const char *path, int flags) { return open(path, flags); }\n"
                "void *__sF = 0;\n"
            )
        print(f"已写出 shim 源码: {apply_path}")


if __name__ == "__main__":
    main(sys.argv)
