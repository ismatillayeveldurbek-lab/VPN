#!/usr/bin/env bash
# Tulpor VPN — server setup (Xray VLESS + Reality + Vision) for Ubuntu/Debian.
#
#   curl -fsSL https://raw.githubusercontent.com/ismatillayeveldurbek-lab/VPN/main/server/install.sh | sudo bash
#
# Options (environment variables):
#   MODE=xhttp            transport: "xhttp" (default, more resilient to DPI, e.g. in Russia)
#                         or "tcp" (classic VLESS + Reality + Vision, lowest latency)
#   PORT=443              listening port
#   SNI=www.microsoft.com site Reality imitates (must support TLS 1.3 + HTTP/2)
#   NAME="DE-Frankfurt"   server name shown in the app (default: <country>-<city> from IP)
#
# Commands:  install.sh            install / reinstall
#            install.sh link       print the vless:// link again
#            install.sh add-user   add another user (device) and print its link
#            install.sh backend    install the account backend (email login, admin panel)
#            install.sh payment    set the card, plans and admin email for receipt payments
#            install.sh backup     save the database, receipts and settings to /root/tulpor-backups
#            install.sh lock       remove the fixed links made by install/add-user: only users
#                                  with an active subscription (managed by the backend) connect
set -euo pipefail

MODE="${MODE:-xhttp}"
PORT="${PORT:-443}"
SNI="${SNI:-www.microsoft.com}"
CONF_DIR="${CONF_DIR:-/usr/local/etc/xray}"
STATE="$CONF_DIR/tulpor.env"
XRAY="${XRAY:-/usr/local/bin/xray}"
DRY_RUN="${DRY_RUN:-0}"   # 1 = only write the config (used by tests)

red() { printf '\033[31m%s\033[0m\n' "$*"; }
gold() { printf '\033[33m%s\033[0m\n' "$*"; }
green() { printf '\033[32m%s\033[0m\n' "$*"; }

need_root() { [ "$DRY_RUN" = 1 ] || [ "$(id -u)" = 0 ] || { red "Root huquqi kerak: sudo bilan ishga tushiring"; exit 1; }; }

install_packages() {
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq
  apt-get install -y -qq curl unzip openssl qrencode ca-certificates >/dev/null
}

install_xray() {
  gold "Xray o'rnatilmoqda..."
  bash -c "$(curl -fsSL https://github.com/XTLS/Xray-install/raw/main/install-release.sh)" @ install >/dev/null
}

enable_bbr() {
  if ! sysctl net.ipv4.tcp_congestion_control 2>/dev/null | grep -q bbr; then
    printf 'net.core.default_qdisc=fq\nnet.ipv4.tcp_congestion_control=bbr\n' > /etc/sysctl.d/99-tulpor-bbr.conf
    sysctl --system >/dev/null 2>&1 || true
  fi
}

open_firewall() {
  if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then ufw allow "$PORT"/tcp >/dev/null; fi
}

gen_keys() {
  # Xray prints "Private key:/Public key:" (old) or "PrivateKey:/Password:" (new).
  local out; out="$("$XRAY" x25519)"
  PRIVATE_KEY="$(echo "$out" | awk -F': *' 'tolower($1) ~ /private ?key/ {print $2; exit}')"
  PUBLIC_KEY="$(echo "$out" | awk -F': *' 'tolower($1) ~ /public ?key|password/ {print $2; exit}')"
  [ -n "$PRIVATE_KEY" ] && [ -n "$PUBLIC_KEY" ] || { red "x25519 kalit yaratilmadi"; exit 1; }
}

server_ip() { curl -fsS4 --max-time 8 https://api.ipify.org || curl -fsS4 --max-time 8 https://ifconfig.me; }

default_name() {
  local cc city
  cc="$(curl -fsS --max-time 8 https://ipinfo.io/country 2>/dev/null | tr -d '[:space:]' || true)"
  city="$(curl -fsS --max-time 8 https://ipinfo.io/city 2>/dev/null | tr -d '\r\n' || true)"
  if [ -n "$cc" ]; then echo "${cc}-${city:-Server}"; else echo "Tulpor"; fi
}

clients_json() {
  local first=1 flow=""
  # Vision flow only exists for raw TCP; XHTTP carries VLESS without it.
  [ "$MODE" = tcp ] && flow=',"flow":"xtls-rprx-vision"'
  for id in $UUIDS; do
    [ $first = 1 ] || printf ','
    printf '{"id":"%s"%s}' "$id" "$flow"; first=0
  done
}

transport_json() {
  if [ "$MODE" = xhttp ]; then
    printf '"network": "xhttp", "xhttpSettings": {"path": "%s", "mode": "auto"},' "$XPATH"
  else
    printf '"network": "tcp",'
  fi
}

write_config() {
  mkdir -p "$CONF_DIR"
  cat > "$CONF_DIR/config.json" <<JSON
{
  "log": {"loglevel": "warning"},
  "api": {"tag": "api", "listen": "127.0.0.1:10085", "services": ["HandlerService", "StatsService"]},
  "inbounds": [{
    "tag": "vless-in",
    "listen": "0.0.0.0",
    "port": $PORT,
    "protocol": "vless",
    "settings": {"clients": [$(clients_json)], "decryption": "none"},
    "streamSettings": {
      $(transport_json)
      "security": "reality",
      "realitySettings": {
        "dest": "$SNI:443",
        "serverNames": ["$SNI"],
        "privateKey": "$PRIVATE_KEY",
        "shortIds": ["$SHORT_ID"]
      }
    },
    "sniffing": {"enabled": true, "destOverride": ["http", "tls", "quic"], "routeOnly": true}
  }],
  "outbounds": [
    {"tag": "direct", "protocol": "freedom"},
    {"tag": "block", "protocol": "blackhole"}
  ],
  "routing": {"rules": [
    {"type": "field", "ip": ["127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "fc00::/7", "fe80::/10"], "outboundTag": "block"},
    {"type": "field", "protocol": ["bittorrent"], "outboundTag": "block"}
  ]}
}
JSON
}

save_state() {
  umask 077
  cat > "$STATE" <<ENV
MODE="$MODE"
XPATH="$XPATH"
PORT="$PORT"
SNI="$SNI"
NAME="$NAME"
SERVER_IP="$SERVER_IP"
UUIDS="$UUIDS"
PRIVATE_KEY="$PRIVATE_KEY"
PUBLIC_KEY="$PUBLIC_KEY"
SHORT_ID="$SHORT_ID"
ENV
}

link_for() {
  local id="$1" name="$2" transport
  if [ "${MODE:-tcp}" = xhttp ]; then
    transport="type=xhttp&path=$(printf '%s' "$XPATH" | sed 's#/#%2F#g')&mode=auto"
  else
    transport="type=tcp&flow=xtls-rprx-vision"
  fi
  printf 'vless://%s@%s:%s?encryption=none&security=reality&sni=%s&fp=chrome&pbk=%s&sid=%s&%s#%s\n' \
    "$id" "$SERVER_IP" "$PORT" "$SNI" "$PUBLIC_KEY" "$SHORT_ID" "$transport" "$name"
}

show_link() {
  local link="$1"
  echo
  green "✅ Tayyor! Ushbu havolani Tulpor ilovasiga qo'shing (Serverlar → +):"
  echo
  gold "$link"
  echo
  if command -v qrencode >/dev/null; then qrencode -t ANSIUTF8 "$link"; fi
}

restart_xray() { systemctl enable xray >/dev/null 2>&1 || true; systemctl restart xray; sleep 1; systemctl is-active --quiet xray || { red "Xray ishga tushmadi: journalctl -u xray"; exit 1; }; }

cmd_install() {
  need_root
  if [ "$DRY_RUN" != 1 ]; then install_packages; install_xray; enable_bbr; open_firewall; fi
  gen_keys
  case "$MODE" in xhttp|tcp) ;; *) red "MODE faqat xhttp yoki tcp bo'lishi mumkin"; exit 1 ;; esac
  SHORT_ID="$(openssl rand -hex 8)"
  XPATH="/$(openssl rand -hex 6)"
  UUIDS="$("$XRAY" uuid)"
  SERVER_IP="${SERVER_IP:-$(server_ip)}"
  NAME="${NAME:-$(default_name)}"
  write_config
  "$XRAY" run -test -c "$CONF_DIR/config.json" >/dev/null || { red "Konfiguratsiya xato"; exit 1; }
  save_state
  [ "$DRY_RUN" = 1 ] || restart_xray
  show_link "$(link_for "${UUIDS%% *}" "$NAME")"
}

load_state() { [ -f "$STATE" ] || { red "Avval o'rnating: install.sh"; exit 1; }; . "$STATE"; }

cmd_link() {
  load_state
  local i=0
  for id in $UUIDS; do
    i=$((i + 1)); link_for "$id" "$NAME$([ $i -gt 1 ] && echo "-$i")"
  done
}

cmd_add_user() {
  need_root; load_state
  local id; id="$("$XRAY" uuid)"
  UUIDS="$UUIDS $id"
  write_config
  "$XRAY" run -test -c "$CONF_DIR/config.json" >/dev/null
  save_state
  [ "$DRY_RUN" = 1 ] || restart_xray
  show_link "$(link_for "$id" "$NAME-$(echo "$UUIDS" | wc -w)")"
}

cmd_lock() {
  need_root; load_state
  [ -f "$BACKEND_ENV" ] || { red "Avval backend'ni o'rnating: install.sh backend"; exit 1; }
  local n; n="$(echo "$UUIDS" | wc -w)"
  UUIDS=""
  write_config
  "$XRAY" run -test -c "$CONF_DIR/config.json" >/dev/null || { red "Konfiguratsiya xato"; exit 1; }
  save_state
  if [ "$DRY_RUN" != 1 ]; then
    restart_xray
    # Xray forgot the users the backend added; the backend re-adds active ones on start.
    systemctl restart tulpor-backend
  fi
  green "✅ $n ta doimiy havola o'chirildi. Endi faqat faol obunasi borlar ulana oladi."
}

cmd_backup() {
  need_root
  local dir=/root/tulpor-backups file
  mkdir -p "$dir"; chmod 700 "$dir"
  file="$dir/tulpor-$(date +%Y-%m-%d_%H%M).tar.gz"
  # Stop the backend for a moment so the database is copied in a consistent state.
  systemctl stop tulpor-backend 2>/dev/null || true
  tar czf "$file" -C / var/lib/tulpor etc/tulpor "${CONF_DIR#/}" 2>/dev/null || tar czf "$file" -C / var/lib/tulpor etc/tulpor
  systemctl start tulpor-backend 2>/dev/null || true
  chmod 600 "$file"
  ls -1t "$dir"/tulpor-*.tar.gz | tail -n +11 | xargs -r rm -f   # keep the last 10
  green "✅ Zaxira nusxa: $file ($(du -h "$file" | cut -f1))"
  echo "Kompyuterga yuklab olish (kompyuterdagi cmd oynasida):"
  gold "  scp root@$(. "$STATE" 2>/dev/null; echo "${SERVER_IP:-SERVER-IP}"):$file ."
}

BACKEND_BIN=/usr/local/bin/tulpor-backend
BACKEND_ENV=/etc/tulpor/backend.env
BACKEND_PORT="${BACKEND_PORT:-8443}"

cmd_backend() {
  need_root; load_state
  local arch
  case "$(uname -m)" in
    x86_64) arch=amd64 ;; aarch64|arm64) arch=arm64 ;;
    *) red "Qo'llab-quvvatlanmaydigan protsessor: $(uname -m)"; exit 1 ;;
  esac
  # Servers set up before the Xray API was added: regenerate the config with the same
  # keys and users (existing links keep working) so the backend can manage users.
  if ! grep -q '"HandlerService"' "$CONF_DIR/config.json"; then
    gold "Xray sozlamasi yangilanmoqda (API yoqilmoqda)..."
    write_config
    "$XRAY" run -test -c "$CONF_DIR/config.json" >/dev/null || { red "Konfiguratsiya xato"; exit 1; }
    [ "$DRY_RUN" = 1 ] || restart_xray
  fi

  if [ -n "${BACKEND_URL:-}" ]; then
    gold "Backend yuklanmoqda..."
    curl -fsSL "$BACKEND_URL" -o "$BACKEND_BIN.tmp" && chmod 755 "$BACKEND_BIN.tmp" && mv "$BACKEND_BIN.tmp" "$BACKEND_BIN"
  else
    build_backend "$arch"
  fi

  mkdir -p /etc/tulpor /var/lib/tulpor
  chmod 700 /etc/tulpor /var/lib/tulpor
  if [ ! -f "$BACKEND_ENV" ]; then
    umask 077
    cat > "$BACKEND_ENV" <<ENV
TULPOR_LISTEN=":$BACKEND_PORT"
TULPOR_DATA="/var/lib/tulpor"
TULPOR_ADMIN_PASSWORD="$(openssl rand -hex 12)"
TULPOR_TRIAL_DAYS="${TRIAL_DAYS:-0}"
TULPOR_SERVER_ENV="$STATE"
# Email for login codes (e.g. Brevo: smtp-relay.brevo.com, port 587).
# Without TULPOR_SMTP_HOST codes are written to: journalctl -u tulpor-backend
TULPOR_SMTP_HOST=""
TULPOR_SMTP_PORT="587"
TULPOR_SMTP_USER=""
TULPOR_SMTP_PASS=""
TULPOR_SMTP_FROM=""
# Payments by card transfer + receipt (set with: install.sh payment)
TULPOR_PAY_CARD=""
TULPOR_PAY_HOLDER=""
TULPOR_PLANS="30:25000,365:180000"
TULPOR_ADMIN_EMAIL=""
TULPOR_PAY_CURRENCY="rubl"
ENV
  fi

  cat > /etc/systemd/system/tulpor-backend.service <<UNIT
[Unit]
Description=Tulpor VPN account backend
After=network-online.target xray.service
Wants=network-online.target

[Service]
EnvironmentFile=$BACKEND_ENV
ExecStart=$BACKEND_BIN
Restart=always
RestartSec=3
NoNewPrivileges=true
ProtectSystem=strict
ProtectHome=true
ReadWritePaths=/var/lib/tulpor
PrivateTmp=true

[Install]
WantedBy=multi-user.target
UNIT
  open_port "$BACKEND_PORT"
  open_port 80   # download page: http://<server-ip>/
  systemctl daemon-reload
  systemctl enable --now tulpor-backend >/dev/null 2>&1
  systemctl restart tulpor-backend
  sleep 2
  systemctl is-active --quiet tulpor-backend || { red "Backend ishga tushmadi: journalctl -u tulpor-backend"; exit 1; }

  local pin
  pin="$(set -a; . "$BACKEND_ENV"; set +a; "$BACKEND_BIN" -print-pin)"
  echo
  green "✅ Backend ishga tushdi"
  echo
  echo "  Admin panel:   https://$SERVER_IP:$BACKEND_PORT/admin"
  echo "  Login:         admin"
  echo "  Parol:         grep ADMIN_PASSWORD $BACKEND_ENV   (ekranga chiqarilmaydi)"
  echo
  echo "  Ilova uchun (menga yuboring):"
  gold "  API: https://$SERVER_IP:$BACKEND_PORT"
  gold "  PIN: $pin"
  echo
  echo "  Brauzer sertifikat haqida ogohlantiradi — bu normal (o'z sertifikatimiz)."
  echo "  \"Advanced / Дополнительно\" → \"Proceed / Перейти\" ni bosing."
}

# Builds the backend on this server from the repository's source with the official Go
# toolchain, so the server runs exactly the code in the repo. Takes a few minutes.
REPO_TARBALL="${REPO_TARBALL:-https://codeload.github.com/ismatillayeveldurbek-lab/VPN/tar.gz/refs/heads/${BRANCH:-feature/android-app}}"
build_backend() {
  local arch="$1" work gobin ver
  work="$(mktemp -d)"
  if command -v go >/dev/null && go version | grep -Eq 'go1\.(2[4-9]|[3-9][0-9])'; then
    gobin="$(command -v go)"
  else
    gold "Go kompilyatori yuklanmoqda..."
    ver="$(curl -fsSL 'https://go.dev/VERSION?m=text' | head -1)"
    curl -fsSL "https://go.dev/dl/${ver}.linux-${arch}.tar.gz" | tar -xz -C "$work"
    gobin="$work/go/bin/go"
  fi
  gold "Manba kod yuklanmoqda..."
  mkdir -p "$work/src"
  curl -fsSL "$REPO_TARBALL" | tar -xz -C "$work/src" --strip-components=1
  gold "Backend yig'ilmoqda (1-3 daqiqa)..."
  (cd "$work/src/backend" && CGO_ENABLED=0 GOTOOLCHAIN=auto GOPATH="$work/gopath" GOCACHE="$work/cache" \
    "$gobin" build -trimpath -ldflags="-s -w" -o "$BACKEND_BIN.tmp" .)
  chmod 755 "$BACKEND_BIN.tmp" && mv "$BACKEND_BIN.tmp" "$BACKEND_BIN"
  # Go module cache files are read-only; make them deletable before cleaning up.
  chmod -R u+w "$work" 2>/dev/null || true
  rm -rf -- "$work"
}

# Sets KEY="value" in the backend env file, adding the line if it is missing.
set_env() {
  local key="$1" value="$2"
  value="${value//\\/}"; value="${value//\"/}"; value="${value//|/}"; value="${value//&/}"
  if grep -q "^$key=" "$BACKEND_ENV"; then
    sed -i "s|^$key=.*|$key=\"$value\"|" "$BACKEND_ENV"
  else
    printf '%s="%s"\n' "$key" "$value" >> "$BACKEND_ENV"
  fi
}

cmd_payment() {
  need_root
  [ -f "$BACKEND_ENV" ] || { red "Avval backend'ni o'rnating: install.sh backend"; exit 1; }
  local card holder plans email
  # stdin is the script itself when piped from curl, so ask on the terminal.
  read -r -p "Karta raqami (masalan 8600 1234 5678 9012): " card < /dev/tty
  read -r -p "Karta egasi (masalan ELDURBEK I.): " holder < /dev/tty
  read -r -p "Tariflar kun:narx [30:25000,365:180000]: " plans < /dev/tty
  read -r -p "Yangi cheklar haqida xabar oladigan email (ixtiyoriy): " email < /dev/tty
  set_env TULPOR_PAY_CARD "$card"
  set_env TULPOR_PAY_HOLDER "$holder"
  set_env TULPOR_PLANS "${plans:-30:25000,365:180000}"
  set_env TULPOR_ADMIN_EMAIL "$email"
  systemctl restart tulpor-backend
  sleep 2
  if systemctl is-active --quiet tulpor-backend; then
    green "✅ To'lov sozlamalari saqlandi"
  else
    red "Backend ishga tushmadi (tariflar formati xato bo'lishi mumkin): journalctl -u tulpor-backend -n 20"
    exit 1
  fi
}

open_port() {
  if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then ufw allow "$1"/tcp >/dev/null; fi
}

case "${1:-install}" in
  install) cmd_install ;;
  link) cmd_link ;;
  add-user) cmd_add_user ;;
  backend) cmd_backend ;;
  payment) cmd_payment ;;
  lock) cmd_lock ;;
  backup) cmd_backup ;;
  *) echo "Usage: $0 [install|link|add-user|backend|payment|lock|backup]"; exit 1 ;;
esac
