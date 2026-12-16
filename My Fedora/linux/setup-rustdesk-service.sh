#!/usr/bin/env bash
set -euo pipefail

if [[ $EUID -ne 0 ]]; then
    echo 'Запусти этот скрипт через sudo в терминале Fedora.' >&2
    exit 1
fi

rpm_file=$(realpath -e -- "${1:?Укажи путь к проверенному RPM RustDesk 1.5.5}")
expected=0173b9749837c4a8cd6cf76de70788702d190189fbbb14b88cdcaf9ab3a5ca0e
actual=$(sha256sum -- "$rpm_file")
if [[ ${actual%% *} != "$expected" ]]; then
    echo 'Контрольная сумма RPM не совпала.' >&2
    exit 1
fi
if ! id jackson >/dev/null 2>&1; then
    echo 'Пользователь jackson отсутствует.' >&2
    exit 1
fi

dnf install -y "$rpm_file"
systemctl disable --now rustdesk.service

install -d -m 0755 /usr/local/share/my-fedora
install -m 0644 /dev/stdin /etc/polkit-1/rules.d/49-my-fedora-rustdesk.rules <<'RULE'
polkit.addRule(function(action, subject) {
    if (subject.user === "jackson" &&
        action.id === "org.freedesktop.systemd1.manage-units" &&
        action.lookup("unit") === "rustdesk.service" &&
        (action.lookup("verb") === "start" || action.lookup("verb") === "stop")) {
        return polkit.Result.YES;
    }
});
RULE
install -m 0644 /dev/null /usr/local/share/my-fedora/rustdesk-on-demand
systemctl start rustdesk.service
echo 'RustDesk запущен для настройки DRM. Автозапуск при загрузке отключён.'
