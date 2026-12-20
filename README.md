# VeriMail — автоподстановка кодов из Яндекс Почты

Расширение **VeriMail** для браузера, которое автоматически вставляет коды подтверждения из писем
Яндекс Почты в поля на сайтах. Серверная часть написана на **Java 21 + Spring Boot 3.5**,
читает почту по **IMAP IDLE**, личные данные и пароль приложения берёт из локального
`local_config/application.yml` (не попадает в git), запускается автоматически через
**launchd**.

```
Яндекс Почта (imap.yandex.ru:993, IMAP IDLE)
        │  логин и пароль приложения из local_config/application.yml
        ▼
Java-сервер (Spring Boot) на 127.0.0.1:8765  ──►  свежие коды в памяти
        │  GET /health, GET /codes (только localhost)
        ▼
Расширение в браузере  ──►  находит поле для кода и вставляет его
```

Пароль от почты не попадает в расширение и в репозиторий. Коды передаются только по
`127.0.0.1`, живут в памяти сервера до перезапуска и никуда не отправляются.

## Что умеет

- **Мгновенная доставка по IMAP IDLE.** На `INBOX` и папку спама (`Spam` / `Спам` / `Junk`)
  открывается отдельное соединение; новые письма приходят сразу, без опроса по таймеру.
  Каждые 20 минут IDLE перезапускается, при обрывах сервер сам переподключается.
- **Автоподстановка.** Когда на сайте появляется поле для кода, а в почту приходит свежее
  письмо, расширение само заполняет поле (с событиями `input`/`change`, поэтому
  React/Vue-формы тоже работают).
- **Защита от устаревших кодов.** Вставляются только коды, пришедшие не раньше чем за
  90 секунд до появления поля, и новые письма, пришедшие пока страница открыта. Старые
  письма из ящика не подставляются.
- **Выбор нужного письма.** Код сопоставляется с сайтом по домену отправителя и ссылок
  в письме, а также по названию сайта в теме/имени отправителя.
- **Обновление кода.** Новый код для того же сайта заменит ранее вставленный, но не
  тронет значение, введённое вручную.
- **Разные формы полей.** Одно поле, группа однозначных полей (6 ячеек), поля внутри
  iframe, поля в открытом Shadow DOM.
- **Попап.** Последние коды за 30 минут, статус подключения к почте, кнопки «Вставить»
  (в активную вкладку) и «Копировать».
- **Ручной режим.** Автоподстановку можно выключить в попапе или настройках.
- **Извлечение кодов без ложных срабатываний.** Русские и английские письма, HTML,
  коды вида `123 456` / `123-456`, буквенно-цифровые коды; отбрасываются телефоны,
  номера карт и заказов, цифры из ссылок, e-mail и даты (включая год `2026`).

## Требования

- macOS (launchd).
- JDK 21 — на этом компьютере уже установлен (`/usr/libexec/java_home -v 21`).
- Chromium-браузер: Google Chrome, Яндекс Браузер, Microsoft Edge, Arc и т.п.
- Аккаунт Яндекс Почты с включённым IMAP и паролем приложения.
- Node.js 20.12+ — только для тестов расширения (сам сервер Node не требует).

## Быстрый старт

### 1. Пароль приложения

Создайте пароль приложения: <https://id.yandex.ru/security/app-passwords> (тип «Почта»,
IMAP/SMTP). Обычный пароль от аккаунта для IMAP не подходит.

В Яндекс Почте проверьте, что IMAP разрешён:
**Настройки → Почтовые программы → «Разрешить доступ к почтовому ящику с помощью
почтовых клиентов»** (с сервера `imap.yandex.ru` по протоколу IMAP).

### 2. Локальная конфигурация

В репозитории (`server/src/main/resources/application.yml`) лежат только общие
значения по умолчанию — без адреса почты и других личных данных. Личные настройки
хранятся в `local_config/application.yml`; папка `local_config/` добавлена в
`.gitignore` и не попадает в git. Keychain сервером не используется.

Создайте локальный файл из примера и укажите почту и пароль приложения:

```bash
mkdir -p local_config
cp local_config.example/application.yml local_config/application.yml
chmod 600 local_config/application.yml
```

```yaml
# local_config/application.yml (папка не в git)
verimail:
  # Адрес почты, коды из которой читает сервер
  account: your-email@yandex.ru

  # Пароль приложения Яндекс Почты (не обычный пароль от аккаунта)
  password: your-app-password

  # При необходимости здесь же можно переопределить любые параметры из
  # server/src/main/resources/application.yml (порт, api-token, папки IMAP и т.п.)
```

### 3. Запуск вручную (для проверки)

```bash
cd server
./gradlew bootRun
```

Или соберите JAR и запустите его:

```bash
cd server
./gradlew bootJar
java -jar build/libs/verimail-server.jar
```

Проверка: <http://127.0.0.1:8765/health> — должно быть `"connected": true`,
`"folders": ["INBOX", "Спам"]`.

### 4. Автозапуск (launchd)

```bash
server/scripts/install-autostart.sh
```

Скрипт создаёт `~/Library/LaunchAgents/com.verimail.server.plist` и сразу
запускает сервер. Сервер стартует при входе в систему и перезапускается при падении.

- Логи: `~/Library/Logs/VeriMail/server.log` и `server.err.log`.
- Перезапустить после изменения `local_config/application.yml`:
  `launchctl kickstart -k gui/$(id -u)/com.verimail.server`.
- Статус: `launchctl print gui/$(id -u)/com.verimail.server`.
- Удалить автозапуск: `server/scripts/uninstall-autostart.sh`.

> Если запускаете `install-autostart.sh` после обновления кода — остановите сервис
> (`launchctl bootout gui/$(id -u)/com.verimail.server`), пересоберите JAR
> (`cd server && ./gradlew bootJar`) и запустите `server/scripts/install-autostart.sh`
> ещё раз.

### 5. Расширение в браузере

1. Откройте `chrome://extensions` (или `browser://extensions` в Яндекс Браузере).
2. Включите **Режим разработчика**.
3. **Загрузить распакованное расширение** → выберите папку `extension/`.
4. Закрепите иконку «VeriMail» на панели.
5. Шестерёнка в попапе → **Проверить подключение** — должно быть «Подключение работает».

После обновления расширения перезагрузите открытые вкладки сайтов.

## Конфигурация

Общие значения по умолчанию — `server/src/main/resources/application.yml` (в git).
Личные переопределения — `local_config/application.yml` (не в git; пример —
`local_config.example/application.yml`). Spring Boot при запуске подхватывает
`local_config/application.yml` (из корня проекта или из папки `server/`) и
переопределяет им значения из JAR.

| Параметр | По умолчанию | Назначение |
| --- | --- | --- |
| `server.address` | `127.0.0.1` | Интерфейс HTTP (не меняйте на `0.0.0.0` без необходимости) |
| `server.port` | `8765` | Порт локального API |
| `verimail.account` | — (локальный `local_config/application.yml`) | Адрес почты, обязателен |
| `verimail.password` | — (локальный `local_config/application.yml`; можно переопределить переменной `VERIMAIL_IMAP_PASSWORD`) | Пароль приложения Яндекс Почты, обязателен |
| `verimail.api-token` | пусто | Необязательный токен: если задан, расширение передаёт его в `X-Api-Token` |
| `verimail.imap.host` / `port` / `ssl` | `imap.yandex.ru` / `993` / `true` | Параметры IMAP |
| `verimail.imap.folders` | `[]` | Пусто — авто (`INBOX` + папка спама); или список, например `[INBOX, МояПапка]` |
| `verimail.imap.initial-lookback-minutes` | `15` | Окно писем при стартовой синхронизации |
| `verimail.imap.idle-refresh-minutes` | `20` | Как часто перезапускать IDLE (таймаут чтения соединения) |
| `verimail.imap.connect-timeout-ms` | `15000` | Таймаут подключения |
| `verimail.monitor.enabled` | `true` | Выключает чтение почты (используется в API-тестах) |

Для отладочных логов можно добавить в локальный `local_config/application.yml`:

```yaml
logging:
  level:
    com.verimail: DEBUG
```

## Как это работает внутри

### Java-сервер (`server/`)

Слои разделены по пакетам: `web` (HTTP), `service` (бизнес-логика и интерфейсы),
`model` (неизменяемые модели-записи), `mail`/`credentials` (инфраструктура IMAP и
доступ к локальной конфигурации), `config` (настройки).

- `VeriMailApplication` — точка входа Spring Boot.
- `config/VeriMailProperties` — привязка секции `verimail` из `application.yml`;
  `config/ClockConfig` — bean `Clock` (UTC).
- `credentials/CredentialProvider` — интерфейс источника пароля;
  `LocalConfigCredentialProvider` берёт `verimail.account` и `verimail.password` из
  `local_config/application.yml` (пароль не логируется и не попадает в репозиторий;
  `VeriMailProperties.toString()` маскирует секреты).
- `service/` — интерфейсы основной логики: `MailboxMonitor` (состояние почтового
  ящика), `CodeExtractionService` (извлечение кода и доменов), `CodeStorage`
  (хранилище кодов). Реализации лежат в `service/impl/`:
  - `ImapMailboxMonitor` находит папки (`INBOX` и `Спам`/`Spam`/`Junk`) и запускает на
    каждую `ImapFolderWatcher`;
  - `ImapFolderWatcher` — виртуальный поток на папку: стартовая синхронизация за
    последние 15 минут, затем цикл `IMAPFolder.idle(true)`. При новом письме
    обрабатывает его и снова входит в IDLE; при обрыве/таймауте переподключается с
    backoff;
  - `HeuristicCodeExtractionService` — эвристическое извлечение кода (включая
    исправления ложных срабатываний на даты);
  - `InMemoryCodeStorage` — последние 100 кодов в памяти, дедупликация по `папка:UID`.
- `mail/ImapConnectionFactory` — создаёт подключение к IMAP по `verimail.imap`;
  `mail/MailMessageParser` — разбирает MIME-письмо (тема, отправитель, `text/plain`,
  `text/html`, кодировки и encoded-word); `mail/FriendlyErrors` — понятные сообщения
  об ошибках IMAP.
- `exception/` — кастомные исключения: `CredentialException` (ошибки доступа к паролю)
  и `MailboxMonitorException` (ошибки конфигурации/чтения почты).
- `model/` — записи `CodeEntry`, `ExtractedCode`, `MailboxStatus`, `ParsedMail`.
- `web/HealthController` (`GET /health`), `web/CodesController` (`GET /codes`),
  `web/CodeQueryParameters` (разбор `since`/`limit`), `web/ApiSecurityFilter`
  (CORS/метод/токен), `web/ApiExceptionHandler` и `web/dto/*` — HTTP API с тем же
  контрактом, что и раньше.

### API

- `GET /health` → `{ ok, serverTime, codes, connected, account, lastSyncAt, error, folders }`
- `GET /codes?since=<ISO|ms>&limit=<1..100>` → `{ serverTime, codes: [...] }`
  где запись кода: `{ id, code, confidence, subject, fromName, fromAddress, fromDomain,
  domains, receivedAtMs, receivedAt, folder, uid }`
- CORS разрешён только для origin расширений (`chrome-extension://…`,
  `moz-extension://…`, `safari-web-extension://…`); для остальных заголовки CORS не
  выдаются. Preflight `OPTIONS` поддерживается, включая Private Network Access.
- Если задан `verimail.api-token`, все запросы (кроме `OPTIONS`) требуют заголовок
  `X-Api-Token`, иначе `401 {"error":"unauthorized"}`.
- Ошибки: `403 {"error":"origin_not_allowed"}`, `404 {"error":"not_found"}`,
  `405 {"error":"method_not_allowed"}`, `500 {"error":"internal_error"}`.

### Расширение (`extension/`)

Manifest V3: `background.js` (service worker) запрашивает коды у локального сервера и
ранжирует письма по соответствию сайту; `content.js` находит поля для кода, опрашивает
фон и вставляет код; `popup.*` показывает свежие коды и статус; `options.*` — настройки
и проверка подключения; `lib.js` — общие чистые функции.

## Безопасность и приватность

- Адрес почты и пароль приложения хранятся в `local_config/application.yml` (папка
  `local_config/` добавлена в `.gitignore`, файл создаётся с правами `600`); в
  репозитории остаётся только пример `local_config.example/application.yml` без реальных
  данных. Keychain сервером не используется — наша запись из него удалена.
- Пароль в `local_config/application.yml` хранится в открытом виде, поэтому он доступен
  процессам, работающим под вашей учётной записью macOS. Защищайте аккаунт macOS
  паролем/FileVault и не пересылайте этот файл. Если нужен запрет доступа к Keychain без
  подтверждения — заблокируйте login-связку (см. ниже), это не повлияет на сервер, так
  как он больше не обращается к Keychain.
- Сервер слушает только `127.0.0.1`. Не меняйте `server.address` на `0.0.0.0`, иначе
  коды станут доступны другим устройствам в сети.
- CORS: заголовки `Access-Control-Allow-Origin` выдаются только для origin расширений —
  обычный сайт не сможет прочитать `/codes` из браузера.
- Коды живут только в памяти процесса и исчезают при перезапуске.
- Расширение имеет доступ только к `http://127.0.0.1/*` и `http://localhost/*` и не
  отправляет данные во внешнюю сеть.
- Для дополнительной защиты задайте `verimail.api-token` в `local_config/application.yml` и
  такой же токен в настройках расширения.

## Тесты

```bash
npm test             # JUnit 5 тесты Java-сервера + юнит-тесты логики расширения
npm run test:server  # только Java-сервер: cd server && ./gradlew test
npm run test:e2e     # сквозной тест расширения в headless-Chromium (нужен npm run e2e:install)
```

Java-тесты (JUnit 5):

- `HeuristicCodeExtractionServiceTest` — все правила извлечения кодов (включая
  даты/годы, телефоны, URL).
- `InMemoryCodeStorageTest` — хранение, дедупликация, фильтр `since`, лимиты.
- `LocalConfigCredentialProviderTest` — чтение пароля из локального конфига, ошибки
  конфигурации и маскирование секретов в `toString()`.
- `FriendlyErrorsTest` — понятные сообщения об ошибках IMAP.
- `ApiEndpointsTest`, `ApiTokenTest` — HTTP-контракт, CORS, токен, 404/405.
- `ImapMailboxMonitorIntegrationTest` — интеграционный тест с **фейковым IMAP-сервером
  GreenMail**: стартовая синхронизация `INBOX` и `Spam`, затем доставка новых писем и
  проверка, что они приходят по **IDLE** и попадают в `/codes`.

Сквозной тест расширения поднимает локальную API-заглушку с тем же контрактом, тестовый
сайт и Chromium с загруженным расширением; проверяет выбор кода по домену, свежесть,
события `input`/`change`, замену кода, защиту ручного ввода, группу полей, iframe,
попап, настройки и ручную вставку.

> Для e2e один раз установите Chromium от Playwright: `npm run e2e:install`
> (фирменный Google Chrome 137+ игнорирует `--load-extension` из командной строки).

## Структура проекта

```
├── extension/                    # Расширение (Manifest V3, без изменений)
│   ├── manifest.json
│   ├── background.js
│   ├── content.js
│   ├── lib.js
│   ├── popup.html/css/js
│   ├── options.html/css/js
│   ├── icons/
│   └── test/
├── local_config/                 # Личные настройки и пароль, в .gitignore
│   └── application.yml
├── local_config.example/         # Пример локальных настроек (в git)
│   └── application.yml
├── server/                       # Java 21 + Spring Boot 3.5
│   ├── build.gradle
│   ├── gradlew / gradle/         # Gradle Wrapper 8.14.3
│   ├── src/main/resources/application.yml
│   ├── src/main/java/com/verimail/server/
│   │   ├── VeriMailApplication.java
│   │   ├── config/          # VeriMailProperties, ClockConfig
│   │   ├── credentials/     # CredentialProvider + LocalConfigCredentialProvider
│   │   ├── exception/       # CredentialException, MailboxMonitorException
│   │   ├── mail/            # ImapConnectionFactory, MailMessageParser, FriendlyErrors
│   │   ├── model/           # CodeEntry, ExtractedCode, MailboxStatus, ParsedMail
│   │   ├── service/         # Интерфейсы основной логики
│   │   │   └── impl/        # Реализации: ImapMailboxMonitor, ImapFolderWatcher и др.
│   │   ├── util/            # TimeFormat
│   │   └── web/             # Контроллеры, фильтр, DTO
│   ├── src/test/java/…           # JUnit 5 + GreenMail
│   └── scripts/
│       ├── install-autostart.sh
│       └── uninstall-autostart.sh
├── tools/make-icons.mjs          # Генератор PNG-иконок
├── package.json                  # Скрипты для тестов расширения
└── README.md
```

## Решение проблем

- **«Не настроен адрес почты: укажите verimail.account…» или «Не задан пароль приложения…».** Создайте локальный файл:
  `mkdir -p local_config && cp local_config.example/application.yml local_config/application.yml`
  и укажите в нём `verimail.account` и `verimail.password`. Папка `local_config/` не попадает
  в git.
  Затем перезапустите сервис: `launchctl kickstart -k gui/$(id -u)/com.verimail.server`.
- **Яндекс не принял логин или пароль.** Нужен пароль приложения с доступом
  «Почта (IMAP, SMTP)» и включённый IMAP в настройках Яндекс Почты. Обновите
  `verimail.password` в `local_config/application.yml` и перезапустите сервис.
- **Хочу запретить доступ к Keychain без подтверждения.** Сервер Keychain не использует,
  поэтому можно заблокировать login-связку и включить автоблокировку:
  `security set-keychain-settings -l -u -t 300 ~/Library/Keychains/login.keychain-db`
  (блокировать при сне/простое через 5 минут) и заблокировать сейчас:
  `security lock-keychain ~/Library/Keychains/login.keychain-db`. После блокировки macOS
  будет запрашивать пароль/подтверждение при попытке любого приложения прочитать ключи;
  на работу сервера это не влияет.
- **«Сервер не запущен» в попапе.** Проверьте
  `curl http://127.0.0.1:8765/health` и логи
  `~/Library/Logs/VeriMail/server.log` / `server.err.log`. Порт занят — смените
  `server.port` в `local_config/application.yml` и адрес в настройках расширения.
- **Автозапуск не работает.** `launchctl print gui/$(id -u)/com.verimail.server` —
  проверьте `state` и `last exit code`; переустановите:
  `server/scripts/install-autostart.sh`.
- **Письмо не попадает в список.** Проверьте, что оно лежит в `INBOX` или папке спама;
  для других папок задайте `verimail.imap.folders`. Включите `DEBUG`-логи
  (`logging.level.com.verimail: DEBUG`).
- **Код не распознался.** Письмо должно содержать код (4–8 цифр или буквенно-цифровой)
  рядом со словами «код», «code», «подтверждение», «verification» и т.п. Коды из
  ссылок-«магических кнопок» не извлекаются.
- **На сайте не находится поле.** Код всегда можно вставить вручную из попапа.
- **Java 21 не найдена.** Установите JDK 21 (например, `brew install --cask zulu@21`) и
  проверьте `/usr/libexec/java_home -v 21`.
