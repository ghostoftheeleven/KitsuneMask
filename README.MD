<h1 align="center">
  <img src="kitsune/images/banner.svg" width="100%" alt="Kitsune Mask">
</h1>

<p align="center">
  <strong>Менеджер для Android на базе Magisk со встроенной службой Shizuku</strong>
</p>

<p align="center">
  <a href="https://github.com/ghostoftheeleven/KitsuneMask/releases"><strong>Скачать&nbsp;APK</strong></a>&emsp;<a href="kitsune/AVD.md">Установка&nbsp;и&nbsp;откат</a>
  &emsp;<a href="CHANGELOG.md">Что&nbsp;нового</a>&emsp;<a href="kitsune/README.en.md">English</a>
</p>

> [!WARNING]
> **Используйте отдельный эмулятор Android с резервной копией.** Установка и восстановление на телефонах не проверены. Не прошивайте эту сборку.

<p align="center">
  <img src="kitsune/images/front-ru.png" width="32%" alt="Раздел Shizuku в Kitsune Mask">
  <img src="kitsune/images/theme-ru.png" width="32%" alt="Выбор цветовой темы в тёмном режиме">
  <img src="kitsune/images/zip-ru.png" width="32%" alt="Результат проверки ZIP-модуля без установки">
</p>

## Возможности

- **[Shizuku](kitsune/PACKAGES.md).** Запускайте службу через ADB без root или через Magisk. На вкладке **Служба** можно выдать и отозвать доступ, а в **Истории** — посмотреть запросы и решения.
- **Логи.** Ищите записи и сохраняйте результаты поиска в файл. Без Magisk видны записи текущего процесса Kitsune. Очистка скрывает их в приложении и сохраняет системный журнал Android.
- **Superuser.** Выдавайте root-доступ на несколько минут или до отзыва. Для подтверждения можно включить биометрию или проверку кода блокировки экрана.
- **[Модули](kitsune/STATUS.md#совместимость-модулей).** Проверьте структуру ZIP до установки. Kitsune распознаёт ресурсы старых модулей в `root/`. Проверка структуры не гарантирует безопасность модуля.

## С чего начать

1. Создайте виртуальное устройство Android (AVD) и сохраните его чистую копию. Менеджер работает на Android 7 и новее.
2. В разделе [Releases](https://github.com/ghostoftheeleven/KitsuneMask/releases) выберите выпуск, скачайте APK и `SHA256SUMS`. [Проверьте файл](#проверка-apk) перед установкой.
3. Установите APK на эмулятор. Shizuku можно запустить через ADB на штатном образе. Для root и модулей подготовьте [копию ramdisk с Magisk](kitsune/AVD.md#установка-в-чистый-avd).

<details>
<summary><strong>Как запустить Shizuku по Wi-Fi</strong></summary>

Для этого способа нужны Android 11 или новее и профиль владельца. Подключитесь к доверенной сети Wi-Fi и включите режим разработчика.

1. Откройте **Shizuku → Служба** и нажмите **Запустить по Wi-Fi**. Разрешите уведомления и доступ к локальной сети, если Android его запросит.
2. В открывшихся параметрах разработчика включите **Беспроводную отладку** и выберите сопряжение по коду.
3. Оставьте окно с кодом открытым. Когда Kitsune найдёт службу, разверните уведомление, нажмите **Ввести код** и отправьте шесть цифр.

При следующем запуске снова нажмите **Запустить по Wi-Fi**. Если отладка включена и Android по-прежнему доверяет Kitsune, служба запустится без перехода в настройки и нового кода. Если автопоиск недоступен, откройте **Ещё** и следуйте [инструкции по ручному подключению](kitsune/PACKAGES.md#запуск-по-wi-fi).

</details>

<details>
<summary><strong>Обновление с сохранением настроек</strong></summary>

В карточке **Обновления** нажмите **Проверить** → **Скачать APK** → **Установить**. Подтвердите обновление в Android. Не удаляйте приложение и не очищайте его данные.

Обновляется только менеджер. [Системная часть Magisk](kitsune/AVD.md#обновление-поверх-предыдущей-сборки) обновляется отдельно. Если Shizuku остановится, запустите службу снова и выдайте приложениям разрешения. Они хранятся в памяти службы.

Переход поверх оригинального Kitsune Mask, официального Magisk или отладочной сборки не поддерживается. У [Phone preview](kitsune/PHONE.md) отдельный пакет для диагностики. [Подробнее об обновлениях](kitsune/UPDATES.md).

</details>

## Проверка APK

В каталоге с APK и `SHA256SUMS` выполните команду и убедитесь, что напротив **имени APK** стоит `OK`.

```sh
sha256sum --ignore-missing -c SHA256SUMS
```

<details>
<summary><strong>Подпись и полная проверка пакета</strong></summary>

Пакет менеджера — `dev.kitsunemask.manager`. Сверьте SHA-256 сертификата подписи с отпечатком проекта.

```text
2f585dabbf4a2f5e7b61a6b6c60b03a9d2d4d65c97b223a5fdc177ea5906917f
```

Используйте доверенную копию исходников **из тега скачанного выпуска**. Добавьте Python, JDK и утилиты `aapt2` и `apksigner` из Android SDK Build Tools в `PATH`. Укажите путь к файлу в переменной `APK` и запустите проверку из корня репозитория.

```sh
python3 -B kitsune/verify_apk.py --published "$APK"
```

Скрипт сверит размер, контрольную сумму и сертификат с [данными выпуска](kitsune/release.json), проверит пакет, версии и нативные библиотеки для четырёх архитектур. Собирать приложение не требуется.

</details>

## Разработка

[![Сборка и тесты](https://github.com/ghostoftheeleven/KitsuneMask/actions/workflows/kitsune.yml/badge.svg?branch=main)](https://github.com/ghostoftheeleven/KitsuneMask/actions/workflows/kitsune.yml)

Для [локальной сборки](kitsune/BUILD.md) клонируйте `main` с подмодулями. Для воспроизведения выпуска используйте его тег или [архив исходников](kitsune/BUILD.md#архив-исходников).

- [Результаты тестов](kitsune/QA.md) · [Совместимость](kitsune/STATUS.md) · [Обновление базы Magisk](kitsune/UPSTREAM.md)
- [Участие в проекте](CONTRIBUTING.md) · [Сообщить об ошибке](https://github.com/ghostoftheeleven/KitsuneMask/issues/new/choose) · [Сообщить об уязвимости приватно](SECURITY.md)

---

Независимое продолжение [Kitsune Mask от HuskyDG](https://github.com/DamnVinhHung/Magisk/tree/1eecd4b8223a6ccae4006ec2267a44c95b62ecae) на базе [Magisk от topjohnwu](https://github.com/topjohnwu/Magisk). Спасибо участникам обоих проектов за код, темы и [значок лисы](https://github.com/DamnVinhHung/Magisk/blob/1eecd4b8223a6ccae4006ec2267a44c95b62ecae/app/src/main/res/drawable/ic_magisk.xml).

[GNU GPL версии 3 или новее](LICENSE) · [Сторонние компоненты](kitsune/THIRD_PARTY.md)

<details>
<summary>Уведомление о лицензии Magisk</summary>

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

</details>
