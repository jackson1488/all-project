#!/bin/bash

# Тестовый скрипт для проверки работы плеера

echo "=== Тест mpv ==="
mpv --version | head -3

echo -e "\n=== Тест сокета ==="
SOCKET_PATH="/tmp/test-anixart-mpv.sock"
rm -f "$SOCKET_PATH"

echo "Запускаем тестовый mpv..."
mpv --no-terminal --really-quiet \
    --input-ipc-server="$SOCKET_PATH" \
    --no-video \
    --length=1 \
    --start=0 \
    https://sample-videos.com/video123/mp4/720/big_buck_bunny_720p_1mb.mp4 &
MPV_PID=$!

echo "mpv PID: $MPV_PID"
echo "Сокет: $SOCKET_PATH"

sleep 2

echo -e "\n=== Тест IPC команды ==="
echo '["get_property", "time-pos"]' | nc -q 1 Unix "$SOCKET_PATH" || echo "Команда не выполнилась"

sleep 1
kill "$MPV_PID" 2>/dev/null
rm -f "$SOCKET_PATH"

echo -e "\n=== Тест завершён ==="