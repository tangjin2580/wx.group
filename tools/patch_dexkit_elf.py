#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""去掉 Android NDK 产物 libdexkit.so 中的 GNU 符号版本要求。

Android bionic 的 libc.so 提供 `LIBC` 版本节点，而 Linux glibc 的 libc.so.6
没有该节点；直接加载会报 `version `LIBC' not found`。把 .dynamic 中的
DT_VERNEED / DT_VERNEEDNUM / DT_VERSYM / DT_VERDEF / DT_VERDEFNUM 标签替换为
无害的 DT_DEBUG 后，动态链接器按无版本符号解析，配合 bionic shim 即可在
Linux JVM 上加载 Android 版 libdexkit.so。

配合 patchelf 使用（先把 libc.so/libm.so/libdl.so/libz.so 映射到系统库名）：
    patchelf --replace-needed libc.so libc.so.6 ... libdexkit.so
    python3 tools/patch_dexkit_elf.py libdexkit.so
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


def main(path: str) -> None:
    with open(path, "r+b") as f:
        data = bytearray(f.read())
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        raise SystemExit("仅支持 ELF64 小端文件")

    e_shoff, = struct.unpack_from("<Q", data, 0x28)
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 0x3A)
    secs = []
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        sh = struct.unpack_from("<IIQQQQIIQQ", data, off)
        secs.append({"sh_name": sh[0], "off": sh[4], "size": sh[5], "sh_offset": off})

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

    with open(path, "wb") as f:
        f.write(data)
    print(f"已中和 {patched} 个 GNU 符号版本标签: {path}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("用法: patch_dexkit_elf.py <libdexkit.so>")
    main(sys.argv[1])
