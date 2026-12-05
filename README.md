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
Подпись производится ключом `src/keystore.jks` (пароль `weatherwall`, alias `weatherwall`).

> Ключ подписи лежит в репозитории — это удобно для личного проекта, но если
> репозиторий станет публичным, лучше вынести keystore из истории и хранить его отдельно.
