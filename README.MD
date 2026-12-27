<img src="kitsune/images/kitsune.svg" alt="" width="96" align="right">

# Kitsune Mask

[![Сборка и тесты](https://github.com/ghostoftheeleven/KitsuneMask/actions/workflows/kitsune.yml/badge.svg?branch=main)](https://github.com/ghostoftheeleven/KitsuneMask/actions/workflows/kitsune.yml)
[![Magisk 31.1](https://img.shields.io/badge/Magisk-31.1-00897b)](https://github.com/topjohnwu/Magisk/releases/tag/v31.1)
[![GPL v3+](https://img.shields.io/badge/license-GPL--3.0%2B-364153)](LICENSE)
[English](kitsune/README.en.md)

**Kitsune Mask 31.1 · Alpha 2** — независимое продолжение [Kitsune Mask от HuskyDG](https://github.com/DamnVinhHung/Magisk/tree/1eecd4b8223a6ccae4006ec2267a44c95b62ecae) на базе чистого [Magisk v31.1](https://github.com/topjohnwu/Magisk/releases/tag/v31.1). Менеджер поддерживает темы Kitsune, временные права и подтверждение действий. Системная часть умеет загружать статические ресурсы некоторых старых модулей из каталога `root/`.

**[Скачать Alpha 2 и SHA256SUMS](https://github.com/ghostoftheeleven/KitsuneMask/releases/tag/v31.1-kitsune.alpha.2)** · [Установка и откат](kitsune/AVD.md) · [Результаты тестов](kitsune/QA.md) · [История версий](CHANGELOG.md)

> [!WARNING]
> Для тестирования используйте отдельное виртуальное устройство Android SDK с чистой резервной копией. На телефонах установка и восстановление не проверены. Не прошивайте эту сборку. Переход с Kitsune 27001 и оригинального Magisk поверх существующей установки не поддерживается.

<p align="center">
  <img src="kitsune/images/updater-ru.png" alt="Проверка обновлений менеджера на Android 16" width="29%">
  <img src="kitsune/images/guide-ru.png" alt="Настройка эмулятора в светлой теме на Android 16" width="32%">
  <img src="kitsune/images/timeout-ru.png" alt="Настройка времени на подтверждение доступа" width="29%">
</p>

## Обновление менеджера

**Переход с Alpha 1 выполняется вручную.** Скачайте и [проверьте APK](#проверка-apk) Alpha 2, затем установите его поверх предыдущего менеджера. Для обновления системной части эмулятора отдельно подготовьте [ramdisk той же версии](kitsune/AVD.md#обновление-поверх-предыдущей-сборки).

В Alpha 2 на главном экране нажмите **«Проверить обновления»**. Kitsune ищет выпуски этого репозитория на GitHub, включая предварительные. По желанию включите **«Проверять при запуске»**. Когда появится новая версия, нажмите **«Скачать APK»**. Менеджер сверит размер, SHA-256, имя пакета, версию и сертификат. Нажмите **«Установить обновление»** и подтвердите установку в Android. [Как работает проверка](kitsune/UPDATES.md).

## Возможности Alpha 2

- **Временный доступ.** В Superuser доступны сроки 1, 5, 10, 20, 30 и 60 минут или до отзыва. Подтверждение автоматически закрывается через 10–60 секунд. Чтобы выдать права, менеджер проверяет, что UID принадлежит одному приложению.
- **[Доступ приложений](kitsune/PACKAGES.md).** Без отдельной установки Shizuku можно подключить Canta 4.1.0 для удаления пользовательских приложений или Install with Options 0.9.2 для установки и обновления APK. Выберите режим ADB с компьютера или Root через работающий Magisk. Разрешение действует пять минут для одного приложения. Карточка доступна с Android 9 в основном профиле.
- **Проверка решений.** Настраиваются блокировка экрана или сильная биометрия. Без правила запрос отклоняется. По желанию владелец получает уведомление для проверки доступа.
- **Отзыв после обновлений.** Включите проверку изменившихся приложений при запуске и возврате в менеджер. Пока менеджер закрыт, прежнее правило ещё может действовать.
- **Модули.** Проверьте структуру ZIP до установки. Для старой структуры `root/` добавлена поддержка некоторых статических шрифтов, медиа, тем и обоев. Обычная структура Magisk имеет приоритет.
- **Интерфейс.** Доступны светлая и тёмная темы Kitsune, системные цвета и русская локализация. Менеджер предупреждает о несовпадении версии APK и ramdisk эмулятора.

[Подробное сравнение с оригиналом](kitsune/STATUS.md) объясняет ограничения. В частности, в Alpha 2 отсутствуют MagiskHide, попроцессный SuList, раннее монтирование и System Mode. Удаление системных приложений через Canta и произвольные флаги Install with Options недоступны. [Phone preview 02](kitsune/PHONE.md) — отдельное диагностическое приложение со своим пакетом. Установить Alpha 2 поверх него нельзя.

## Проверка APK

Скачайте `Kitsune-Mask-31.1-alpha.2.apk` и `SHA256SUMS` из одного выпуска. В каталоге загрузки выполните `sha256sum --ignore-missing -c SHA256SUMS` и убедитесь, что строка с именем APK завершается на `OK`. Публичный отпечаток сертификата APK по SHA-256 приведён ниже.

```text
2f585dabbf4a2f5e7b61a6b6c60b03a9d2d4d65c97b223a5fdc177ea5906917f
```

Для полной проверки используйте доверенную копию тега `v31.1-kitsune.alpha.2`, Python, JDK и Android SDK Build Tools 37.0.0. Запустите команды из корня репозитория. Собирать проект не требуется.

```sh
export PATH="$ANDROID_HOME/build-tools/37.0.0:$PATH"
python3 -B kitsune/verify_apk.py --published "$HOME/Downloads/Kitsune-Mask-31.1-alpha.2.apk"
```

Проверяются [размер и SHA-256](kitsune/release.json), подпись, пакет, версии и нативные компоненты для всех четырёх ABI. APK содержит `arm64-v8a`, `armeabi-v7a`, `x86` и `x86_64`. Объём проверок на AVD указан в [отчёте](kitsune/QA.md).

| Параметр | Значение |
|---|---|
| Пакет Android | `dev.kitsunemask.manager` |
| Менеджер | `31.1-kitsune.alpha.2` · `3110002` |
| Системная часть Magisk | `31.1-kitsune.alpha.2` · `31100` |
| Минимальная версия | Android 7.0 · API 24 |

## Разработка

Для разработки клонируйте ветку `main` с подмодулями. Для воспроизведения сборки используйте тег `v31.1-kitsune.alpha.2` или [архив исходников с подмодулями](kitsune/BUILD.md#архив-исходников).

[Сборка и тесты](kitsune/BUILD.md) · [Обновление вслед за Magisk](kitsune/UPSTREAM.md) · [Проверка копии старой базы](kitsune/MIGRATION.md) · [Как внести изменения](CONTRIBUTING.md)

Для воспроизводимой ошибки откройте [Issue](https://github.com/ghostoftheeleven/KitsuneMask/issues/new/choose). Об уязвимости сообщите [приватно](SECURITY.md). Исключите из отчётов пользовательские данные и ключи.

## Происхождение

Благодарим topjohnwu и участников [Magisk](https://github.com/topjohnwu/Magisk) за MagiskSU, MagiskBoot, Magisk Modules и Zygisk, а также HuskyDG и участников оригинального Kitsune Mask за [значок лисы](https://github.com/DamnVinhHung/Magisk/blob/1eecd4b8223a6ccae4006ec2267a44c95b62ecae/app/src/main/res/drawable/ic_magisk.xml), темы и идеи управления доступом. Это независимый проект сообщества. Каталог [docs](docs/) содержит документацию исходного Magisk. Для Alpha 2 используйте инструкции в [kitsune](kitsune/).

[GNU GPL версии 3 или новее](LICENSE). Программа распространяется без гарантий.

## License

    Magisk, including all git submodules are free software:
    you can redistribute it and/or modify it under the terms of the
    GNU General Public License as published by the Free Software Foundation,
    either version 3 of the License, or (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <http://www.gnu.org/licenses/>.
