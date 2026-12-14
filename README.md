# Nous Desktop

Десктоп-клиент (Java 21 + Swing) для управления устройствами Nous / Tuya Cloud
из домашней сети, без мобильного приложения.

Работает поверх **Tuya Cloud API** (Data Center: Central Europe, `openapi.tuyaeu.com`).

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

Поэтому розетка, датчик или вторая лампа появятся в списке без изменения кода —
сколько бы параметров устройство ни объявило.

## Запуск

```cmd
run.cmd
```

Первый запуск откроет окно «Настройки подключения». Заполните:

| Поле | Откуда взять |
|---|---|
| **Data Center** | уже выбран Central Europe — не меняйте |
| **Access ID** | Tuya Console → Cloud → ваш проект → Overview |
| **Access Secret** | там же, кнопка «показать» |
| **UID аккаунта** | необязательно: UID аккаунта Smart Life, привязанного к проекту (Tuya Console → Cloud → Users); без него список берётся из устройств проекта |

Ключи сохраняются в `config.properties` рядом с jar. Файл в `.gitignore` —
секрет не должен попасть в репозиторий.

## Сборка EXE (на машине без Java)

```cmd
build.cmd
```

Три шага:

1. `mvn clean package` → fat-jar `target\nous-desktop.jar` (maven-shade, главный класс `nous.App`);
2. `jdeps --print-module-deps` по jar → модули, которые приложению действительно нужны:
   `java.base,java.desktop,java.net.http,java.sql` плюс `jdk.crypto.ec` (TLS с EC-ключами);
3. `jpackage --type app-image` → каталог `dist\Nous\`:
   - `Nous.exe` — запускающий файл **с иконкой приложения**
     (`src\resources\ComfyUI-dpmpp_sde-5.0-10-2024-10-24 19-09-43-1702.ico`);
   - `runtime\` — Java, собранная **jlink**-ом из 10 модулей (~76 MB), debug-информация,
     man-страницы и header-файлы вырезаны;
   - `app\nous-desktop.jar` и `.cfg` с опциями запуска (`-Dfile.encoding=UTF-8`).

Двойной клик по `dist\Nous\Nous.exe` — Java на машине не нужна. Проверить сборку без окна:

```cmd
dist\Nous\runtime\bin\java.exe -jar dist\Nous\app\nous-desktop.jar check
```

(сам `Nous.exe` — программа GUI-подсистемы, режимы `check`/`energy` через него stdout
не печатают, поэтому проверка идёт через `runtime\bin\java.exe`.)

Файлы приложения: при запуске из папки проекта `config.properties` и `history\` остаются,
где были; у packaged-приложения рабочий каталог — папка exe, писать туда нельзя, поэтому
данные в `%LOCALAPPDATA%\Nous`. Каталог задаёт переменная `NOUS_HOME`.

`--type msi` (установщик) требует WiX Toolset; без него собирается app-image, как выше.

## Проверка без интерфейса


```cmd
check.cmd
```

Печатает: получен ли токен, сколько устройств видно, и какие параметры (DP-коды)
поддерживает каждое из них. Удобно, когда GUI не запускается или нужно понять,
почему какой-то контрол не появился.

Режимы для истории и диагностики (пишут в папке проекта, GUI не открывают):

```cmd
java -jar target\nous-desktop.jar check      # проверка ключей, токена и списка устройств, без окна
java -jar target\nous-desktop.jar energy     # официальные окна Tuya + локальная база, и PNG того же графика
java -jar target\nous-desktop.jar stats      # сырые ответы всех endpoints статистики: total, months, days, weeks, hours, quarters
java -jar target\nous-desktop.jar compare    # месячный агрегат Tuya против суммы её же дней, по каждому месяцу
java -jar target\nous-desktop.jar render     # график каждого периода в PNG, тот же код, что и в окне
java -jar target\nous-desktop.jar history    # бакеты из локальной базы в терминале
java -jar target\nous-desktop.jar probe      # какие endpoints проекта реально отвечают
java -jar target\nous-desktop.jar perms      # список прав проекта
```

Устройство режимы выбирают сами: первое, которое сообщает `cur_power` (то же условие, по
которому в окне появляется вкладка «История»). Можно указать любое устройство вторым
аргументом: `java -jar target\nous-desktop.jar energy <device-id>`.

## История (вкладка «История»)

Появляется у устройств, которые сообщают мощность (розетки, «умные» реле).

- **График**: потребление за сутки (по часам), за 30 дней (по дням) и за 12 месяцев.
  Наведите курсор на столбец — покажутся все три значения за этот интервал.
- **Три источника данных, в порядке доверия**, и все три печатаются в строке итога:
  - **статистика Tuya** — официальные агрегаты сервиса **Device Data Statistics**
    (группа «Device Statistics» в сервисе Beta APIs), то есть те же цифры, что показывает
    приложение Smart Life. Tuya отдаёт их уже в кВт·ч, масштаб устройства не применяется:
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
- При открытии вкладки подгружается недавний лог событий Tuya
  (`/v1.0/devices/{id}/logs`), чтобы график не был пустым в первый день,
  и читаются официальные окна Tuya; кнопка «Обновить из Tuya» перечитывает их.

Сервис **Beta APIs** должен быть авторизован на проект: Tuya Console → Service API →
Go to Authorize → «Beta APIs» (Free Trial, авторизация бесплатная). Без этого все его
endpoints отвечают `28841101` («API is not subscribed»).

Сервис **Power Management** (`GET /v1.0/iot-03/energy/electricity/devices/statistics-trend`)
к данным розетки в Smart Life отношения не имеет: он считает только устройства,
зарегистрированные как энергоизмеряющие в пространстве предприятия
(`POST /v1.0/iot-03/energy/electricity/space/{home_id}/devices`), и этот запрос проект
не проходит — Tuya отвечает `60009001` («API не входит в пакет прав»). Все его тренды
для этой розетки нулевые, и в приложении он не используется.

## Если что-то не работает

| Симптом | Причина |
|---|---|
| `1004` при запуске | неверный Access Secret или Data Center не совпадает с проектом |
| устройств 0 | устройства не в том аккаунте, который привязан к проекту (Nous и SmartLife — разные аккаунты) |
| `1106` / permission deny | в проекте не авторизован нужный API-сервис (IoT Core, Industry Basic Service, Smart Home Basic Service) |
| `28841101` | сервис, которому принадлежит endpoint, не авторизован на проект. Для статистики розетки это **Beta APIs** (Service API → Go to Authorize → Beta APIs, Free Trial) |
| контрол не появился | у параметра тип, который панель не умеет (например, `String`), или `colour_data` без `h/s/v` |

## Сборка

```cmd
mvn -q -DskipTests package      # fat-jar: target/nous-desktop.jar
build.cmd                       # fat-jar + jlink runtime + dist\Nous\Nous.exe с иконкой
```

Результат: `target/nous-desktop.jar` (self-contained, Jackson внутри) и, для `build.cmd`,
`dist\Nous\` — `Nous.exe` с иконкой, `runtime\` (jlink, 10 модулей), `app\nous-desktop.jar`.

## Структура

```
src/main/java/nous/
  App.java                 точка входа + режимы check/probe/history/render/energy/stats/compare/perms
  Config.java              чтение/запись config.properties, список Data Center
  Dirs.java                где лежат config.properties и history (проект или %LOCALAPPDATA%\Nous)
  tuya/TuyaClient.java     подпись HMAC-SHA256, токен, устройства, команды, raw GET/POST
  tuya/TuyaException.java  ошибки API
  tuya/DeviceStatistics.java официальные агрегаты Tuya (total/months/days/weeks/hours/quarters)
  history/EnergyStore.java локальная база измерений (JSONL)
  history/UsageBuckets.java бакеты: счётчик, интеграл, официальные значения
  ui/MainFrame.java        окно, список устройств, опрос статуса
  ui/DeviceControlPanel.java  генерация контролов по спецификации
  ui/HistoryPanel.java     вкладка «История»
  ui/UsageChart.java       график (тот же код для окна и для PNG)
  ui/SettingsDialog.java   ввод ключей

run.cmd                  запуск GUI из проекта (собирает jar, если его нет)
check.cmd                режим check
build.cmd                fat-jar → jdeps → jlink → dist\Nous\Nous.exe
src\resources\ComfyUI-…-1702.ico  иконка, которую jpackage кладывает в exe
```
