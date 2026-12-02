# Установка модуля Deezer в GeneMusic (или в mochy-music)

Модуль ставится в форк Mochy одной командой. Проверено на `windex-paster/GeneMusic` (коммит
`3071023`) и на `realidkroo/mochy-music` (коммит `fda4661`).

## Быстро (Linux, macOS, Git Bash на Windows)

```sh
git clone https://github.com/windex-paster/test deezer-module
cd deezer-module
./install.sh /путь/к/GeneMusic
cd /путь/к/GeneMusic
./gradlew :modules:deezer:test :app:compileArm64FossDebugKotlin
```

`install.sh` сначала проверяет, что патч подходит (`git apply --check`), и только потом что-то
меняет. Если папка `modules/deezer` уже есть или патч уже применён, он останавливается и ничего
не трогает.

## Готовая сборка (скачать, ничего не собирая)

- **Release** [`v0.1.0-deezer`](https://github.com/windex-paster/test/releases/tag/v0.1.0-deezer):
  - `genemusic-3071023-deezer-arm64-foss-debug.apk`: GeneMusic `3071023` с модулем, debug-подпись, только arm64;
  - `mochy-deezer-module-v0.1.0.zip`: `modules/deezer/`, `docs/mochy-app.patch`, `install.sh`, `INSTALL.md`.
    Распакуй его и запусти `./install.sh /путь/к/GeneMusic`: скрипт сам возьмёт файлы из `modules/deezer/`;
  - `SHA256SUMS.txt`: контрольные суммы.
- **Actions**: workflow `Build GeneMusic + Deezer` (`.github/workflows/build-genemusic-deezer.yml`) запускается
  при push в `main` и вручную (Actions → Build GeneMusic + Deezer → Run workflow; там можно указать другую
  базу и коммит). Он клонирует `windex-paster/GeneMusic` (по умолчанию `3071023`), ставит модуль через
  `install.sh`, гоняет тесты и собирает APK. APK лежит в artifact `genemusic-deezer-arm64-foss-debug`
  на странице запуска. Debug-ключ каждый раз новый, поэтому APK из разных запусков не ставится поверх
  друг друга без удаления (данные приложения при этом сотрутся).

## Вручную (то же самое)

1. Создай папку `GeneMusic/modules/deezer/` и скопируй туда из этого репозитория
   `build.gradle.kts`, `pack.json` и папку `src/`. Остальное (`docs/`, `README.md`, `install.sh`)
   копировать не нужно.
2. Из корня GeneMusic выполни `git apply /путь/к/test/docs/mochy-app.patch`. Патч делает следующее:

   | Файл | Изменение |
   | --- | --- |
   | `settings.gradle.kts` | `include(":modules:deezer")` |
   | `app/build.gradle.kts` | `implementation(project(":modules:deezer"))` |
   | `ModuleRegistry.kt` | `DeezerModule()` во встроенных модулях, `DeezerModule.Id` в `BuiltInIds`, `ModuleUrlGuard.moduleDataRoot` |
   | `ModuleUrlGuard.kt` | `file://` пропускается, только если файл лежит в папке этого же модуля (`files/module_data/<id>/`) |
   | `SourceModules.kt`, `MusicService.kt` | передают id модуля в `sanitizeStream` |
   | `app/src/test/.../OwnModuleFileTest.kt` | 6 тестов этого правила |

3. Собери приложение, открой «Настройки → Модули → Deezer», вставь ARL (как его достать, написано в
   `README.md`), включи модуль и поставь его на нужное место в порядке источников.

## Что проверено (2 декабря 2026, Linux-песочница, JDK 21, Android SDK 37, NDK 27.0.12077973)

| Где | Команда | Результат |
| --- | --- | --- |
| GeneMusic `3071023` + `install`-шаги | `:modules:deezer:test` | 25 тестов, 0 падений |
| то же | `:app:compileArm64FossDebugKotlin :app:assembleArm64FossDebug` | BUILD SUCCESSFUL, `DeezerModule` есть в APK |
| то же | `:app:testArm64FossDebugUnitTest --tests "com.mochyy.mochymusic.modules.*"` | 64 теста, 0 падений |
| mochy-music `fda4661` + те же шаги | те же команды | сборка APK успешна. Из 64 тестов падает 1: `ModuleSecurityTest.safeModuleRoutesBlocksSensitiveAndAllowsSafeRoutes`. Он падает и на чистом `fda4661` без модуля, к Deezer отношения не имеет |

## Что НЕ проверено

- Вход с настоящим ARL и ответы Deezer для аккаунта с подпиской. ARL у меня не было.
- Расшифровка настоящего файла Deezer: тесты шифруют фикстуры по той же схеме.
- Воспроизведение на телефоне или в эмуляторе. В песочнице нет KVM, поэтому эмулятор не запустить, а APK собран, но не установлен.
- Release-сборка (R8) не запускалась, только debug.
- Кнопка теста на странице модуля проигрывает только http, поэтому её шаг «Play» для `file://`
  покажет ошибку, даже если обычное воспроизведение работает. Это код Mochy, я его не менял.
