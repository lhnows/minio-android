# MinIO for Android

An unofficial Android launcher for [MinIO Community Edition](https://github.com/minio/minio). It runs an S3-compatible server on an ARM64 phone, with an Android UI for starting the service, selecting a data directory, and opening the web console.

- Android 9 or newer. Shared storage and removable drives require Android 11 or newer and Android's all-files permission.
- The S3 API listens on port `9000`. The web console listens on port `9001`.
- The default user is `minioadmin`. The app generates a password on first use. Tap **显示密码** to reveal it.
- The server runs as a foreground service. The app can request a battery optimization exemption for use with the screen off.

The app interface is in Chinese. Tap **启动 MinIO** to start the server, **存储位置** to change storage while stopped, and **打开网页控制台** to open the console. Each storage location has its own buckets and objects.

## Build

See [BUILD.md](BUILD.md) for the ARM64 build and signing steps.

## License

The Android launcher and modifications are licensed under [GNU AGPL v3](LICENSE). MinIO Community Edition is Copyright MinIO, Inc. The [NOTICE](NOTICE) file preserves upstream attribution. The build uses upstream commit [`7aac2a2`](https://github.com/minio/minio/commit/7aac2a2c5b7c882e68c1ce017d8256be2feea27f) with the [Android compatibility patch](patches/minio-android.patch).
