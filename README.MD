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
  <img src="kitsune/images/alpha7-modules-ru.png" width="32%" alt="Два модуля выбраны для отключения">
  <img src="kitsune/images/alpha7-card-ru.png" width="32%" alt="Карточка Shizuku со сроком доступа и историей Canta">
  <img src="kitsune/images/alpha7-backup-ru.png" width="32%" alt="Сравнение версий модулей перед восстановлением настроек">
</p>

## Возможности

| Раздел | Что можно сделать |
|---|---|
| **Главная** | Сверить версии менеджера и Magisk, прочитать **Что нового**, продолжить загрузку APK или открыть диагностику через карточку **Устройство**. |
| **[Shizuku](kitsune/PACKAGES.md)** | Запустить службу через ADB или Magisk. Нажать на приложение, чтобы увидеть оставшееся время, отозвать доступ или открыть его историю. |
| **[Модули](kitsune/STATUS.md#совместимость-модулей)** | Изучить ZIP без root. С активным Magisk можно проверить конфликты, установить модуль, отключить выбранные модули и сверить изменения после перезагрузки. |
| **Superuser** | Выдать root-доступ на несколько минут или до отзыва. Для подтверждения можно включить биометрию или проверку кода блокировки экрана. |
| **Логи** | Отобрать записи по тексту, уровню и времени. Проверить количество перед выгрузкой. Без Magisk виден журнал процесса Kitsune. |
| **Настройки** | Найти пункт по названию или описанию, сверить резервную копию, сохранить отчёт диагностики и настроить [уведомления об обновлениях](kitsune/UPDATES.md). |

## С чего начать

1. Создайте виртуальное устройство Android (AVD) и сохраните его чистую копию. Менеджер работает на Android 7 и новее.
2. В разделе [Releases](https://github.com/ghostoftheeleven/KitsuneMask/releases) выберите выпуск, скачайте APK и `SHA256SUMS`. [Проверьте файл](#проверка-apk) перед установкой.
3. Установите APK на эмулятор. Shizuku можно запустить через ADB на штатном образе. Для root и установки модулей подготовьте [копию ramdisk с Magisk](kitsune/AVD.md#установка-в-чистый-avd).

<details>
<summary><strong>Как запустить Shizuku по Wi-Fi</strong></summary>

Для этого способа нужны Android 11 или новее и профиль владельца. Подключитесь к доверенной сети Wi-Fi и включите режим разработчика.

1. Откройте **Shizuku → Служба**. Выполните действие под статусом службы: подключитесь к Wi-Fi, разрешите уведомления и доступ к локальной сети, если Android их запросит, или начните запуск.
2. В открывшихся параметрах разработчика включите **Беспроводную отладку** и выберите сопряжение по коду.
3. Оставьте окно с кодом открытым. Нажмите **Ввести код** в уведомлении **Код сопряжения Shizuku** и отправьте шесть цифр. Если баннер не появился, опустите шторку и разверните уведомление. Важность канала можно проверить в **Shizuku → ⓘ**.

При следующем запуске нажмите **Запустить по Wi-Fi**. Если отладка включена и Android по-прежнему доверяет Kitsune, служба запустится без перехода в настройки и нового кода. После обрыва вернитесь в сеть и выполните действие под статусом службы. Чтобы заново выполнить сопряжение, нажмите **Ещё → Ввести новый код**. [Подробная инструкция](kitsune/PACKAGES.md#запуск-по-wi-fi).

Значок **ⓘ** в разделе **Shizuku** открывает диагностику подключения. Для быстрого запуска добавьте [плитку Shizuku](kitsune/PACKAGES.md#плитка-быстрых-настроек). На Android 13 и новее доступна кнопка **Добавить плитку**.

</details>

<details>
<summary><strong>Как проверить ZIP до установки</strong></summary>

Без root откройте **Модули → Проверка ZIP → Выбрать ZIP**. С активным Magisk на вкладке **Установленные** (при крупном шрифте — **Список**) нажмите **Выбрать ZIP** или **+**. В окне просмотра проверьте автора, версию, размер и предупреждения.

Проверка не запускает скрипты. Совпадения путей и идентификаторов подсказывают, какие модули могут конфликтовать. Даже при отсутствии предупреждений безопасность и совместимость архива не гарантированы. [Что проверяет Kitsune](kitsune/STATUS.md#проверка-zip-и-установка).

</details>

<details>
<summary><strong>Как перенести настройки и сохранить отчёт</strong></summary>

1. В **Настройки → Резервное копирование** нажмите **Сохранить копию**. JSON-файл содержит язык, оформление и настройку проверки обновлений при запуске. При активном Magisk в него также входит список модулей с версиями.
2. Нажмите **Открыть копию**, отметьте нужные настройки и выберите **Применить выбранное**. Если оба списка прочитаны, вы увидите отличия версий и модули только в копии или только на устройстве. При недоступном Magisk настройки можно восстановить отдельно. Модули и разрешения не меняются. Ключи сопряжения, журналы и история в файл не входят.
3. Для отчёта об ошибке откройте **Настройки → Диагностика** и нажмите **Сохранить отчёт**. Текущие разрешения Shizuku и последняя запись истории показаны отдельно. Названия приложений, сетевые адреса, команды и содержимое логов в файл не входят.

</details>

<details>
<summary><strong>Обновление с сохранением настроек</strong></summary>

В карточке **Обновления** нажмите **Проверить** → **Скачать APK** → **Установить**. Подтвердите обновление в Android. Не удаляйте приложение и не очищайте его данные.

В **Настройки → Обновления** можно включить **Проверять при запуске** и **Уведомления об обновлениях** независимо друг от друга. Там же доступна **История обновлений**. В Alpha 7 после перезапуска сохранённая часть APK появляется на главной. Нажмите **Продолжить**, чтобы проверить выпуск и скачать остаток.

Обновляется только менеджер. [Системная часть Magisk](kitsune/AVD.md#обновление-поверх-предыдущей-сборки) обновляется отдельно. Если Shizuku остановится, запустите службу снова. При предупреждении о старой версии выберите **Перезапустить**. После остановки службы доступ приложениям нужно выдать заново.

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

- [Результаты тестов](kitsune/QA.md) · [План Alpha 8](kitsune/PLAN-ALPHA-8.md) · [Совместимость](kitsune/STATUS.md) · [Обновление базы Magisk](kitsune/UPSTREAM.md)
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
