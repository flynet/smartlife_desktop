# Nous Desktop

Десктоп-клиент (Java 25 + **JavaFX 27**) для управления устройствами Nous / Tuya Cloud
из домашней сети, без мобильного приложения.

Работает поверх **Tuya Cloud API** (Data Center: Central Europe, `openapi.tuyaeu.com`).
Интерфейс — две темы: светлая **«aqua glass»** (по умолчанию) и тёмная **«graphite»**;
выбор темы сохраняется в `config.properties`.

## Что умеет

- Показывает список устройств привязанного аккаунта с их статусом online/offline.
- Строит интерфейс **по спецификации устройства**, а не по захардкоженным кодам:
  - `Boolean` → переключатель;
  - `Integer` → слайдер с диапазоном из спецификации (яркость, цветовая температура);
  - `Enum` → выпадающий список (например, `work_mode`: white/colour);
  - `Json` с `colour_data` → палитра цветов (H/S/V конвертируется автоматически).
- Показывает **показания** устройства (мощность, напряжение, ток, расход) — всё, что
  устройство отдаёт в статусе, но чем нельзя управлять, с единицами и точностью из спецификации.
- Отправляет команды в облако и раз в 7 секунд подтягивает свежий статус.
- Понимает ошибки токена (1010/1011): сам перелогинивается и повторяет запрос.
- **Для розеток** добавляет карточку **«Энергия за 14 дней»**: график по официальной
  статистике Tuya (Device Data Statistics) и счётчик «всего с установки».
- **Для камер** добавляет карточку живого видео: RTSP-поток читается ffmpeg-ом, кадр
  рисуется в окне, кнопки «Старт стрима» и «Стоп стрима» запускают и останавливают чтение,
  PTZ-панель (↑ ↓ ← → и ■) отправляет `ptz_control` и `ptz_stop`; снимок кадра сохраняется
  в `snapshots/`.

Поэтому розетка, датчик или вторая лампа появятся в списке без изменения кода —
сколько бы параметров устройство ни объявило.

## Запуск

```cmd
run.cmd
```

`run.cmd` берёт JDK 25 (по умолчанию `C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot`,
переопределяется переменной `NOUS_JDK`) и JavaFX-модули из локального Maven-репозитория,
поэтому перед первым запуском нужен один `mvn package` (он скачает JavaFX 27.0.1).
То же самое из Maven:

```cmd
mvn javafx:run
```

Первый запуск откроет окно «Nous Desktop settings». Заполните:

| Поле | Откуда взять |
|---|---|
| **Data Center** | уже выбран Central Europe — не меняйте |
| **Access ID** | Tuya Console → Cloud → ваш проект → Overview |
| **Access Secret** | там же, кнопка «показать»; в диалоге поле скрыто точками, откройте «Показать секрет» |
| **UID аккаунта** | необязательно: UID аккаунта Smart Life, привязанного к проекту (Tuya Console → Cloud → Users); без него список берётся из устройств проекта |
| **ffmpeg** | необязательно: путь к `ffmpeg.exe` (нужен только для видео; приложение само ищет ffmpeg в PATH) |
| **Тема** | aqua glass (светлая) или графит (тёмная); то же переключает кнопка в боковой панели |

Ключи сохраняются в `config.properties` рядом с jar (у packaged-приложения —
в `%LOCALAPPDATA%\Nous`). Файл в `.gitignore` — секрет не должен попасть в репозиторий.

## Сборка EXE (на машине без Java)

```cmd
build.cmd
```

Четыре шага:

1. `mvn clean package` → `target\nous-desktop.jar` (maven-shade, главный класс `nous.App`).
   JavaFX в jar **не входит**: `artifactSet` исключает `org.openjfx:*`, классы JavaFX
   попадают в runtime только через jlink, иначе одни и те же классы оказались бы в двух
   модулях сразу;
2. `jdeps --multi-release 25 --module-path <JavaFX> --print-module-deps` по jar → модули:
   `java.base,java.desktop,java.net.http,java.sql,javafx.web` плюс `jdk.crypto.ec`
   (TLS с EC-ключами). JavaFX 27.0.1 — это Java 25 bytecode, поэтому и Maven, и
   jdeps/jlink/jpackage должны быть из JDK 25;
3. `jpackage --type app-image --module-path <JavaFX> --add-modules …` → каталог `dist\Nous\`:
   - `Nous.exe` — запускающий файл **с иконкой приложения**
     (`src\resources\ComfyUI-dpmpp_sde-5.0-10-2024-10-24 19-09-43-1702.ico`);
   - `runtime\` — Java, собранная **jlink**-ом: JDK-модули плюс `javafx.base`,
     `javafx.graphics`, `javafx.controls`, `javafx.media`, `javafx.web`, `jdk.jsobject`
     (~195 MB — WebKit тянет большую часть), debug-информация, man-страницы и header-файлы
     вырезаны;
   - `app\nous-desktop.jar` и `.cfg` с опциями запуска: `-Dfile.encoding=UTF-8`,
     `--enable-native-access=javafx.graphics,javafx.web,javafx.media` (иначе JDK 25
     предупреждает о блокировке native-доступа WebKit) и
     `--add-modules=javafx.controls,javafx.web`.
4. рядом с `Nous.exe` кладётся **ffmpeg** из `%FFMPEG_DIR%`: `ffmpeg.exe` и dll, которые
   он загружает (`avcodec`, `avformat`, `avutil`, `avfilter`, `avdevice`, `swresample`,
   `swscale` — ~220 MB), плюс `ffmpeg-license.txt` и `ffmpeg-notice.txt`. Windows
   ищет dll в папке исполняемого файла, поэтому ffmpeg работает из папки приложения,
   и приложение видит его по 3-му пункту поиска («ffmpeg рядом с программой»). Если
   ffmpeg в `%FFMPEG_DIR%` нет, сборка продолжается без него: приложение запускается
   (лампа, розетка, статистика, график), видео не читается, и в статусе карточки
   пишется «ffmpeg не найден».

ffmpeg — программа под GNU GPL, и его исполняемые файлы распространяются вместе с
приложением, значит надо приложить текст лицензии и предложение исходного кода:
`ffmpeg-license.txt` лежит рядом с `Nous.exe`, ссылки — в `ffmpeg-notice.txt`
(исходники ffmpeg: https://ffmpeg.org/download.html, код приложения без ffmpeg:
этот репозиторий). Без ffmpeg приложение тоже годится — оно просто не показывает видео.

Двойной клик по `dist\Nous\Nous.exe` — Java на машине не нужна. Проверить сборку без окна:

```cmd
dist\Nous\runtime\bin\java.exe -jar dist\Nous\app\nous-desktop.jar check
```

(сам `Nous.exe` — программа GUI-подсистемы, режимы `check`/`energy` через него stdout
не печатают, поэтому проверка идёт через `runtime\bin\java.exe`; CLI-режимы JavaFX
не загружают, поэтому им не нужен `--add-modules`.)

Файлы приложения: при запуске из папки проекта `config.properties` и `history\` остаются,
где были; у packaged-приложения рабочий каталог — папка exe, писать туда нельзя, поэтому
данные в `%LOCALAPPDATA%\Nous`. Каталог задаёт переменная `NOUS_HOME`.

`--type msi` (установщик) требует WiX Toolset; без него собирается app-image, как выше.

`build.cmd` перед сборкой закрывает запущенное приложение **и ffmpeg**: ffmpeg стартует с
рабочим каталогом = папка приложения, и если он переживёт приложение, то держит
`dist\Nous`, удаление которого jpackage требует (`rmdir` тогда отвечает
«процесс не может получить доступ к файлу»).

## Проверка без интерфейса


```cmd
check.cmd
```

Печатает: получен ли токен, сколько устройств видно, и какие параметры (DP-коды)
поддерживает каждое из них. Удобно, когда GUI не запускается или нужно понять,
почему какой-то контрол не появился.

Режимы для истории и диагностики (пишут в терминал, GUI не открывают):

```cmd
java -jar target\nous-desktop.jar check      # проверка ключей, токена и списка устройств, без окна
java -jar target\nous-desktop.jar energy     # официальные окна Tuya + локальная база, числа в терминале
java -jar target\nous-desktop.jar stats      # сырые ответы всех endpoints статистики: total, months, days, weeks, hours, quarters
java -jar target\nous-desktop.jar compare    # месячный агрегат Tuya против суммы её же дней, по каждому месяцу
java -jar target\nous-desktop.jar history    # бакеты из локальной базы в терминале
java -jar target\nous-desktop.jar probe      # какие endpoints проекта реально отвечают
java -jar target\nous-desktop.jar video      # allocate + плейлист + сегмент + кадр PNG из ffmpeg
java -jar target\nous-desktop.jar url        # свежий url стрима (для ffmpeg вручную); url rtsp — RTSP-адрес
java -jar target\nous-desktop.jar ptz 2      # ptz [направление] [hls]: RTSP-кадр до, ptz_control, кадр после, сравнение
java -jar target\nous-desktop.jar frames 45   # серия кадров за N секунд (frames 45 rtsp) → монтаж snapshots/frames.png
java -jar target\nous-desktop.jar spec <device-id>   # весь список DP устройства (тип, name, values)
java -jar target\nous-desktop.jar cmd <device-id> ptz_control 2   # команда: cmd <id> <code> <value>
java -jar target\nous-desktop.jar perms      # список прав проекта
```

Устройство режимы выбирают сами: первое, которое сообщает `cur_power` (то же условие, по
которому в окне появляется карточка энергии). Можно указать любое устройство вторым
аргументом: `java -jar target\nous-desktop.jar energy <device-id>`.

Окно тоже умеет проверять себя без клавиатуры и скриншот-скриптов. Именованные параметры:

```cmd
java --module-path <JavaFX> --add-modules javafx.controls,javafx.web ^
  --enable-native-access=javafx.graphics,javafx.web,javafx.media ^
  -jar target\nous-desktop.jar --select=bfab7e --stream=yes --shots=yes
```

`--select` выбирает устройство по началу id, `--stream=yes` сразу запускает камеру,
`--shots=yes` снимает обе темы, диалог настроек и прокрученные карточки в
`%TEMP%\fx-app-*.png`, печатает состояние WebView и закрывает окно. Снимки `scene`
не зависят от того, какое окно поверх, поэтому проверка работает и на CI.

## Энергия (карточка розетки)

Появляется у устройств, которые сообщают мощность (розетки, «умные» реле).

- **График за 14 дней** — официальные дневные значения **Device Data Statistics**
  (группа «Device Statistics» в сервисе Beta APIs), то есть те же цифры, что показывает
  приложение Smart Life. Tuya отдаёт их уже в кВт·ч, масштаб устройства не применяется.
  Под графиком — «всего с установки» из `statistics/total`.
- **Три источника данных, в порядке доверия** (режим `energy` печатает все три в строке итога):
  - **статистика Tuya** — официальные агрегаты:
    - `GET /v1.0/devices/{id}/statistics/months?code=add_ele&start_month=yyyyMM&end_month=yyyyMM`
      — месяцы; месяцы одного года в одном запросе, поэтому год за раз;
    - `GET /v1.0/devices/{id}/statistics/days?code=add_ele&start_day=yyyyMMdd&end_day=yyyyMMdd&stat_type=sum`
      — дни; на практике Tuya отвечает два года подряд;
    - `GET /v1.0/devices/{id}/statistics/hours?code=add_ele&start_hour=yyyyMMddHH&end_hour=yyyyMMddHH&stat_type=sum`
      — часы; окно обязано быть внутри одного дня, поэтому запрос на день;
    - `GET /v1.0/devices/{id}/statistics/quarters?code=add_ele&start_minute=yyyyMMddHHmm&end_minute=yyyyMMddHHmm`
      — 15-минутные слоты;
    - `GET /v1.0/devices/{id}/statistics/total?code=add_ele` — всё, что счётчик насчитал
      за жизнь устройства (у этой розетки 5637,6 кВт·ч);
    - `GET /v1.0/devices/{id}/all-statistic-type` — какие точки statisticуются (розетка
      отвечает `[{"code":"add_ele","stat_type":"sum"}]`).
    Проверено на реальных запросах: сумма часов за 14.12.2026 = 4,94 кВт·ч, дневное значение
    = 4,94 кВт·ч. Столбцы графика берутся отсюда.
  - **месяц текущего месяца берётся из дней, а не из месячного агрегата.** Tuya обновляет
    агрегат `months` с задержкой, и для незакрытого месяца он отстаёт от суммы его дней:
    измерено на этой розетке — за 202612 `months` ответил `97.03`, а его же дни дали
    `106.31`, и именно `106.30` показывает приложение Smart Life. Закрытые месяцы по обеим
    сериям совпадают с точностью округления (`202611`: 165,59 против 165,63), поэтому
    правило такое: закрытый месяц — из `months`, текущий — из суммы дней, и только если дни
    начинаются с первого числа месяца (иначе месяц не занижается). Режим
    `java -jar target\nous-desktop.jar compare` печатает по каждому месяцу агрегат, сумму
    дней и разницу между ними.
  - **интеграл мощности** — `cur_power`, умноженный на интервал между измерениями.
    Счётчик эти розетки обновляют несколько раз в час, и он заметно отстаёт: за день,
    когда мощность в среднем была ~300 W, счётчик продвинулся на 76 Вт·ч, а интеграл
    дал 4,17 кВт·ч. интеграл заполняет бакеты, пока Tuya молчит;
  - **по счётчику** — дельты суммарного счётчика `add_ele`, то есть то, что измерила
    сама розетка.
- **Данные накапливаются локально** в `history/<device-id>.jsonl`: не чаще одного
  измерения в минуту, плюс каждое изменение счётчика. Показания приходят раз в 7 секунд,
  пока окно открыто и устройство выбрано в списке.
- При открытии карточки подгружается недавний лог событий Tuya
  (`/v1.0/devices/{id}/logs`), чтобы локальная база не была пустой в первый день,
  и читаются официальные окна Tuya; `energy` перечитывает их при запуске.

Сервис **Beta APIs** должен быть авторизован на проект: Tuya Console → Service API →
Go to Authorize → «Beta APIs» (Free Trial, авторизация бесплатная). Без этого все его
endpoints отвечают `28841101` («API is not subscribed»).

Сервис **Power Management** (`GET /v1.0/iot-03/energy/electricity/devices/statistics-trend`)
к данным розетки в Smart Life отношения не имеет: он считает только устройства,
зарегистрированные как энергоизмеряющие в пространстве предприятия
(`POST /v1.0/iot-03/energy/electricity/space/{home_id}/devices`), и этот запрос проект
не проходит — Tuya отвечает `60009001` («API не входит в пакет прав»). Все его тренды
для этой розетки нулевые, и в приложении он не используется.

## Видео (карточка камеры)

Появляется у камер — то есть у устройств, которые объявляют `ptz_control`, `basic_flip`,
`basic_osd` или `motion_sensitivity`. Карточка появляется без изменения кода.

Официальный endpoint — сервис **IoT Video Live Stream**
([Get Live Streaming Address](https://developer.tuya.com/en/docs/cloud/2ccd66883c?id=Kam7q5a9ug8b1)):
`POST /v1.0/devices/{id}/stream/actions/allocate`. Тело запроса — единственный параметр
`type`, официальные значения которого **`hls`** и **`rtsp`**; в ответе — `result.url`.
Параметра качества в этом API **нет**: Tuya отдаёт один поток, и «SD/720p/1080p» выбираются
только при декоде, не в облаке.

- `hls` → подписанный m3u8-плейлист; сегменты — зашифрованный MPEG-TS
  (`#EXT-X-KEY:METHOD=AES-128,URI="…/hlsKey?…"`, ключ Tuya отдаёт с того же хоста),
  по 2–3 секунды на сегмент. Картинка нативная **1920×1080**.
- `rtsp` → `rtsps://echo:<password>@wework-NN-eu.stream.iot-11.com:443/v1/...` (RTSP поверх
  TLS, порт 443, пароль в адресе). Картинка **640×360**.
- Есть и второй официальный путь — `POST /v1.0/users/{uid}/devices/{device_id}/stream/actions/allocate`
  ([Request RTSP/HLS Live Stream URL](https://developer.tuya.com/en/docs/cloud/19b50885a2?id=Kag2d0i8bjfh3));
  он возвращает то же самое, адресуя устройство через UID пользователя.

Поведение двух протоколов проверено на живых сессиях этой камеры:
**HLS** — 1080p, но плейлист подписан на короткую сессию: ffmpeg декодирует несколько
секундов, потом `Failed to reload playlist` и поток обрывается. **RTSP** — даёт непрерывный
поток (172 кадра за 45 секунд, без обрывов и без «Packet corrupt»), поэтому живое окно в
приложении читает RTSP, а HLS остался в списке как старший разрешитель.

Сервис **IoT Video Live Stream** надо авторизовать на проект: Cloud → ваш проект →
Service API → Go to Authorize → «IoT Video Live Stream» (Free Trial, бесплатно). Без этого
endpoint отвечает `28841101`.

Java не умеет H.264, поэтому кадры читает **ffmpeg** как дочерний процесс:

```cmd
ffmpeg -i <url> -an -vf fps=6,scale=480:-2 -c:v bmp -f image2 -update 1 frame.bmp
```

Для RTSP добавляется `-rtsp_transport tcp` (по UDP через интернет пакеты теряются), для HLS —
`-reconnect`. Картинка пишется в BMP, а не в PNG: кодирование PNG кадра 1080p стоит около
0.3 с на кадр, и ffmpeg сжимается до десятой части realtime скорости; BMP — это memcpy,
ImageIO читает оба формата.

ffmpeg сам перезагружает live-плейлист (он без `EXT-X-ENDLIST`) и пишет каждую картинку
в один файл; приложение опрашивает файл и рисует кадр в окне. Картинки пишутся в файл, а не
в трубу: ffmpeg буферизует stdout, и первые кадры пришли бы в трубу только после
нескольких мегабайт, а для живого окна такой задержки быть не должно.

- **«▶ Старт стрима»** и **«■ Стоп стрима»** — отдельные кнопки: старт запрещён, пока стрим
  уже читается, стоп — пока он не запущен. Остановка убивает ffmpeg.
- **Размер** («480 px», «720p», «1080p · native») — это размер, в который ffmpeg декодирует
  поток. RTSP-релей Tuya отдаёт 640×360, поэтому «720p» на RTSP — апскейл (ffmpeg даёт
  1280×720 из 640×360), а нативные 1080p доступны только из HLS. Кадр в окне масштабируется
  по размеру карточки, так что для окна 480 px достаточно.
- **«Снимок кадра»** сохраняет последний кадр в `snapshots/` каталога данных.
- Строка статуса показывает настоящее положение дел: `кадров: 294 · RTSP · 1280×720 ·
  6 кадр/с` — сколько кадров прочитано, какой протокол, какой размер декодирует ffmpeg, и
  сколько кадров в секунду реально доходит. Если ffmpeg не найден, там же пишется путь и
  сообщение, что стрим не читается.
- **PTZ-панель**: ↑ ↓ ← → и ■ в центре. Нажатие направления отправляет `ptz_control`,
  отпускание — `ptz_stop`, как в приложении Smart Life: камера движется, пока кнопку держат.
  Диагоналей на панели нет — эта камера двигается только по вертикали и горизонтали
  (движение проверено живыми кадрами: `ptz 0` поднял камеру, `ptz 4` опустил).
  Карта Tuya официальная
  ([Standard Status Set](https://developer.tuya.com/en/docs/iot/smart-camera-sp?id=K9gf48qapbl1n)):
  0 — вверх, 1 — право-верх, 2 — право, 3 — право-низ, 4 — вниз, 5 — лево-низ,
  6 — лево, 7 — лево-верх; диапазон DP `ptz_control` — `["0".."7"]`, значение отправляется
  строкой (число даёт `1104: type is incorrect`). Диагональные значения в режиме `ptz`
  остаются: их можно послать и сравнить кадры.
- ffmpeg ищется сам: `ffmpeg=` в настройках → `NOUS_FFMPEG` → рядом с приложением →
  PATH → `D:\ffmpeg\bin`, PySceneDetect, статическая сборка `imageio_ffmpeg`. Без ffmpeg
  приложение пишет, что стрим не читается, и окно остаётся рабочей панелью управления.

Tuya отвечает ошибкой на default-агент ffmpeg (`Lavf/…`): ffmpeg говорит
«Invalid data found when processing input». Приложение задаёт браузерный User-Agent,
и плейлист приходит. Проверено реальными запросами: плейлист 586 байт, сегмент
155856 байта `video/mp2ts`.

**DP камеры W5** (19 точек, и все они в `status`, а не в `functions` — по ним карточка
видео и появляется): `basic_indicator` (Boolean, индикатор), `basic_flip` (Boolean,
переворот картинки), `basic_osd` (Boolean, OSD-водяной знак — анимация «завитушки» и текст
времени поверх видео, выключается этим DP), `basic_private` (Boolean, приватный режим),
`motion_sensitivity` (Enum 0/1/2), `basic_nightvision` (Enum 0/1/2), `sd_storge` (String,
ёмкость карты), `sd_status` (Integer 1..5), `sd_format` (Boolean), `sd_format_state`
(Integer), `movement_detect_pic` (Raw, кадр движения), `ptz_stop` (Boolean),
`ptz_control` (Enum, диапазон `["0".."7"]`), `motion_switch` (Boolean),
`record_switch` (Boolean), `record_mode` (Enum 1/2), `motion_tracking` (Boolean),
`alarm_message` (String), `initiative_message` (Raw).

`ptz_control` sending a number gets `1104: type is incorrect`, so the value is sent as text
(«2»). Карта направлений подтверждена живыми кадрами: `ptz 0` подняло камеру (объект ушёл из
кадра, изменено 2645 пикселей), `ptz 4` опустило (в кадре появился освещённый дверной проём,
изменено 4284 пикселя), `ptz 2` сдвинуло кадр. Кадр до и после лежат в
`snapshots/ptz-<направление>/`.

Режимы для проверки без окна (`ptz`, `frames`, `url rtsp`) описаны в списке выше;
`frames 45 rtsp` собирает монтаж по одному кадру в секунду, чтобы видно, что поток живой,
а не OSD-анимация.

| Симптом | Причина |
|---|---|
| `1004` при запуске | неверный Access Secret или Data Center не совпадает с проектом |
| устройств 0 | устройства не в том аккаунте, который привязан к проекту (Nous и SmartLife — разные аккаунты) |
| `1106` / permission deny | в проекте не авторизован нужный API-сервис (IoT Core, Industry Basic Service, Smart Home Basic Service) |
| `28841101` | сервис, которому принадлежит endpoint, не авторизован на проект. Для статистики розетки это **Beta APIs** (Service API → Go to Authorize → Beta APIs, Free Trial) |
| контрол не появился | у параметра тип, который панель не умеет (например, `String`), или `colour_data` без `h/s/v` |
| карточки видео нет | устройство не объявляет camera-точки (`ptz_control`/`basic_flip`/`basic_osd`/`motion_sensitivity`) |
| окно видео пустое | ffmpeg не найден (укажите `ffmpeg=` в Настройках) или сервис **IoT Video Live Stream** не авторизован на проект (`28841101`) |
| ffmpeg пишет «Invalid data found when processing input» | Tuya не принимает agent ffmpeg (`Lavf/…`); приложение задаёт браузерный User-Agent — url стрима при этом одноразовый, дайте его ffmpeg свежим (`url` mode) |
| «JavaFX runtime components are missing» | окно запускают через `java -jar` без JavaFX-модулей; используйте `run.cmd`, `mvn javafx:run` или `dist\Nous\Nous.exe` |

## Сборка

```cmd
mvn -q -DskipTests package      # fat-jar: target/nous-desktop.jar (JavaFX не внутри)
run.cmd                         # окно из проекта (module-path + JavaFX)
build.cmd                       # fat-jar + jlink runtime с JavaFX + dist\Nous\Nous.exe
```

Результат: `target/nous-desktop.jar` (Jackson внутри, JavaFX снаружи) и, для `build.cmd`,
`dist\Nous\` — `Nous.exe` с иконкой, `runtime\` (jlink: JDK-модули + JavaFX 27.0.1),
`app\nous-desktop.jar`.

Требования к сборке: **JDK 25** (`jpackage`, `jdeps`, `jlink`) и Maven. JavaFX 27.0.1
скачивается Maven-ом в `~/.m2/repository/org/openjfx`; `build.cmd` берёт оттуда
`*-win.jar` (в них нативные библиотеки). Путь к JDK переопределяется `NOUS_JDK`,
путь к JavaFX — переменной `FXMP` в `build.cmd`/`run.cmd`.

## Структура

```
src/main/java/nous/
  App.java                 точка входа + CLI: check/probe/history/energy/stats/compare/video/url/cmd/ptz/frames/spec/perms
  Config.java              чтение/запись config.properties (ключи, Data Center, тема)
  Dirs.java                где лежат config.properties, history и snapshots (проект или %LOCALAPPDATA%\Nous)
  tuya/TuyaClient.java     подпись HMAC-SHA256, токен, устройства, команды, url стрима, raw GET/POST
  tuya/TuyaException.java  ошибки API
  tuya/DeviceStatistics.java официальные агрегаты Tuya (total/months/days/weeks/hours/quarters)
  history/EnergyStore.java локальная база измерений (JSONL)
  history/UsageBuckets.java бакеты: счётчик, интеграл, официальные значения
  video/Ffmpeg.java        где взять ffmpeg для чтения стрима
  video/StreamPlayer.java  ffmpeg как дочерний процесс, кадры из BMP
  fx/FxApp.java            окно JavaFX: сайдбар, карточки, темы, --select/--stream/--shots
  fx/DeviceView.java       карточки устройства: контролы по спецификации, энергия, показания
  fx/CameraView.java       живое видео, старт/стоп, размер, снимок, PTZ-панель
  fx/EnergyChart.java      график энергии (AreaChart, цвета из темы)
  fx/SettingsView.java     диалог ключей и темы
  fx/Themes.java           имена тем и URL их CSS
  fx/UiServer.java         локальный HTTP-сервер кадра для WebView-карточки
  fx/CameraPage.java       HTML/JS страница карточки (стекло, темы)
  fx/MjpegServer.java      MJPEG-поток для страницы
src/main/resources/
  theme-aqua.css           светлая тема «aqua glass»
  theme-graphite.css       тёмная тема «graphite»

run.cmd                  запуск GUI из проекта (JDK 25 + JavaFX module-path)
check.cmd                режим check
build.cmd                fat-jar → jdeps → jlink (с JavaFX) → dist\Nous\Nous.exe
src\resources\ComfyUI-…-1702.ico  иконка, которую jpackage кладывает в exe
```
