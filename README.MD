# Kitsune Mask

Экспериментальное продолжение [Kitsune Mask от HuskyDG](https://github.com/DamnVinhHung/Magisk/tree/1eecd4b8223a6ccae4006ec2267a44c95b62ecae) на базе [Magisk 31.1 от topjohnwu](https://github.com/topjohnwu/Magisk/releases/tag/v31.1). Это независимый проект сообщества. Авторы Magisk, HuskyDG и Google не отвечают за эту сборку.

**Статус — отладочная сборка для эмулятора. Не прошивайте её.** Установка системной части, обновление со старого Kitsune и восстановление телефона не проверены. APK подписан локальным отладочным ключом. У менеджера собственный идентификатор `dev.kitsunemask.manager`. Отдельный идентификатор не изолирует системные данные двух установок.

- [Что перенесено и как это проверять](kitsune/STATUS.md)
- [Обновление исходников вслед за Magisk](kitsune/UPSTREAM.md)
- [Проверка автономной копии старой базы](kitsune/MIGRATION.md)

## Сборка для разработки

Исходный репозиторий должен содержать историю и тег базы. Нужны Git 2.38+, Python 3.8+, JDK 25, Android SDK Platform 37.1 и Build Tools 37.0.0. Укажите `ANDROID_HOME` и `JAVA_HOME`. Для SDK и ONDK используйте пути без пробелов. Инструкции по установке инструментов есть в [документации Magisk](docs/build.md).

```sh
git submodule update --init --recursive
python3 -B kitsune/upstream.py
python3 -B -m unittest discover -s kitsune -v
./build.py ndk
./build.py native
./build.py app
export PATH="$ANDROID_HOME/build-tools/37.0.0:$PATH"
scripts/env.py python3 -B kitsune/verify_apk.py
(cd app && ../scripts/env.py ./gradlew :apk:testDebugUnitTest :apk:lintDebug :core:lintDebug)
```

Результат сборки находится в `out/app-debug.apk`. Проверка подписи подтверждает целостность APK. Удостоверение личности издателя потребует отдельного ключа выпуска. Задание [Kitsune Mask](.github/workflows/kitsune.yml) повторяет проверки для ветки `kitsune` без публикации файлов.

## Авторы и исходники

Системные компоненты MagiskSU, MagiskBoot, Magisk Modules и Zygisk взяты из [Magisk](https://github.com/topjohnwu/Magisk). Оформление и варианты подтверждения действий основаны на [Kitsune Mask 27001](https://github.com/DamnVinhHung/Magisk/tree/1eecd4b8223a6ccae4006ec2267a44c95b62ecae). Благодарим HuskyDG, topjohnwu и участников обоих проектов. Документация в `docs/` описывает исходный Magisk. Публичного канала релизов этого форка пока нет.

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
