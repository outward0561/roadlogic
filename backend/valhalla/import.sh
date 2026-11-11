#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 || ! -f "$1" || "$1" != *.osm.pbf ]]; then
  echo "Usage: $0 /path/to/region.osm.pbf" >&2
  exit 2
fi

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source_pbf="$(realpath "$1")"
mkdir -p "$script_dir/data"
shopt -s nullglob
existing_pbf=("$script_dir"/data/*.osm.pbf)
if (( ${#existing_pbf[@]} > 0 )); then
  if (( ${#existing_pbf[@]} != 1 )) || [[ "${existing_pbf[0]}" != "$script_dir/data/$(basename "$source_pbf")" ]] || ! cmp -s "$source_pbf" "${existing_pbf[0]}"; then
    echo "The data directory already contains a different extract. Move it and its generated tiles aside before importing a new region." >&2
    exit 1
  fi
else
  cp "$source_pbf" "$script_dir/data/"
fi

(cd "$script_dir/data" && sha256sum ./*.osm.pbf > extract.sha256)
echo "Input checksum:"
cat "$script_dir/data/extract.sha256"
docker compose -f "$script_dir/compose.yaml" up -d
echo "Valhalla is building routing tiles if needed. Follow progress with: docker compose -f $script_dir/compose.yaml logs -f"
echo "When ready, check: curl http://127.0.0.1:8002/status"
