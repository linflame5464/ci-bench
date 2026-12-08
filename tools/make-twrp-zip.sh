#!/usr/bin/env bash
# Builds a TWRP-flashable KernelSU installer for one KMI (Linux/macOS; CI uses this).
#
# The zip carries: ksud (with our ko built in), our kernelsu.ko (fallback only), our manager APK and an
# update-binary that reads the current boot/init_boot, backs it up, patches it with our ko,
# writes it back to the active slot, and keeps a log on /sdcard.
#
# Kept in sync with tools/make-twrp-zip.ps1 (same update-binary, same layout).
set -euo pipefail

usage() {
    cat <<'EOF'
usage: make-twrp-zip.sh --kmi <androidXX-Y.Z> --kernel-prefix <Y.Z.> \
       --ko <kernelsu.ko> --apk <KernelSU.apk> --ksud <ksud> --out <dir>
  --kernel-prefix  aborts unless `uname -r` starts with it (e.g. 6.12.)
EOF
}

KMI="" KVER="" KO="" APK="" KSUD="" OUT=""
while [ $# -gt 0 ]; do
    case "$1" in
        --kmi) KMI=${2:-}; shift 2 ;;
        --kernel-prefix) KVER=${2:-}; shift 2 ;;
        --ko) KO=${2:-}; shift 2 ;;
        --apk) APK=${2:-}; shift 2 ;;
        --ksud) KSUD=${2:-}; shift 2 ;;
        --out) OUT=${2:-}; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "unknown argument: $1" >&2; usage >&2; exit 1 ;;
    esac
done

for v in KMI KVER KO APK KSUD OUT; do
    if [ -z "${!v}" ]; then echo "missing --${v,,}" >&2; usage >&2; exit 1; fi
done
for f in "$KO" "$APK" "$KSUD"; do
    [ -s "$f" ] || { echo "not a file: $f" >&2; exit 1; }
done

mkdir -p "$OUT"
OUT=$(cd "$OUT" && pwd)
ZIP="$OUT/KernelSU_TWRP_${KMI}.zip"
STAGE=$(mktemp -d)
trap 'rm -rf "$STAGE"' EXIT
MK="$STAGE/META-INF/com/google/android"
mkdir -p "$MK"

printf '%s\n' 'ui_print("KernelSU TWRP installer");' > "$MK/updater-script"

cat > "$MK/update-binary" <<'EOS'
#!/sbin/sh
# KernelSU LKM TWRP installer for __KMI__
# 读出当前 boot/init_boot -> 用 ksud 打上 *本项目* 的 kernelsu.ko -> 写回当前槽位
OUTFD=$2
ZIPFILE=$3

KMI="__KMI__"
KVER_PREFIX="__KVER__"

TMP_DIR=/tmp/ksu_twrp
BACKUP_DIR=/sdcard/KernelSU_backup
mkdir -p "$BACKUP_DIR" 2>/dev/null
LOG_FILE="$BACKUP_DIR/ksu_twrp_$(date +%Y%m%d_%H%M%S).log"
: > "$LOG_FILE" 2>/dev/null

ui_print() {
    echo "ui_print $1"
    echo "ui_print"
    if [ -n "$OUTFD" ] && [ "$OUTFD" != "1" ]; then
        if { echo "ui_print $1" >&$OUTFD; echo "ui_print" >&$OUTFD; } 2>/dev/null; then
            :
        else
            echo "ui_print $1" >"/proc/self/fd/$OUTFD" 2>/dev/null
            echo "ui_print" >"/proc/self/fd/$OUTFD" 2>/dev/null
        fi
    fi
    echo "[$(date +%H:%M:%S)] $1" >> "$LOG_FILE" 2>/dev/null
}

cleanup() { rm -rf "$TMP_DIR"; }
trap cleanup EXIT
START_TIME=$(date +%s)

OLD_LOGS=$(ls -1t "$BACKUP_DIR"/ksu_twrp_*.log 2>/dev/null | tail -n +11)
for f in $OLD_LOGS; do rm -f "$f"; done

ui_print "=================================="
ui_print "KernelSU TWRP installer (custom)"
ui_print "KMI: $KMI"
ui_print "Log: $LOG_FILE"
ui_print "=================================="

# 1) 内核版本检查（比机型名单更贴近真正的风险点）
ui_print "[1/6] 检查内核版本..."
KVER=$(uname -r)
ui_print "Kernel: $KVER"
case "$KVER" in
    "$KVER_PREFIX"*) ;;
    *)
        ui_print "内核不匹配: $KVER (本包为 $KMI)"
        ui_print "为安全起见中止，未做任何写入"
        exit 1
        ;;
esac

# 2) 目标分区 + 槽位
#    规则和 ksud 的 boot_patch 保持一致（userspace/ksud/src/boot_patch.rs:227-243）：
#      KMI=android12-*      → boot（GKI 5.10 时代还没有 init_boot）
#      其它且存在 init_boot → init_boot（GKI 的 LKM 放 init_boot 的 ramdisk）
#      否则                 → boot
ui_print "[2/6] 查找目标分区..."
SLOT=$(getprop ro.boot.slot_suffix 2>/dev/null)
if [ -z "$SLOT" ]; then
    # TWRP 里有时 property 不全，退回内核 cmdline
    SLOT=$(tr ' ' '\n' < /proc/cmdline 2>/dev/null | sed -n 's/^androidboot\.slot_suffix=//p' | head -1)
fi
if [ -z "$SLOT" ]; then
    s=$(getprop ro.boot.slot 2>/dev/null)
    [ -n "$s" ] && SLOT="_$s"
fi

case "$KMI" in
    android12-*) PART_ORDER="boot" ;;
    *)           PART_ORDER="init_boot boot" ;;
esac

# 移植内核后布局可能和上面的自动判断不一致（例如设备有 init_boot，但 ramdisk 仍在 boot）。
# 此时把 boot 或 init_boot 写进 /sdcard/KernelSU_part 即可强制指定。
FORCE_PART=""
if [ -f /sdcard/KernelSU_part ]; then
    FORCE_PART=$(tr -d ' \t\r\n' < /sdcard/KernelSU_part 2>/dev/null)
fi
case "$FORCE_PART" in
    boot|init_boot)
        ui_print "强制目标分区: $FORCE_PART（来自 /sdcard/KernelSU_part）"
        PART_ORDER="$FORCE_PART"
        ;;
esac

BLOCK=""
PART=""
for cand in $PART_ORDER; do
    for base in /dev/block/by-name /dev/block/bootdevice/by-name /dev/block/platform/*/by-name /dev/block/platform/*/*/by-name; do
        [ -d "$base" ] || continue
        for name in "${cand}${SLOT}" "$cand"; do
            if [ -b "$base/$name" ]; then
                BLOCK="$base/$name"
                PART="$cand"
                break 3
            fi
        done
    done
done
if [ -z "$BLOCK" ]; then
    ui_print "未找到 boot/init_boot 分区（slot=${SLOT:-none}）"
    ui_print "TWRP 可能没导出 ro.boot.slot_suffix，或分区名不同；已中止，未写入"
    exit 1
fi
ui_print "Slot: ${SLOT:-none}"
ui_print "Target: $PART -> $BLOCK"

# 3) ksud + 我们的 ko
ui_print "[3/6] 准备 ksud 与 LKM..."
rm -rf "$TMP_DIR"
mkdir -p "$TMP_DIR/out"
unzip -o "$ZIPFILE" ksud -d "$TMP_DIR" >/dev/null 2>&1
unzip -o "$ZIPFILE" kernelsu.ko -d "$TMP_DIR" >/dev/null 2>&1
if [ ! -s "$TMP_DIR/ksud" ] || [ ! -s "$TMP_DIR/kernelsu.ko" ]; then
    ui_print "zip 内缺少 ksud 或 kernelsu.ko"
    exit 1
fi
chmod 755 "$TMP_DIR/ksud"
ui_print "ksud ready ($(du -h "$TMP_DIR/ksud" | cut -f1))"
ui_print "lkm ready ($(du -h "$TMP_DIR/kernelsu.ko" | cut -f1))"

# 4) 备份当前分区，只保留最近 3 个
ui_print "[4/6] 备份当前 $PART..."
BACKUP="$BACKUP_DIR/ksu_${PART}_backup_$(date +%Y%m%d_%H%M%S).img"
if dd if="$BLOCK" of="$BACKUP" bs=1048576 2>/dev/null; then
    OLD=$(ls -1t "$BACKUP_DIR"/ksu_*_backup_*.img 2>/dev/null | tail -n +4)
    for f in $OLD; do rm -f "$f"; done
    ui_print "Backup: $BACKUP"
    ui_print "Backup size: $(du -h "$BACKUP" 2>/dev/null | cut -f1)"
else
    ui_print "Warning: 备份失败"
fi

# 5) 读出并用我们的 ko 修补
BOOT="$TMP_DIR/$PART.img"
ui_print "[5/6] 读取并修补 $PART..."
if ! dd if="$BLOCK" of="$BOOT" bs=1048576 2>/dev/null; then
    ui_print "读取失败"
    exit 1
fi
ui_print "Image size: $(du -h "$BOOT" 2>/dev/null | cut -f1)"
PATCH_LOG="$TMP_DIR/patch.log"
# 先用 ksud **内置**的 ko（和管理器「直接安装」同一条路）：只有内置 ko 才写 bundled=1，
# 管理器首页才不会打上「自定义」标记。内置里没有这个 KMI 时，才回退到 zip 里带的 kernelsu.ko。
"$TMP_DIR/ksud" boot-patch -b "$BOOT" --kmi "$KMI" \
    -o "$TMP_DIR/out" --out-name "patched_$PART.img" >"$PATCH_LOG" 2>&1
RC=$?
if [ $RC -ne 0 ] || [ ! -s "$TMP_DIR/out/patched_$PART.img" ]; then
    ui_print "内置 ko 不适用，回退到包内 kernelsu.ko"
    "$TMP_DIR/ksud" boot-patch -b "$BOOT" -m "$TMP_DIR/kernelsu.ko" --kmi "$KMI" \
        -o "$TMP_DIR/out" --out-name "patched_$PART.img" >"$PATCH_LOG" 2>&1
    RC=$?
fi
while IFS= read -r line; do
    [ -n "$line" ] && ui_print "$line"
done < "$PATCH_LOG"
if [ $RC -ne 0 ] || [ ! -s "$TMP_DIR/out/patched_$PART.img" ]; then
    ui_print "ksud boot-patch 失败 (exit $RC)"
    exit 1
fi
ui_print "Patched size: $(du -h "$TMP_DIR/out/patched_$PART.img" 2>/dev/null | cut -f1)"
# 打完的镜像必须和原图不同，否则说明只会写回原样（比如 ksud 没真正改 ramdisk）
if cmp -s "$BOOT" "$TMP_DIR/out/patched_$PART.img" 2>/dev/null; then
    ui_print "补丁后镜像与原始镜像完全相同，异常，已中止（未写入分区）"
    exit 1
fi

# 6) 写回
ui_print "[6/6] 写回 $PART 分区..."
if ! dd if="$TMP_DIR/out/patched_$PART.img" of="$BLOCK" bs=1048576 2>/dev/null; then
    ui_print "写入失败"
    exit 1
fi
sync

END_TIME=$(date +%s)
ui_print "Done in $((END_TIME - START_TIME))s. 重启系统。"
ui_print "恢复备份: $BACKUP"
ui_print "Log: $LOG_FILE"
exit 0
EOS

sed -i "s|__KMI__|$KMI|g; s|__KVER__|$KVER|g" "$MK/update-binary"
chmod 755 "$MK/update-binary"

cp "$KO" "$STAGE/kernelsu.ko"
cp "$APK" "$STAGE/KernelSU.apk"
cp "$KSUD" "$STAGE/ksud"
chmod 755 "$STAGE/ksud"

cat > "$STAGE/README.txt" <<EOF
KernelSU TWRP installer (custom build)
=====================================

KMI: $KMI
ksud: custom aarch64 ksud (ko built in; kernelsu.ko is only a fallback)
payload: kernelsu.ko (fallback), KernelSU.apk (our manager)

How it works
------------
update-binary picks the target partition the same way ksud does: android12-* uses boot,
other KMIs use init_boot when it exists, otherwise boot. The slot comes from
ro.boot.slot_suffix, then /proc/cmdline, then ro.boot.slot. The image is backed up to
/sdcard/KernelSU_backup/ and patched with `ksud boot-patch` (built-in ko first, packaged
kernelsu.ko only as a fallback), then written back to the active slot.

Forcing the partition
---------------------
If a ported kernel keeps the ramdisk somewhere the rule above does not expect, put
boot or init_boot (one word) into /sdcard/KernelSU_part and flash again.

After flashing
--------------
Reboot to system. Then install KernelSU.apk from this zip if the manager is missing.

Guard
-----
The installer aborts unless 'uname -r' starts with "$KVER".

Logs / backups
--------------
/sdcard/KernelSU_backup/ keeps the newest 3 images and 10 logs.
EOF

# TWRP 需要 unix 权限位；用 python 的 zipfile 显式写 external_attr
python3 - "$STAGE" "$ZIP" <<'PY'
import os, sys, zipfile

staging, out = sys.argv[1], sys.argv[2]
modes = {
    "META-INF/com/google/android/update-binary": 0o100755,
    "ksud": 0o100755,
}
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
    for root, _, files in os.walk(staging):
        for name in sorted(files):
            full = os.path.join(root, name)
            rel = os.path.relpath(full, staging).replace(os.sep, "/")
            info = zipfile.ZipInfo(rel)
            info.date_time = (1980, 1, 1, 0, 0, 0)
            info.external_attr = (modes.get(rel, 0o100644) & 0xFFFF) << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            with open(full, "rb") as fh:
                zf.writestr(info, fh.read())
print("wrote", out, os.path.getsize(out), "bytes")
PY
