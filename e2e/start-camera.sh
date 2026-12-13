#!/usr/bin/env bash
# Starts the test camera (MediaMTX with ffmpeg) on port 8554 of this machine.
# The Android emulator reaches it as rtsp://tester:secret@10.0.2.2:8554/cam, and the same tone
# as AAC at .../aac, and a picture without sound at .../silent.
set -euo pipefail
cd "$(dirname "$0")"

# Pinned by the digest of the multi-platform image as well as the tag, so that the tag cannot
# change under the tests. Dependabot does not see this script: update both by hand.
image=bluenviron/mediamtx:1.9.3-ffmpeg@sha256:8c1b82e7d7e10d95d1bba1f2bb34ae83f34a0f8eb82a7243137aa65326947a85

docker rm -f napreceiver-camera >/dev/null 2>&1 || true
docker run -d --name napreceiver-camera --network host \
  -v "$PWD/mediamtx.yml:/mediamtx.yml:ro" \
  "$image"

for _ in $(seq 1 30); do
  log="$(docker logs napreceiver-camera 2>&1 || true)"
  if [[ "$log" == *"is publishing to path 'cam'"* && "$log" == *"is publishing to path 'aac'"* && "$log" == *"is publishing to path 'silent'"* ]]; then
    echo "test camera is publishing"
    exit 0
  fi
  sleep 1
done
echo "test camera did not start publishing" >&2
docker logs napreceiver-camera >&2
exit 1
