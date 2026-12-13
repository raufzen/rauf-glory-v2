#!/usr/bin/env bash
# RAUF BR RANK GLORY - one-shot start (install deps + run)
set -e
cd "$(dirname "$0")"

echo "=========================================="
echo "  RAUF BR RANK GLORY - starting"
echo "=========================================="

# Python check / install on Termux
if ! command -v python3 >/dev/null 2>&1; then
  if command -v pkg >/dev/null 2>&1; then
    echo "[*] python install ho raha hai..."
    pkg install -y python
  else
    echo "[!] python3 nahi mila. Pehle Python install karo."
    exit 1
  fi
fi

# Dependencies
echo "[*] Packages install ho rahe hain..."
python3 -m pip install --upgrade pip >/dev/null 2>&1 || true
python3 -m pip install -r requirements.txt

echo "[*] Bot start ho raha hai..."
exec python3 app.py "$@"
