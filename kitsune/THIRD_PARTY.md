# Сторонние компоненты и совместимость с Shizuku API

## Shizuku-API 13.1.5

Kitsune использует [Shizuku-API](https://github.com/RikkaApps/Shizuku-API) от RikkaW. [Основной менеджер](../app/apk/build.gradle.kts) и модуль [bridge](../app/bridge/build.gradle.kts) подключают `dev.rikka.shizuku:aidl` и `dev.rikka.shizuku:shared`. Для [тестового клиента](../app/binder-test/build.gradle.kts) используется `dev.rikka.shizuku:api`. Версия закреплена в [каталоге зависимостей](../app/gradle/libs.versions.toml).

Текст [лицензии Shizuku-API](https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE) приведён полностью.

```text
MIT License

Copyright (c) 2021 RikkaW

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Интерфейсы приложений

Для проверки совместимости использованы открытые описания интерфейсов конкретных версий приложений.

- **Canta 4.1.0** — [SystemServices](https://github.com/samolego/Canta/blob/v4.1.0/packages/src/androidMain/kotlin/io/github/samolego/canta/packages/SystemServices.kt), [ShizukuServices](https://github.com/samolego/Canta/blob/v4.1.0/composeApp/src/androidMain/kotlin/io/github/samolego/canta/core/shizuku/ShizukuServices.kt). [Лицензия Canta, LGPLv3](https://github.com/samolego/Canta/blob/v4.1.0/LICENSE).
- **Install with Options 0.9.2** — [описания интерфейсов AIDL](https://github.com/zacharee/InstallWithOptions/tree/0.9.2/app/src/main/aidl/dev/zwander/installwithoptions), включая [IOptionsApplier](https://github.com/zacharee/InstallWithOptions/blob/0.9.2/app/src/main/aidl/dev/zwander/installwithoptions/IOptionsApplier.aidl). [Лицензия MIT, © 2024 Zachary Wander](https://github.com/zacharee/InstallWithOptions/blob/0.9.2/LICENSE).

Протокол сервера службы Shizuku (обработка транзакций `IShizukuService`, `UserService`, `IRemoteProcess` и рассылка binder через провайдеры `<package>.shizuku` и системные наблюдатели UID/процессов) реализован в Kitsune на Kotlin с собственной логикой хранения разрешений, сроков и безопасности по описанию [Shizuku-API](https://github.com/RikkaApps/Shizuku-API) (MIT, © 2021 RikkaW, текст выше) и совместимых открытых протоколов [Shizuku](https://github.com/RikkaApps/Shizuku) (Apache-2.0 / MIT для отдельных частей; код сервера Shizuku не копируется в сборку, формат проводных команд `app_process` и токенов следует спецификации протокола). Собственный минимальный `BinderContainer` совпадает по формату Parcelable с одноимённым контейнером Shizuku. Код сторонних менеджеров [Sui](https://github.com/RikkaApps/Sui), [форка thedjchi](https://github.com/thedjchi/Shizuku), Canta и Install with Options в сборку не входит.
