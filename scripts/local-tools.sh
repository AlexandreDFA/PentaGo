#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .tools/motis
fetch() {
  local name="$1" url="$2" hash="$3"
  if [ ! -f ".tools/$name" ]; then
    curl --fail --location --proto '=https' --tlsv1.2 "$url" -o ".tools/$name.part"
    printf '%s  %s\n' "$hash" ".tools/$name.part" | sha256sum -c -
    mv ".tools/$name.part" ".tools/$name"
  fi
  printf '%s  %s\n' "$hash" ".tools/$name" | sha256sum -c -
}
fetch k3d https://github.com/k3d-io/k3d/releases/download/v5.9.0/k3d-linux-amd64 06d8f25bc3a971c4eb29e0ff08429b180402db0f4dec838c9eac427e296800a0
fetch kubectl https://dl.k8s.io/release/v1.35.5/bin/linux/amd64/kubectl 90f75ea6ecc9ea5633262e1c0b83a40560003b30fc94a04cb099404fcef0c224
fetch motis-2.11.4.tar.bz2 https://github.com/motis-project/motis/releases/download/v2.11.4/motis-linux-amd64.tar.bz2 b521bb29c961a3b994ff4dac663778ba64fee7b4cfaf3f2b20ff1d5e1d15e0dc
tar -xjf .tools/motis-2.11.4.tar.bz2 -C .tools/motis
chmod +x .tools/k3d .tools/kubectl
