#!/usr/bin/env bash
# Устанавливает автозапуск локального сервера через launchd (macOS LaunchAgent).
# Сервер будет стартовать при входе в систему и перезапускаться при падении.
set -euo pipefail

LABEL="com.verimail.server"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVER_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
JAR="$SERVER_DIR/build/libs/verimail-server.jar"
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
LOG_DIR="$HOME/Library/Logs/VeriMail"

if [[ ! -f "$JAR" ]]; then
  echo "JAR не найден, собираю: $JAR"
  (cd "$SERVER_DIR" && ./gradlew bootJar --no-daemon)
fi

JAVA_HOME_DETECTED="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
if [[ -n "$JAVA_HOME_DETECTED" && -x "$JAVA_HOME_DETECTED/bin/java" ]]; then
  JAVA_BIN="$JAVA_HOME_DETECTED/bin/java"
elif [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/java" ]]; then
  JAVA_BIN="$JAVA_HOME/bin/java"
else
  JAVA_BIN="$(command -v java || true)"
fi

if [[ -z "$JAVA_BIN" || ! -x "$JAVA_BIN" ]]; then
  echo "Не найдена Java 21. Установите JDK 21 (например, brew install --cask zulu@21)." >&2
  exit 1
fi

mkdir -p "$HOME/Library/LaunchAgents" "$LOG_DIR"

cat > "$PLIST" <<PLIST_EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>${LABEL}</string>
  <key>ProgramArguments</key>
  <array>
    <string>${JAVA_BIN}</string>
    <string>-jar</string>
    <string>${JAR}</string>
  </array>
  <key>WorkingDirectory</key>
  <string>${SERVER_DIR}</string>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <true/>
  <key>ThrottleInterval</key>
  <integer>10</integer>
  <key>StandardOutPath</key>
  <string>${LOG_DIR}/server.log</string>
  <key>StandardErrorPath</key>
  <string>${LOG_DIR}/server.err.log</string>
  <key>EnvironmentVariables</key>
  <dict>
    <key>JAVA_HOME</key>
    <string>${JAVA_BIN%/bin/java}</string>
    <key>LANG</key>
    <string>ru_RU.UTF-8</string>
  </dict>
</dict>
</plist>
PLIST_EOF

DOMAIN="gui/$(id -u)"
launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true

# launchd выгружает сервис асинхронно — ждём, чтобы bootstrap не упал с ошибкой 5.
for _ in {1..20}; do
  if ! launchctl print "$DOMAIN/$LABEL" >/dev/null 2>&1; then
    break
  fi
  sleep 0.25
done
sleep 0.5

BOOTSTRAP_OK=0
for _ in 1 2 3 4 5; do
  if launchctl bootstrap "$DOMAIN" "$PLIST" 2>/tmp/verimail-launchctl-bootstrap.err; then
    BOOTSTRAP_OK=1
    break
  fi
  sleep 1
done
if [[ "$BOOTSTRAP_OK" -ne 1 ]]; then
  echo "Не удалось загрузить LaunchAgent: $(cat /tmp/verimail-launchctl-bootstrap.err 2>/dev/null)" >&2
  rm -f /tmp/verimail-launchctl-bootstrap.err
  exit 1
fi
rm -f /tmp/verimail-launchctl-bootstrap.err
launchctl enable "$DOMAIN/$LABEL" 2>/dev/null || true

sleep 2
if launchctl print "$DOMAIN/$LABEL" >/dev/null 2>&1; then
  echo "Автозапуск установлен: $PLIST"
  echo "Сервер запущен в фоне. Логи: $LOG_DIR/server.log"
  echo "Проверка: curl http://127.0.0.1:8765/health"
else
  echo "Не удалось запустить сервис. Смотрите $LOG_DIR/server.err.log" >&2
  exit 1
fi
