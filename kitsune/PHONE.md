# Kitsune Mask · Phone preview 02

Сборка для проверки на смартфоне без прошивки. Имя пакета `dev.kitsunemask.phone`. Версия `31.1-kitsune.phone.2`, код `3110002`. Устанавливается и удаляется как обычное приложение. В сборке нет системного установщика, демона Magisk или стороннего менеджера Shizuku. Пакет независим от Alpha 1. Обновить Alpha 1 этим APK нельзя.

В Alpha 2 основного менеджера для эмулятора доступна отдельная функция [«Доступ приложений»](PACKAGES.md) для Canta и Install with Options.

**Граница совместимости.** Приложения, зависящие от [Shizuku API](https://github.com/RikkaApps/Shizuku-API#guide), не получают через эту версию Binder-сервис. Сопряжение Android позволяет самому Kitsune выполнить фиксированную диагностику. Оно не предоставляет другим приложениям полномочия ADB. На штатных сборках Android `user` [служба ADB использует UID shell](https://android.googlesource.com/platform/packages/modules/adb/+/HEAD/docs/dev/root.md). Также см. [объяснение авторов Shizuku](https://shizuku.rikka.app/guide/setup/) об ограничениях после перезагрузки.

### Проверка совместимости со сторонними приложениями

На Android 12 x86_64 в эмуляторе без установленного Shizuku после успешного сопряжения и получения отчёта проверены два клиента.

| Клиент | Проверка | Результат |
|---|---|---|
| [Canta 4.1.0](https://github.com/samolego/Canta/releases/tag/v4.1.0) | Выбран единственный тестовый пакет без кода. Нажата кнопка удаления. | Появилось «Shizuku Required». Пакет остался на месте. |
| [Install with Options 0.9.2](https://github.com/zacharee/InstallWithOptions/releases/tag/0.9.2) | Приложение запущено заново. | Появилось «Shizuku not Installed». Установка недоступна. |

[Canta](https://github.com/samolego/Canta/blob/v4.1.0/composeApp/src/androidMain/kotlin/io/github/samolego/canta/core/shizuku/ShizukuPermission.kt#L64-L79) при отсутствии разрешения проверяет в том числе пакет менеджера. [Install with Options](https://github.com/zacharee/InstallWithOptions#shizuku) заявляет поддержку альтернативных имён пакетов. При проверке новой версии критерием совместимости служит завершение операции с тестовым пакетом после явного согласия пользователя. Каждый клиент нужно проверять отдельно.

### Локальный тест протокола Binder в debug

Обе отладочные сборки (`:phone` и `:apk`) используют сервис из `:bridge` для проверки части контракта [Shizuku API](https://github.com/RikkaApps/Shizuku-API#guide). Он использует официальный AIDL версии 13.1.5. Отдельный тестовый клиент с собственным UID использует неизменённую библиотеку `dev.rikka.shizuku:api:13.1.5`. Клиент сам подключается через `bindService` и передаёт полученный Binder в свой экземпляр SDK. Этот шаг в тесте заменяет стандартное обнаружение сервиса. В вариантах release и подписанной Phone preview 02 сервис отсутствует.

Доступ к подключению ограничен приложениями с той же тестовой подписью. Сервис сверяет имя пакета с UID вызывающего процесса и исключает пакеты с объявленным sharedUserId. На ответ даётся 60 секунд с момента запроса. Для каждого приложения показывается отдельный диалог с пакетом и UID. Одобрение доступно через секунду после показа. Отклонить запрос можно сразу. Закрытие диалога означает отказ. При одобрении сервис проверяет связь с клиентом, время установки и последнего обновления. Подтверждение на 5 минут позволяет клиенту проверить через `checkRemotePermission`, есть ли у самого Kitsune указанное разрешение Android. Клиент не получает это разрешение. Отзыв аннулирует решение и обновляет состояние SDK. Решения не записываются на диск.

Поведение диалога основано на [Sui 13.5.1](https://github.com/RikkaApps/Sui/blob/v13.5.1/ui/src/main/java/rikka/sui/permission/ConfirmationDialog.java#L100-L152) и [thedjchi 13.7.0](https://github.com/thedjchi/Shizuku/blob/v13.7.0-thedjchi/manager/src/main/java/moe/shizuku/manager/authorization/RequestPermissionActivity.kt#L66-L115). В [Sui](https://github.com/RikkaApps/Sui/blob/v13.5.1/module/src/main/java/rikka/sui/server/SuiService.java#L330-L360) и [thedjchi](https://github.com/thedjchi/Shizuku/blob/v13.7.0-thedjchi/server/src/main/java/rikka/shizuku/server/ShizukuService.java#L304-L323) решение распространяется на подключённые процессы UID. В Kitsune оно привязано к конкретному подключению и экземпляру запроса. Код привилегированных служб этих проектов в сборки не включён.

Тест покрывает подключение, отказ, выдачу доступа, результаты с исходным номером запроса, проверку имеющегося и отсутствующего разрешений, отзыв на том же соединении и новое подключение без старого решения. UID сервиса соответствует обычному приложению Kitsune. Произвольные транзакции, выполнение команд, изменение свойств и загрузка чужого кода не поддерживаются.

Обычный клиент ожидает доставку через [защищённый провайдер](https://github.com/RikkaApps/Shizuku-API#guide). Кроме того, [Canta](https://github.com/samolego/Canta/blob/v4.1.0/composeApp/src/androidMain/kotlin/io/github/samolego/canta/core/shizuku/ShizukuServices.kt#L8-L13) использует `ShizukuBinderWrapper`, а [Install with Options](https://github.com/zacharee/InstallWithOptions/blob/0.9.2/app/src/main/java/dev/zwander/installwithoptions/util/ShizukuRootAdapter.kt#L93-L102) использует `UserService`. Ни один из этих двух сценариев тестовый сервис не обслуживает.

Для воспроизведения нужен отдельный чистый эмулятор Android SDK с английским интерфейсом. Укажите его серийный номер в `AVD_SERIAL` и выполните команды из каталога `app/`. Все три APK должны быть собраны с одним отладочным ключом. Пакет подписанного Phone preview занимает то же имя, поэтому используйте эмулятор без установленной Phone preview.

```sh
../scripts/env.py ./gradlew :phone:assembleDebug :bridge:testDebugUnitTest :phone:lintDebug \
  :binder-test:assembleDebug :binder-test:assembleDebugAndroidTest :binder-test:lintDebug
../scripts/env.py adb -s "${AVD_SERIAL:?}" install -t phone/build/outputs/apk/debug/phone-debug.apk
../scripts/env.py adb -s "$AVD_SERIAL" install -t binder-test/build/outputs/apk/debug/binder-test-debug.apk
../scripts/env.py adb -s "$AVD_SERIAL" install -t binder-test/build/outputs/apk/androidTest/debug/binder-test-debug-androidTest.apk
../scripts/env.py adb -s "$AVD_SERIAL" shell am instrument -w -r \
  -e class dev.kitsunemask.binderclient.ClientPermissionTest \
  dev.kitsunemask.binderclient.test/androidx.test.runner.AndroidJUnitRunner
```

Для проверки отладочного менеджера установите `apk/build/outputs/apk/debug/apk-debug.apk` с той же подписью и добавьте аргумент `-e host manager` перед `-e class` в последней команде. Наличие Magisk на образе и выдача разрешений в разделе Superuser сами по себе не подтверждают совместимость с Shizuku.

## Проверка на смартфоне

1. Установите APK через системный диалог Android. Проверьте версию Android, тип сборки и список ABI. Переключите светлую и тёмную темы Android. Для этих проверок отладка не требуется.
2. Кнопка выбора ZIP открывает системный диалог. Проверка структуры модуля выполняется локально. Файлы модуля не устанавливаются.
3. Для необязательного отчёта о загрузке и разделах выберите «Проверить устройство». Нет необходимости разблокировать загрузчик или менять систему. Неизвестные значения остаются неизвестными.

### На самом телефоне через Wi-Fi

Требуется Android 11+ со штатной [беспроводной отладкой](https://developer.android.com/tools/adb#wireless). Используйте доверенную сеть. Откройте настройки беспроводной отладки и Kitsune в режиме разделённого экрана. В настройках выберите сопряжение по коду. Введите порт из диалога и шестизначный код в Kitsune. Затем введите порт с основного экрана беспроводной отладки и нажмите «Получить сведения». Порты обычно различаются. При переходе в фон поле кода очищается.

После проверки соединение закрывается. При перезагрузке Android может выключить отладку. Чтобы повторить проверку, откройте настройки, включите отладку при необходимости и укажите текущий порт. Если ОС сохранила сопряжение, вводить код ещё раз не нужно. Чтобы отозвать доверие, удалите запись Kitsune в разделе сопряжённых устройств Android. Выключите беспроводную отладку, когда она не нужна. Не передавайте код, IP и серийный номер в отчётах об ошибках.

Приложение обращается только к `127.0.0.1`. Для этого Android требует разрешение INTERNET. Порт указывает владелец, сканирования сети нет. Клиент использует [LibADB](https://github.com/MuntashirAkon/libadb-android), Conscrypt и Bouncy Castle. Локальный ключ сопряжения хранится в зашифрованном виде в noBackupFilesDir, ключ шифрования хранится в Android Keystore. Линтер отмечает в зависимостях реализации X509TrustManager без проверки цепочки сертификатов. Не используйте посторонние порты. Сведения из отчёта не являются аппаратной аттестацией.

### С компьютера

Нужны Python 3.10+ и свежие Android SDK Platform Tools с `adb` в PATH. Подтвердите авторизацию своего компьютера на телефоне. Выберите одно устройство по идентификатору из `adb devices`. Перейдите в каталог с файлом `phone_check.py` (в репозитории это `kitsune/`). Для чтения только на компьютере запустите скрипт, подставив идентификатор вместо SERIAL.

```sh
python3 -B phone_check.py -s SERIAL
```

Чтобы один раз передать результат на экран смартфона, в Kitsune выберите «Компьютер» и «Принять один отчёт». Не сворачивая приложение, за 60 секунд запустите следующую команду.

```sh
python3 -B phone_check.py -s SERIAL --send-to phone
```

Для менеджера следующей версии на AVD укажите `--send-to manager`. Alpha 1 этот метод не поддерживает. Поддерживаются USB и уже авторизованная беспроводная отладка. Скрипт проверяет транспорт до и после чтения. Только передача отчёта задействует компонент приложения. Его защищают системное разрешение DUMP, проверка UID 2000, одноразовое согласие на экране и тайм-аут. Поля включают системную версию, основной ABI, тип сборки и ограниченный набор признаков загрузки. Уникальные идентификаторы и адреса в JSON не входят.

## Сборка

Окружение описано в [BUILD.md](BUILD.md). Для отдельного модуля телефона не требуется сборка нативного ядра Magisk.

```sh
cd app
../scripts/env.py ./gradlew :phone:assembleDebug :bridge:testDebugUnitTest :phone:lintDebug :bridge:lintDebug
export PATH="$ANDROID_HOME/build-tools/37.0.0:$PATH"
../scripts/env.py python3 -B ../kitsune/verify_phone.py --debug phone/build/outputs/apk/debug/phone-debug.apk
```

Для проверки подписанного APK укажите путь к нему и опустите `--debug`. Проверка читает ожидаемый отпечаток ключа выпуска из `kitsune/release.json`. Она проверяет подпись, пакет, версию, список разрешений, наличие четырёх ABI и состав нативных библиотек.
