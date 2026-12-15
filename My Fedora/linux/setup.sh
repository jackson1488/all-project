#!/bin/bash
set -eu
cd "$(dirname "$0")"
test "$HOME" = /home/jackson && test "$(id -un)" = jackson || exit 1
ip=${1:?Укажи IPv4 ноутбука в домашней сети}
python3 -c 'import ipaddress,sys; a=ipaddress.IPv4Address(sys.argv[1]); assert str(a)=="127.0.0.1" or any(a in ipaddress.ip_network(n) for n in ["10.0.0.0/8","172.16.0.0/12","192.168.0.0/16"])' "$ip"
umask 077
dir="$HOME/.config/my-fedora"
units="$HOME/.config/systemd/user"
mkdir -p "$dir" "$units"
install -m 600 bridge.py "$dir/bridge.py"
if [ ! -f "$dir/key.pem" ]; then
 openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 730 -subj /CN=MyFedora -keyout "$dir/key.pem" -out "$dir/cert.pem"
fi
test -s "$dir/token" || openssl rand -hex 24 > "$dir/token"
cat > "$units/my-fedora.socket" <<UNIT
[Socket]
ListenStream=$ip:48732
Accept=yes
MaxConnections=4
[Install]
WantedBy=sockets.target
UNIT
cat > "$units/my-fedora@.service" <<'UNIT'
[Service]
ExecStart=/usr/bin/python3 -B %h/.config/my-fedora/bridge.py
StandardInput=socket
NoNewPrivileges=true
RuntimeMaxSec=115
UNIT
systemctl --user daemon-reload
systemctl --user restart my-fedora.socket
echo 'Код подключения для своего телефона. Храни в секрете.'
echo "$ip $(openssl x509 -in "$dir/cert.pem" -outform der | sha256sum | cut -d' ' -f1) $(cat "$dir/token")"
