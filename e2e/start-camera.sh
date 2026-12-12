#!/usr/bin/env bash
# Starts the test camera (MediaMTX with ffmpeg) on port 8554 of this machine.
# The Android emulator reaches it as rtsp://tester:secret@10.0.2.2:8554/cam, and the same tone
# as AAC at .../aac.
set -euo pipefail
cd "$(dirname "$0")"

docker rm -f napreceiver-camera >/dev/null 2>&1 || true
docker run -d --name napreceiver-camera --network host \
  -v "$PWD/mediamtx.yml:/mediamtx.yml:ro" \
  bluenviron/mediamtx:1.9.3-ffmpeg

for _ in $(seq 1 30); do
  log="$(docker logs napreceiver-camera 2>&1 || true)"
  if [[ "$log" == *"is publishing to path 'cam'"* && "$log" == *"is publishing to path 'aac'"* ]]; then
    echo "test camera is publishing"
    exit 0
  fi
  sleep 1
done
echo "test camera did not start publishing" >&2
docker logs napreceiver-camera >&2
exit 1
