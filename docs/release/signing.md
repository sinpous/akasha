# APK signing

Akasha builds installable APKs directly through Gradle:

```bash
./gradlew :app:assembleDebug :app:assembleRelease
```

Without release credentials, `assembleRelease` uses the standard Android debug
keystore from the current user's home directory. The resulting
`app/build/outputs/apk/release/app-release.apk` is a minified, installable test
artifact. It is not suitable for store publication or production updates.

For a production release, provide all four values through environment variables:

```bash
export AKASHA_RELEASE_STORE_FILE=/absolute/path/to/akasha-release.jks
export AKASHA_RELEASE_STORE_PASSWORD=...
export AKASHA_RELEASE_KEY_ALIAS=...
export AKASHA_RELEASE_KEY_PASSWORD=...
./gradlew :app:assembleRelease :app:bundleRelease
```

The equivalent user-level Gradle properties are
`akashaReleaseStoreFile`, `akashaReleaseStorePassword`,
`akashaReleaseKeyAlias`, and `akashaReleaseKeyPassword`. Keep them in
`~/.gradle/gradle.properties`, never in this repository. A partially configured
set fails the build instead of silently choosing the wrong signer.

Verify the final APK before installation:

```bash
$ANDROID_HOME/build-tools/35.0.0/apksigner verify --verbose \
  app/build/outputs/apk/release/app-release.apk
```

Android only permits an update when the installed application and replacement
APK use the same signing certificate. Uninstall an older test build before
switching certificates. Use Gradle's signed output directly; repacking or
signing the unsigned intermediate with an archive utility can corrupt the APK.
