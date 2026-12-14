#!/usr/bin/env bash
set -euo pipefail

BASE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RAW_ARCH="$(uname -m)"
case "$RAW_ARCH" in
  x86_64|amd64) ARCH="amd64" ;;
  aarch64|arm64) ARCH="arm64" ;;
  *)
    echo "[ERRO] Arquitetura Linux não suportada: $RAW_ARCH (suportado: x86_64/amd64 e aarch64/arm64)"
    exit 1
    ;;
esac

TARBALL="$BASE/dist/minehost-pc-linux-${ARCH}.tar.gz"
BIN_DIR="$BASE/linux-bin"
BIN="$BIN_DIR/minehost-linux"

if [ -f "$TARBALL" ]; then
  if [ ! -x "$BIN" ] || [ "$TARBALL" -nt "$BIN" ]; then
    echo "Atualizando/extraindo motor Linux MineHost Bedrock ($ARCH)..."
    mkdir -p "$BIN_DIR"
    tar -xzf "$TARBALL" -C "$BIN_DIR"
    chmod +x "$BIN"
  fi
fi

if [ ! -x "$BIN" ]; then
  echo "[ERRO] Binário $BIN não encontrado e pacote $TARBALL ausente."
  exit 1
fi

if [ "${1:-}" = "--check" ]; then
  echo "[OK] Launcher Linux pronto ($ARCH): $BIN"
  exit 0
fi

echo "Iniciando MineHost Bedrock (App Desktop + Servidor Linux) em http://127.0.0.1:8088 ..."
exec "$BIN" panel --data-dir "$BASE/pc-data" --addr 127.0.0.1:8088 --open-browser --app-mode
