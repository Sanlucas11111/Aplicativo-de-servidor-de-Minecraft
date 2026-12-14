#!/usr/bin/env bash
set -euo pipefail

PORT="${1:-19132}"
echo "Liberando portas do MineHost Bedrock no Linux (UDP/TCP $PORT, UDP 7551 LAN, UDP 29233-29234 WebRTC)..."

run_root() {
  if [ "$(id -u)" -eq 0 ]; then
    "$@"
  else
    sudo "$@"
  fi
}

if command -v ufw >/dev/null 2>&1; then
  run_root ufw allow "${PORT}/udp"
  run_root ufw allow "${PORT}/tcp"
  run_root ufw allow 7551/udp
  run_root ufw allow 29233:29234/udp
  echo "[OK] Portas liberadas no UFW!"
elif command -v firewall-cmd >/dev/null 2>&1; then
  run_root firewall-cmd --add-port="${PORT}/udp" --permanent
  run_root firewall-cmd --add-port="${PORT}/tcp" --permanent
  run_root firewall-cmd --add-port=7551/udp --permanent
  run_root firewall-cmd --add-port=29233-29234/udp --permanent
  run_root firewall-cmd --reload
  echo "[OK] Portas liberadas no firewalld!"
elif command -v iptables >/dev/null 2>&1; then
  run_root iptables -I INPUT -p udp --dport "$PORT" -j ACCEPT
  run_root iptables -I INPUT -p tcp --dport "$PORT" -j ACCEPT
  run_root iptables -I INPUT -p udp --dport 7551 -j ACCEPT
  run_root iptables -I INPUT -p udp --dport 29233:29234 -j ACCEPT
  echo "[OK] Portas liberadas via iptables!"
else
  echo "[AVISO] Nenhum firewall (ufw/firewalld/iptables) encontrado."
fi
