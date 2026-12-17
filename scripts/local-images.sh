#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Build from source first; import that exact image set after cluster creation.
CLUSTER="${K3D_CLUSTER:-pentago}"
IMPORT_ONLY="${PENTAGO_IMPORT_ONLY:-0}"
if [[ "$IMPORT_ONLY" == 1 ]]; then source .local/images.env; fi
TAG="${PENTAGO_IMAGE_TAG:-$(git rev-parse --short HEAD)-$(date -u +%Y%m%dT%H%M%S)}"
[[ "$TAG" =~ ^[A-Za-z0-9._-]+$ ]] || exit 2
mkdir -p .local
build_flags=()
if [[ "${PENTAGO_NO_BUILD_CACHE:-0}" == 1 ]]; then build_flags+=(--no-cache); fi

if [ "$IMPORT_ONLY" != "1" ]; then
  scripts/maven.sh clean package
  for app in ingestion account-api mobility-api ticketing-api; do
    mkdir -p ".local/images/$app"
    cp "apps/$app/target/$app-0.1.0-SNAPSHOT-exec.jar" ".local/images/$app/application.jar"
    cp infrastructure/motis/prepare-osm.sh ".local/images/$app/prepare-osm.sh"
    docker build "${build_flags[@]}" --build-arg APP="$app" -f infrastructure/docker/Dockerfile.prebuilt -t "pentago/$app:$TAG" ".local/images/$app"
  done
  test "$(sha256sum .tools/motis-2.11.4.tar.bz2 | cut -d' ' -f1)" = b521bb29c961a3b994ff4dac663778ba64fee7b4cfaf3f2b20ff1d5e1d15e0dc
  docker build "${build_flags[@]}" -f infrastructure/motis/Dockerfile -t pentago/motis:2.11.4 .tools/motis
fi
if [[ "$IMPORT_ONLY" != 1 ]]; then
  LOCAL_UID="$(id -u)" LOCAL_GID="$(id -g)" docker compose -f infrastructure/docker/compose.build.yaml run --rm frontend
  docker build "${build_flags[@]}" -t "pentago/frontend:$TAG" frontend
  printf 'PENTAGO_IMAGE_TAG=%s\n' "$TAG" > .local/images.env
  exit 0
fi
# Kubernetes pulls immutable third-party dependencies by their manifest digests.
# K3d's local image importer expects tags and cannot resolve digest-only names.
import_images() {
  local image log
  for image in "$@"; do
    log="$(mktemp .local/image-import-XXXXXX.log)"
    # Separate archives isolate multi-platform dependency import failures.
    # K3d 5.9 can exit 0 even when containerd rejects an archive. Fail closed.
    if ! .tools/k3d image import -c "$CLUSTER" "$image" >"$log" 2>&1 || grep -Eq 'ERRO|failed to import|ctr:.*not found' "$log"; then
      cat "$log" >&2
      echo "Importação incompleta; log preservado: $log" >&2
      return 1
    fi
    docker exec "k3d-$CLUSTER-server-0" crictl inspecti "$image" >/dev/null || return 1
    rm -f "$log"
  done
}
import_images "pentago/ingestion:$TAG" "pentago/account-api:$TAG" "pentago/mobility-api:$TAG" "pentago/ticketing-api:$TAG" pentago/motis:2.11.4
import_images "pentago/frontend:$TAG"
printf 'PENTAGO_IMAGE_TAG=%s\n' "$TAG" > .local/images.env
