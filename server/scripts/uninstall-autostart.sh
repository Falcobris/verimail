#!/usr/bin/env bash
# Останавливает и удаляет автозапуск сервера (LaunchAgent).
set -euo pipefail

LABEL="com.verimail.server"
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
DOMAIN="gui/$(id -u)"

launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
rm -f "$PLIST"
echo "Автозапуск удалён. Пароль в связке ключей не тронут."
