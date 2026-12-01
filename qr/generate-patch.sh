#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 ]]; then
    echo "Usage: bash qr/generate-patch.sh ANDROID_TREE CAMERA_PREBUILT ZXING_CORE_3.5.3_JAR" >&2
    exit 2
fi

android=$(realpath "$1")
camera_apk=$(realpath "$2")
zxing=$(realpath "$3")
repo=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
sdk="$android/prebuilts/sdk/current/public/android.jar"
jdk="$android/prebuilts/jdk/jdk21/linux-x86/bin"
extract="$android/prebuilts/extract-tools/common"
d8="$android/prebuilts/sdk/tools/linux/lib/d8.jar"

# ZXing is a compile-time reference. The rebuilt APK uses the classes it already ships.
expected_zxing=8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82
printf '%s  %s\n' "$expected_zxing" "$zxing" | sha256sum --check --status

scratch=$(mktemp -d)
trap 'find "$scratch" -depth -delete' EXIT
mkdir -p "$scratch/classes" "$scratch/dex"
"$jdk/javac" --release 11 -Xlint:all -Werror -cp "$sdk:$zxing" \
    -d "$scratch/classes" "$repo/qr/QrResultDialog.java"
"$jdk/jar" cf "$scratch/qr.jar" -C "$scratch/classes" .
"$jdk/java" -cp "$d8" com.android.tools.r8.D8 --min-api 29 --lib "$sdk" \
    --classpath "$zxing" --output "$scratch/dex" "$scratch/qr.jar"
"$jdk/java" -jar "$extract/smali/baksmali.jar" disassemble --use-locals \
    --debug-info false -o "$scratch/generated" "$scratch/dex/classes.dex"

# Generate a patch against the existing QR dialog from patch 0007.
"$jdk/java" -jar "$extract/apktool/apktool.jar" d --no-res "$camera_apk" -o "$scratch/decoded"
git -C "$scratch/decoded" apply "$repo/patches/0007-Handle-QR-results-in-Camera.patch"
git -C "$scratch/decoded" init -q
target=smali_classes2/com/xiaomi/camera/qr
git -C "$scratch/decoded" add "$target/QrResultDialog.smali"
cp "$scratch/generated/com/xiaomi/camera/qr/"*.smali "$scratch/decoded/$target/"
git -C "$scratch/decoded" add -N "$target"
git -C "$scratch/decoded" diff --check
git -C "$scratch/decoded" diff -- "$target" > "$scratch/qr.patch"
test -s "$scratch/qr.patch"
cp "$scratch/qr.patch" "$repo/patches/0008-Handle-structured-QR-codes.patch"
