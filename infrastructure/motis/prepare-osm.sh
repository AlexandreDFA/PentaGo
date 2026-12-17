#!/bin/sh
# Content-addressed regional OSM preparation. Originals are always read-only.
set -eu
root=$1 input=$2 bounds=$3 source_hash=$4 profile=$5
case "$root" in /artifacts/builds/*) ;; *) echo 'Invalid build directory' >&2; exit 2;; esac
case "$source_hash" in *[!a-f0-9]*|'') exit 2;; esac
[ "${#source_hash}" -eq 64 ] && [ "$input" = "/artifacts/osm/$source_hash.osm.pbf" ]
case "$bounds" in *[!0-9.,-]*|'') exit 2;; esac
case "$profile" in provided-osm-v1|osmium-1.19.0-complete-ways|osmium-1.19.0-renumber-nodes-complete-ways-v1) ;; *) exit 2;; esac
osmium --version | head -1 | grep -Fx 'osmium version 1.19.0' >/dev/null
printf '%s  %s\n' "$source_hash" "$input" | sha256sum -c -
key=$(printf '%s\n%s\n%s\n' "$source_hash" "$bounds" "$profile" | sha256sum | cut -d' ' -f1)
parent=/artifacts/osm/regions
mkdir -p "$parent" "$root"
# Kernel lock releases on exit/crash. Only one extraction for a cache key.
exec 9>"$parent/$key.lock"
flock -w 900 9
cache="$parent/$key"
valid_cache() {
  [ -f "$cache/region.osm.pbf" ] && [ -f "$cache/region.osm.pbf.sha256" ] &&
    (cd "$cache" && sha256sum -c region.osm.pbf.sha256 >/dev/null 2>&1)
}
if valid_cache; then
  echo "OSM_CACHE_HIT $key"
else
  # Never overwrite a corrupted published cache; require explicit intervention.
  [ ! -e "$cache" ] || { echo "Invalid OSM cache: $key" >&2; exit 1; }
  work=$(mktemp -d "$parent/$key.part-XXXXXX")
  trap 'rm -rf "$work"' EXIT HUP INT TERM
  case "$profile" in
    provided-osm-v1) cp "$input" "$work/region.osm.pbf" ;;
    osmium-1.19.0-complete-ways)
      osmium extract --strategy=complete_ways -b "$bounds" "$input" -o "$work/region.osm.pbf" ;;
    *)
      # Extract uses bitsets indexed by the highest global node ID. Compact IDs
      # in a derived file first, preserving way/relation IDs and all references.
      # Keep the mapping with the immutable cache for traceability.
      mkdir "$work/node-index"
      osmium renumber --object-type=node --index-directory="$work/node-index" "$input" -o "$work/compact.osm.pbf"
      osmium extract --strategy=complete_ways -b "$bounds" "$work/compact.osm.pbf" -o "$work/region.osm.pbf"
      rm "$work/compact.osm.pbf"
      ;;
  esac
  osmium fileinfo -e "$work/region.osm.pbf" > "$work/osm-info.txt"
  osmium check-refs "$work/region.osm.pbf"
  (cd "$work" && sha256sum region.osm.pbf > region.osm.pbf.sha256)
  printf 'source_sha256=%s\nbounds=%s\nprofile=%s\n' "$source_hash" "$bounds" "$profile" > "$work/provenance.txt"
  mv "$work" "$cache"
  trap - EXIT HUP INT TERM
  echo "OSM_CACHE_CREATED $key"
fi
cp "$cache/region.osm.pbf" "$root/region.part"
expected=$(cut -d' ' -f1 "$cache/region.osm.pbf.sha256")
printf '%s  %s\n' "$expected" "$root/region.part" | sha256sum -c -
mv "$root/region.part" "$root/region.osm.pbf"
cp "$cache/osm-info.txt" "$root/osm-info.txt"
cp "$cache/provenance.txt" "$root/osm-provenance.txt"
(cd "$root" && sha256sum region.osm.pbf > region.osm.pbf.sha256.part && mv region.osm.pbf.sha256.part region.osm.pbf.sha256)
