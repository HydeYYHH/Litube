# Contributing to Litube

Use **JDK 21** and the **Android SDK** setup described in the [README](README.md). Gradle resolves the pinned MediaServiceCore dependency from JitPack by default; pass `-PmscProjectDir=../MediaServiceCore` when testing local MediaServiceCore changes alongside Litube.

## Project Layout

- Feature packages (`home`, `search`, `watch`, `channel`, `playlist`, `shorts`, `subscriptions`, `library`, `post`, `explore`, `music`, `downloader`, `cast`) separate `domain`, `data`, and `presentation` layers where practical. Keep response parsing out of UI composables and Android views out of repositories.
- Shared request admission, session routing, and caching live in `app/src/main/java/com/hhst/youtubelite/data/media/`.
- Local UI fixture implementations live under `app/src/debug/` behind `FixtureCatalog` so release builds do not ship debug fixture datasets.

## Code Style

- Match surrounding Kotlin and Jetpack Compose conventions, using explicit imports and immutable UI state models.
- Keep comments focused on *why* a non-obvious constraint or compatibility branch exists rather than narrating obvious control flow.
- Keep commits scoped to one cohesive change and avoid unrelated formatting sweeps.

## Verification

Run the standard unit tests, lint checks, and test APK compilation before opening a pull request:

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:compileDebugAndroidTestKotlin
```

For changes affecting release shrinking, R8 keep rules, or manifest/build configuration, run the release and minified verification tasks from [the Android workflow](.github/workflows/android.yml):

```sh
./gradlew :app:lintVitalRelease :app:assembleRelease
./gradlew :app:assembleMinifiedDebug :app:assembleAndroidTest -PandroidTestBuildType=minifiedDebug
```

Instrumentation tests use offline local fixtures by default. Tests that require live network access or an attached hardware/software receiver are opt-in via instrumentation runner arguments (such as `-e network 1`).

Core stream extraction and InnerTube protocol changes belong in [MediaServiceCore](https://github.com/HydeYYHH/MediaServiceCore) first, then pinned in `gradle/libs.versions.toml` after publishing a release.
