# Сборка и проверки

Для разработки используйте Git 2.38+, Python 3.10+, JDK 25, Android SDK Platform 37.1 и Build Tools 37.0.0. Укажите `ANDROID_HOME` и `JAVA_HOME`. Разместите SDK и ONDK в путях без пробелов. Подробнее о системных зависимостях написано в [документации исходного Magisk](../docs/build.md).

## Локальная сборка

```sh
git clone --branch main --recurse-submodules https://github.com/ghostoftheeleven/KitsuneMask.git
cd KitsuneMask
python3 -B kitsune/upstream.py
python3 -B -m unittest discover -s kitsune -v
./build.py ndk
./build.py native
./build.py app
export PATH="$ANDROID_HOME/build-tools/37.0.0:$PATH"
scripts/env.py python3 -B kitsune/verify_apk.py
(cd app && ../scripts/env.py ./gradlew :apk:testDebugUnitTest :apk:lintDebug :core:lintDebug :bridge:testDebugUnitTest :bridge:lintDebug)
```

Результат — `out/app-debug.apk`. Сборка для разработки использует отладочный сертификат, поэтому для её тестирования нужен отдельный AVD. После смены ветки синхронизируйте подмодули через `git submodule sync --recursive` и `git submodule update --init --recursive`.

Скрипт `build.py` сам подготавливает окружение. Запускайте отдельные инструменты Android и Rust через `scripts/env.py`. При работе с нативной частью сначала запустите `./build.py gen` для генерации заголовков и связок, а затем `./build.py clippy -d` для статических проверок. Используйте [отдельный эмулятор](AVD.md) для проверки жизненного цикла установки.

## Выпуск

Ключи и конфигурацию подписи храните вне репозитория и резервируйте в защищённом хранилище. Конфигурация следует [образцу](../config.prop.sample). Явно задайте `version`, чтобы системная часть, менеджер и метаданные ZIP имели одно имя версии, например `31.1-kitsune.alpha.9`. Измените ревизию по [правилам версий](UPSTREAM.md). Оставьте все ABI. При сборке укажите один и тот же приватный конфигурационный файл для обеих команд.

```sh
./build.py -r -c "$KIT_CONFIG" native
./build.py -r -c "$KIT_CONFIG" app
scripts/env.py python3 -B kitsune/verify_apk.py out/app-release.apk --expected-cert "$KIT_CERT_SHA256"
```

Здесь `KIT_CONFIG` указывает на локальный файл, а `KIT_CERT_SHA256` содержит заранее известный публичный отпечаток сертификата. Не сохраняйте конфигурацию в артефактах CI. При изменении идентификатора приложения, имени версии, сертификата или нативных исходников пересоберите обе части.

Проверка APK сверяет Android-пакет, название и коды версий, подпись, ZIP-метаданные, ELF-заголовки семи библиотек на каждом ABI и встроенный сертификат релизного ядра. Перед созданием тега проверьте именно публикуемые байты на AVD, обновите [release.json](release.json) и [отчёт](QA.md), повторите проверку с `--published`. Выпуск должен содержать проверенный APK и `SHA256SUMS`. Автоматическая сборка GitHub Actions проверяет debug-вариант без ключа выпуска.

### Совместимость с проверкой обновлений

Для Alpha 9 используйте тег `v31.1-kitsune.alpha.9`, файл `Kitsune-Mask-31.1-alpha.9.apk` и Android `versionCode` **3110009**. Для обновления поверх Alpha 8 сохраните пакет и ключ подписи предыдущего выпуска. Перед публикацией сравните отпечатки сертификатов обоих APK и проверьте обновление без удаления приложения. В теге должны быть зафиксированы следующие свойства [app/gradle.properties](../app/gradle.properties).

```properties
magisk.applicationId=dev.kitsunemask.manager
magisk.versionCode=31100
magisk.kitsuneRevision=9
```

[Менеджер](UPDATES.md) читает эти данные из тега выпуска. Разместите в GitHub Releases один APK с ожидаемым именем и размером не более 128 МиБ. Сверьте его размер и поле `digest` в ответе API GitHub с размером и SHA-256 проверенного файла. Отсутствие SHA-256 блокирует установку из приложения. Передача APK установщику Android требует совпадения сертификата с установленной версией и [отпечатком проекта](../app/core/src/main/java/com/topjohnwu/magisk/core/update/ManagerRelease.kt).

## Архив исходников

Вложенный в выпуск архив включает подмодули. Для его повторной сборки из рекурсивного клона выполните следующие команды.

```sh
OUT="$(mktemp -d)"
scripts/env.py python3 -B kitsune/source_archive.py --ref v31.1-kitsune.alpha.9 "$OUT"
```

Для подготовки нового выпуска укажите коммит, проверенный в CI. По умолчанию используется `HEAD`. Утилита читает содержимое и права файлов из объектов Git, включая закреплённые в дереве версии подмодулей. Она не включает незакоммиченные файлы, не переключает ветки, не скачивает зависимости и не заменяет существующий архив. Сравнивайте SHA-256 в одинаковом окружении Python и zlib. В другом окружении сжатие может дать другие байты.

Для сборки из распакованного архива начните с тестов Python и `./build.py ndk` в его корне. Команды `git submodule`, проверка истории `upstream.py` и повторный экспорт требуют полноценного клона.
