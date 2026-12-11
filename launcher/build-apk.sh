#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 2 ]]; then
    echo "Usage: $0 /path/to/android-arm64-minio /path/to/output.apk" >&2
    exit 2
fi

: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
: "${ANDROID_JAR:?Set ANDROID_JAR to the Android API 35 android.jar}"
: "${ANDROID_BUILD_TOOLS:?Set ANDROID_BUILD_TOOLS to the Android 35 build-tools directory}"
: "${MINIO_APK_KEYSTORE:?Set MINIO_APK_KEYSTORE to the local signing keystore}"
: "${MINIO_APK_KEY_PASS_FILE:?Set MINIO_APK_KEY_PASS_FILE to the keystore password file}"

launcher="$(cd "$(dirname "$0")" && pwd)"
engine="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
out="$(cd "$(dirname "$2")" && pwd)/$(basename "$2")"
scratch="$(mktemp -d "${TMPDIR:-/tmp}/minio-apk.XXXXXXXX")"
trap 'rm -rf -- "$scratch"' EXIT
export JAVA_HOME

mkdir -p "$scratch/classes" "$scratch/dex" "$scratch/payload/lib/arm64-v8a"
password_b64=
if [[ -n "${MINIO_DEFAULT_PASSWORD_FILE:-}" ]]; then
    password="$(<"$MINIO_DEFAULT_PASSWORD_FILE")"
    if [[ "${#password}" -lt 8 || "$password" == *$'\n'* || "$password" == *$'\r'* ]]; then
        echo "The default password file must contain one line with at least 8 characters." >&2
        exit 2
    fi
    password_b64="$(printf '%s' "$password" | base64 | tr -d '\r\n')"
    unset password
fi
cat > "$scratch/BuildDefaults.java" <<EOF
package local.minio.android;

final class BuildDefaults {
    static final String PASSWORD_B64 = "$password_b64";
}
EOF
"$JAVA_HOME/bin/javac" --release 8 -classpath "$ANDROID_JAR" \
    -d "$scratch/classes" "$scratch/BuildDefaults.java" "$launcher"/java/local/minio/android/*.java
"$JAVA_HOME/bin/jar" cf "$scratch/classes.jar" -C "$scratch/classes" .
"$ANDROID_BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 28 \
    --output "$scratch/dex" "$scratch/classes.jar"
"$ANDROID_BUILD_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest "$launcher/AndroidManifest.xml" \
    -o "$scratch/raw.apk"
cp "$scratch/dex/classes.dex" "$scratch/payload/"
cp "$engine" "$scratch/payload/lib/arm64-v8a/libminio.so"
(
    cd "$scratch/payload"
    zip -q -9 "$scratch/raw.apk" classes.dex lib/arm64-v8a/libminio.so
)
"$ANDROID_BUILD_TOOLS/zipalign" -f 4 "$scratch/raw.apk" "$scratch/aligned.apk"
"$ANDROID_BUILD_TOOLS/apksigner" sign --ks "$MINIO_APK_KEYSTORE" --ks-key-alias minio-android \
    --ks-pass "file:$MINIO_APK_KEY_PASS_FILE" --v4-signing-enabled false \
    --out "$out" "$scratch/aligned.apk"
"$ANDROID_BUILD_TOOLS/apksigner" verify --verbose "$out"
