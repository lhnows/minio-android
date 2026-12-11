# MinIO Android build

Upstream commit: `7aac2a2c5b7c882e68c1ce017d8256be2feea27f`.

The Android integration was assembled and modified in December 2026. The
upstream changes are published as [one patch](patches/minio-android.patch).

The APK packages the original Go service as an `android/arm64` executable in
`lib/arm64-v8a/libminio.so`. The Android launcher starts and stops that
executable as a foreground service. `upstream/cmd/net.go` reads IP addresses
supplied by the launcher on Android, where app processes cannot enumerate
network interfaces with the Linux API.

On Android, MinIO opens files without `O_NOATIME` so it can read shared and
removable storage files owned by the system. On Android 11 or later, the
launcher can run against shared storage or a mounted removable volume after
the user grants all-files access. The launcher uses a dedicated
`MinIO-Android` directory and never copies objects when changing locations.

The launcher runs the server as a sticky foreground service with a partial
wake lock. An explicit start allows restoration after the device/profile
unlocks following a boot. Stopping from the app or its notification clears
that request. The battery optimization exemption is granted by the user
through Android settings. The APK currently targets API 34.

## Prerequisites

Install Git, Go 1.26.12, JDK 17 or 21, the Android SDK API 35 platform, and
Android SDK Build Tools 35. The APK script uses Bash, `zip`, and `base64`.

## Build the engine

```sh
./build-engine.sh
```

The script fetches the pinned upstream revision, applies the Android patch,
and builds `minio-android-arm64`.

## Sign and package

Create a PKCS#12 signing key with the alias `minio-android` and keep the key
and password file outside this repository. Reuse the same key to install
updates over a previous build.

```sh
keytool -genkeypair -alias minio-android -keyalg RSA -keysize 3072 \
  -validity 3650 -storetype PKCS12 -keystore "$HOME/minio-android.p12"

export JAVA_HOME=/path/to/jdk
export ANDROID_JAR=/path/to/android-sdk/platforms/android-35/android.jar
export ANDROID_BUILD_TOOLS=/path/to/android-sdk/build-tools/35.0.0
export MINIO_APK_KEYSTORE="$HOME/minio-android.p12"
export MINIO_APK_KEY_PASS_FILE=/path/to/private/signing-password-file
./launcher/build-apk.sh ./minio-android-arm64 ./MinIO-Android.apk
```

Put the password from `keytool` on one line in the file referenced by
`MINIO_APK_KEY_PASS_FILE`. The build script verifies the signed APK.

The app generates a random password for each installation by default. For a
private build with a fixed password, set `MINIO_DEFAULT_PASSWORD_FILE` to a
local file containing one line of at least eight characters before packaging.
That password is embedded in the resulting APK. Use the random default when
distributing an APK.
