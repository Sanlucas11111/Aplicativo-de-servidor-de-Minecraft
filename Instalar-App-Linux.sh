#!/usr/bin/env bash
set -euo pipefail

BASE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LAUNCHER="$BASE/Rodar-MineHost-No-Linux.sh"
ICON_SRC="$BASE/assets/linux/minehost-icon.svg"

chmod +x "$LAUNCHER"
if [ -f "$BASE/Liberar-Portas-Firewall-Linux.sh" ]; then
  chmod +x "$BASE/Liberar-Portas-Firewall-Linux.sh"
fi

"$LAUNCHER" --check

ICON_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/icons/hicolor/scalable/apps"
APP_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
mkdir -p "$ICON_DIR" "$APP_DIR"

if [ -f "$ICON_SRC" ]; then
  cp "$ICON_SRC" "$ICON_DIR/minehost-bedrock.svg"
fi

cat > "$APP_DIR/minehost-bedrock.desktop" <<EOF
[Desktop Entry]
Type=Application
Version=1.0
Name=MineHost Bedrock
GenericName=Servidor Minecraft Bedrock
Comment=Hospede servidores Minecraft Bedrock com Proxy Dual 1.26, Playit.gg e gerenciador de mundos
Exec="$LAUNCHER"
Icon=minehost-bedrock
Terminal=false
Categories=Game;Network;
StartupWMClass=MineHostBedrock
EOF

chmod +x "$APP_DIR/minehost-bedrock.desktop"
if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database "$APP_DIR" >/dev/null 2>&1 || true
fi

echo "[OK] Aplicativo MineHost Bedrock instalado no menu do Linux!"
echo "     Atalho: $APP_DIR/minehost-bedrock.desktop"
echo "     Você também pode iniciar direto com: $LAUNCHER"
