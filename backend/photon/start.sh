#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
DATA_DIR="${PHOTON_DATA_DIR:-${SCRIPT_DIR}/data}"
PHOTON_VERSION="1.3.0"
PHOTON_JAR="${DATA_DIR}/photon-${PHOTON_VERSION}.jar"
PHOTON_DUMP="${DATA_DIR}/photon-dump-british-islands-1.0-latest.jsonl.zst"
JAVA_OPTS_VALUE="${PHOTON_JAVA_OPTS:--Xms512m -Xmx4g}"
read -r -a JAVA_OPTS_ARRAY <<< "${JAVA_OPTS_VALUE}"

for command in curl java zstd; do
    if ! command -v "${command}" >/dev/null 2>&1; then
        echo "Required command not found: ${command}" >&2
        echo "Install JDK 21+, curl, and zstd, then run this script again." >&2
        exit 1
    fi
done

mkdir -p "${DATA_DIR}"
if [[ ! -f "${PHOTON_JAR}" ]]; then
    echo "Downloading Photon ${PHOTON_VERSION}..."
    curl --fail --location --retry 3 \
        "https://github.com/komoot/photon/releases/download/${PHOTON_VERSION}/photon-${PHOTON_VERSION}.jar" \
        --output "${PHOTON_JAR}.partial"
    mv "${PHOTON_JAR}.partial" "${PHOTON_JAR}"
fi

if [[ ! -f "${PHOTON_DUMP}" ]]; then
    echo "Downloading the official British Isles Photon dump (about 1 GB compressed)..."
    curl --fail --location --retry 3 \
        "https://download1.graphhopper.com/public/europe/british-islands/photon-dump-british-islands-1.0-latest.jsonl.zst" \
        --output "${PHOTON_DUMP}.partial"
    mv "${PHOTON_DUMP}.partial" "${PHOTON_DUMP}"
fi

if [[ ! -f "${DATA_DIR}/.import-complete" ]]; then
    echo "Importing the British Isles data into Photon. This can take several minutes and needs free disk space."
    cd "${DATA_DIR}"
    zstd --stdout --decompress "${PHOTON_DUMP}" \
        | java "${JAVA_OPTS_ARRAY[@]}" -jar "${PHOTON_JAR}" import -import-file -
    touch "${DATA_DIR}/.import-complete"
fi

cd "${DATA_DIR}"
echo "Starting Photon on port 2322. Press Ctrl+C to stop."
exec java "${JAVA_OPTS_ARRAY[@]}" -jar "${PHOTON_JAR}" serve -listen-ip "${PHOTON_LISTEN_IP:-0.0.0.0}" -listen-port 2322
