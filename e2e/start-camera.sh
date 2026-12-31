#!/usr/bin/env bash
# Starts the test camera (MediaMTX with ffmpeg) on port 8554 of this machine.
# The Android emulator reaches it as rtsp://tester:secret@10.0.2.2:8554/cam, and the same tone
# as AAC at .../aac, a picture without sound at .../silent, and a picture with digital silence
# at .../quiet. With the default configuration it also serves rtsps://...:8322/cam, and a second
# server serves the same stream at rtsps://...:8323/cam with another certificate (F4b,
# mediamtx-other.yml).
#
# Usage: start-camera.sh [config [paths]]. Another MediaMTX configuration, relative to e2e/, plays
# another camera; its folder is mounted at /camera, for the files its ffmpeg reads. The paths are
# those the script waits for until they publish. The store screenshots use
# "store/mediamtx.yml cam" (issue #161).
set -euo pipefail
cd "$(dirname "$0")"
config=${1:-mediamtx.yml}
read -r -a paths <<< "${2:-cam aac silent quiet}"

# Pinned by the digest of the multi-platform image as well as the tag, so that the tag cannot
# change under the tests. Dependabot does not see this script: update both by hand.
image=bluenviron/mediamtx:1.9.3-ffmpeg@sha256:8c1b82e7d7e10d95d1bba1f2bb34ae83f34a0f8eb82a7243137aa65326947a85

docker rm -f napreceiver-camera napreceiver-camera-other >/dev/null 2>&1 || true

# F4b: two throw-away self-signed key pairs for RTSPS, new at every start, in the git-ignored
# e2e/tls/. Only the default configuration serves RTSPS.
other=false
if [[ "$config" == mediamtx.yml ]]; then
  other=true
  mkdir -p tls
  for name in camera other; do
    openssl req -x509 -newkey rsa:2048 -nodes -days 7 -subj "/CN=napreceiver-test-$name" \
      -keyout "tls/$name.key" -out "tls/$name.crt" 2>/dev/null
  done
  # The server in the container runs as another user than the one of the runner.
  chmod 644 tls/*
fi

# MTX_LOGLEVEL=debug (the big run) logs every RTSP request with the connection it came on, so that a
# connection that opened and never sent one shows (e2e/big-run/README.md, "A connection lost inside
# the emulator").
docker run -d --name napreceiver-camera --network host \
  ${MTX_LOGLEVEL:+-e "MTX_LOGLEVEL=$MTX_LOGLEVEL"} \
  -v "$PWD/$config:/mediamtx.yml:ro" \
  -v "$PWD/$(dirname "$config"):/camera:ro" \
  "$image"

for _ in $(seq 1 30); do
  log="$(docker logs napreceiver-camera 2>&1 || true)"
  missing=0
  for path in "${paths[@]}"; do
    [[ "$log" == *"is publishing to path '$path'"* ]] || missing=1
  done
  if ((missing == 0)); then
    echo "test camera is publishing"
    break
  fi
  sleep 1
done
if ((missing != 0)); then
  echo "test camera did not start publishing" >&2
  docker logs napreceiver-camera >&2
  exit 1
fi
[[ "$other" == true ]] || exit 0

docker run -d --name napreceiver-camera-other --network host \
  -v "$PWD/mediamtx-other.yml:/mediamtx.yml:ro" \
  -v "$PWD:/camera:ro" \
  "$image"
for _ in $(seq 1 30); do
  if docker logs napreceiver-camera-other 2>&1 | grep -q "\[RTSP source\] ready"; then
    echo "second test camera (other certificate) is ready"
    exit 0
  fi
  sleep 1
done
echo "second test camera did not get the stream" >&2
docker logs napreceiver-camera-other >&2
exit 1
