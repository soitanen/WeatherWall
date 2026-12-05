# WeatherWall

Настенное табло для Android-планшета: flip-часы с секундами и почасовым прогнозом,
текущая погода, METAR ближайшего аэропорта, восход/закат и прогноз на 5 дней.

Подробное описание экранов, источников данных и сборки — в [src/README.md](src/README.md).

## Структура

- `src/weatherwall/` — исходники Android-приложения (Java, resources, manifest);
- `src/build_apk.sh` — сборка в Linux;
- `build_apk.ps1` — сборка в Windows (ожидает папку `tools/` с aapt2/d8/apksigner и `android.jar`);
- `docs/mockup_hourly.html` — макет режима «ЧЧ:ММ + почасовой прогноз».

Готовые APK публикуются в разделе [Releases](../../releases), а не хранятся в репозитории.

## Сборка

Скопируйте `src/` и `build_apk.ps1`, положите инструменты Android build-tools 35 и
platform 33 в `tools/`, затем запустите `powershell -File build_apk.ps1`.
Подпись производится ключом, который хранится **вне репозитория**:
`~/.weatherwall/keystore.jks` (Windows: `%USERPROFILE%\.weatherwall\keystore.jks`),
пароль `weatherwall`, alias `weatherwall`. Скрипт сборки копирует его во временную
папку и не добавляет в git.

> Старый ключ был опубликован в истории репозитория и считается скомпрометированным.
> Начиная с версии 2.0 используется новый ключ, поэтому перед установкой 2.0 нужно
> один раз удалить прежнюю версию приложения с планшета.
