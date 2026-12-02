# Plugging the Deezer module into Mochy

Checked against realidkroo/mochy-music `fda4661` (2026-11-29), `MODULE_API_VERSION = 3`. The copy in
windex-paster/GeneMusic has the same `:modules:api` and the same guard.

## Why Mochy needs a change

The module decrypts Deezer's file and hands Mochy a `file://` URI inside its own folder. Two things
in Mochy stand in the way:

| Where | What it does | Effect on this module | Handled by |
| --- | --- | --- | --- |
| `ModuleUrlGuard.sanitizeStream` (called in `SourceModules.route` and `MusicService.resolveWith`) | accepts only `http`/`https` stream URLs | the `file://` stream is skipped, the song goes to the next source | `docs/mochy-app.patch` |
| `ModuleUrlGuard.executeSandboxed` (`ModuleHost.http`) | caps one response at 10 MB | a whole FLAC (~30–40 MB) or long MP3 320 would fail | the module: Range pieces of 9.4 MB |
| `SourceModules` | gives a module 12 s per song | a large FLAC on a slow line may not be ready in time; Mochy moves on, the file is cached when the download finishes and plays from cache next time | not solved; pick MP3 320 on slow networks |
| `ModulesViewModel.checkPlayback` (the module page's test button) | plays through an http-only data source | the test button's "Play" step will fail for a `file://` stream even when real playback works | not changed |

## The patch (`docs/mochy-app.patch`)

- `settings.gradle.kts`: `include(":modules:deezer")`; `app/build.gradle.kts`: `implementation(project(":modules:deezer"))`.
- `ModuleRegistry.load()`: `DeezerModule()` in the built-in list and `DeezerModule.Id` in `BuiltInIds`;
  sets `ModuleUrlGuard.moduleDataRoot = files/module_data` (the folder `folderFor()` already uses).
- `ModuleUrlGuard`: new `ownModuleFile(url, moduleId)`; `sanitizeStream(stream, moduleId)` lets a
  `file:///` stream through only when the canonical path is an existing file inside
  `module_data/<safeSegment(moduleId)>/`. Other modules' folders, `..` tricks and files without a
  module id stay blocked; headers and DRM are dropped for a local file.
- `SourceModules.route` and `MusicService.resolveWith` pass the module id.

Playing a `file://` media item is a path Mochy already has (local songs; `LocalBypassDataSource`
sends `file`/`content` to the local data source), so no player change is needed. That part has not
been run.

## What was and wasn't checked

- Module: compiled against Mochy's real `:modules:api` (`fda4661`) with Kotlin 2.3.10, Gradle
  9.3.1, JDK 21; 25 unit tests pass against a fake Deezer.
- Patch: applies cleanly (`git apply --check`) to `fda4661`. The patched `ModuleUrlGuard.kt` (with
  `ModuleSanitizer.kt` and `SecretGuard.kt`) was compiled on the JVM with okhttp 5.3.2 and a stand-in
  for Timber, and 6 tests of the new file rule pass. The rest of the patch (Gradle lines,
  `ModuleRegistry`, `SourceModules`, `MusicService`) was **not compiled**: the Android app build
  was not run.
- Against the real Deezer, without an account (2026-12-02): `api.deezer.com/search` and
  `track/isrc:` answers parse into the module's models and the right track (3135556) is found;
  `deezer.getUserData` with an invalid ARL answers as a guest (USER_ID 0, `checkForm` and
  `SESSION_ID` present) and the module reports the ARL as expired, through its own code and a real
  HTTP host.
- Not checked at all: a real Deezer account (no ARL was available), the real gw-light/media API
  answers, decryption of a real Deezer file, playback on a phone.
