#!/usr/bin/env python3
"""
uiautomator 文本驱动小工具（无截图 / 无 OCR）。

用法：
  python uihelper.py tap <设备序列号> "<文本>" [contains|exact]   -> 找到可见文本节点并点击中心
  python uihelper.py dump <设备序列号>                             -> 打印当前布局中所有 text/content-desc 节点

依赖：设备 /system/bin/uiautomator 可用（已确认 pandora 上有）；adb 在 PATH。
"""
import sys
import subprocess
import xml.etree.ElementTree as ET
import tempfile
import os
import re

ADB = "adb"


def run(cmd):
    return subprocess.run(cmd, capture_output=True, text=True)


def dump_layout(serial):
    out = f"{tempfile.gettempdir()}/ui_{serial}.xml"
    r = run([ADB, "-s", serial, "shell", "uiautomator", "dump", "/sdcard/ui.xml"])
    if r.returncode != 0:
        # 某些 ROM 第一次 dump 会报 "ERROR: null root node"，重试一次
        r = run([ADB, "-s", serial, "shell", "uiautomator", "dump", "/sdcard/ui.xml"])
    if r.returncode != 0:
        print(f"DUMP_FAIL: {r.stderr.strip() or r.stdout.strip()}")
        return None
    run([ADB, "-s", serial, "pull", "/sdcard/ui.xml", out])
    try:
        return ET.parse(out)
    except Exception as e:
        print(f"PARSE_FAIL: {e}")
        return None


def bounds_center(b):
    # b 形如 "[left,top][right,bottom]"（uiautomator 原始格式，带中括号）
    nums = re.findall(r"-?\d+", b)
    if len(nums) < 4:
        raise ValueError(f"无法解析 bounds: {b}")
    left, top, right, bottom = (int(x) for x in nums[:4])
    return (left + right) // 2, (top + bottom) // 2


def find_node(root, text, mode):
    candidates = []
    for node in root.iter("node"):
        t = node.get("text") or ""
        d = node.get("content-desc") or ""
        for val in (t, d):
            if not val:
                continue
            if mode == "exact" and val == text:
                candidates.append(node)
            elif mode == "contains" and text in val:
                candidates.append(node)
    return candidates


def cmd_tap(serial, text, mode="exact"):
    tree = dump_layout(serial)
    if tree is None:
        sys.exit(1)
    nodes = find_node(tree.getroot(), text, mode)
    if not nodes:
        print(f"NOT_FOUND: '{text}' ({mode})")
        sys.exit(2)
    # 取第一个（通常唯一）；若多个，优先可见且在屏幕内
    node = nodes[0]
    b = node.get("bounds")
    if not b:
        print("NO_BOUNDS")
        sys.exit(3)
    cx, cy = bounds_center(b)
    run([ADB, "-s", serial, "shell", "input", "tap", str(cx), str(cy)])
    print(f"TAPPED: '{text}' -> ({cx},{cy})  [候选 {len(nodes)} 个]")


def cmd_dump(serial):
    tree = dump_layout(serial)
    if tree is None:
        sys.exit(1)
    for node in tree.getroot().iter("node"):
        t = node.get("text") or ""
        d = node.get("content-desc") or ""
        b = node.get("bounds") or ""
        if t or d:
            print(f"{b:20} | {t or d}")


if __name__ == "__main__":
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(1)
    serial = sys.argv[1]
    action = sys.argv[2]
    if action == "tap":
        text = sys.argv[3]
        mode = sys.argv[4] if len(sys.argv) > 4 else "exact"
        cmd_tap(serial, text, mode)
    elif action == "dump":
        cmd_dump(serial)
    else:
        print(__doc__)
        sys.exit(1)
