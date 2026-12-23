#!/usr/bin/env python3
"""The ear of the audible-sound tests: listens to what the emulator plays at its speaker.

The emulator plays its sound into PulseAudio on the runner (host-ear-setup.sh gives it a null
sink, "ear", as its speaker). This script records the monitor of that sink without a break and
answers the tests in the emulator over a plain TCP connection on port 8766, which the emulator
reaches as 10.0.2.2:8766. One request per connection, one line each way:

    listen <ms>   records the next <ms> of sound and answers with its measures as one JSON line
    mark <text>   writes <text> with the time into the marks file, for whoever reads the
                  recording later; answers "ok"

The measures of a recording (dBFS, -120 for digital silence):
    rmsDbfs      the level of everything, as RMS
    toneDbfs     the amplitude of the 1000 Hz test tone of the camera (Goertzel; a sine of
                 amplitude 1/8 gives -18)
    controlDbfs  the same at 1500 Hz, a frequency the test camera does not send
    otherDbfs    the RMS of everything but the 1000 Hz tone
    quietestDbfs / loudestDbfs  the RMS of the quietest and loudest 250 ms of the recording
    quartersDbfs the RMS of each 250 ms of the recording, in order (for the gaps of the alarm)
    peak         the largest sample, of 32768
    atS / endEpoch  where the recording starts in heard.raw (s), and when it ended (Unix time)

Everything heard is also written to <out>/heard.raw (16 kHz, mono, s16le) and every request to
<out>/marks.txt, kept as an artifact of the run; "host-ear.py --wav <raw> <wav>" turns the
recording into a WAV file afterwards.

Usage: host-ear.py <pulse source> <output folder> [port]. Only the Python standard library.
"""
import array
import json
import math
import os
import socketserver
import subprocess
import sys
import threading
import time
import wave

RATE = 16_000
CHUNK_BYTES = 640  # 20 ms
KEEP_SAMPLES = RATE * 120
FRAME = RATE // 4
SILENCE_DBFS = -120.0
FULL_SCALE = 32768.0


def dbfs_of_power(power):
    """dBFS of a mean square power in samples, -120 for silence."""
    if power <= 0:
        return SILENCE_DBFS
    return max(SILENCE_DBFS, 10 * math.log10(power / (FULL_SCALE * FULL_SCALE)))


BLOCK = 512  # 32 ms: a band of about +-30 Hz around the frequency asked for
WINDOW = [0.5 - 0.5 * math.cos(2 * math.pi * i / (BLOCK - 1)) for i in range(BLOCK)]
WINDOW_SUM = sum(WINDOW)


def tone_amplitude(samples, hz):
    """Amplitude of the sine at hz in the samples, in sample units.

    Goertzel over blocks of 32 ms with a Hann window, averaged by power: the emulator's clock and
    the resampling on the way move the tone by a few Hz, which a single bin over a whole second
    (1 Hz wide) would miss by tens of dB.
    """
    coefficient = 2 * math.cos(2 * math.pi * hz / RATE)
    powers = []
    for start in range(0, len(samples) - BLOCK + 1, BLOCK):
        s1 = s2 = 0.0
        for x, w in zip(samples[start:start + BLOCK], WINDOW):
            s0 = x * w + coefficient * s1 - s2
            s2 = s1
            s1 = s0
        power = max(s1 * s1 + s2 * s2 - coefficient * s1 * s2, 0.0)
        powers.append((2 * math.sqrt(power) / WINDOW_SUM) ** 2)
    return math.sqrt(sum(powers) / len(powers)) if powers else 0.0


def measure(samples):
    """The measures of one recording, as described at the top."""
    n = len(samples)
    total = sum(x * x for x in samples) / n if n else 0.0
    tone = tone_amplitude(samples, 1000)
    control = tone_amplitude(samples, 1500)
    frames = [samples[i:i + FRAME] for i in range(0, n - FRAME + 1, FRAME)] or [samples]
    frame_levels = [dbfs_of_power(sum(x * x for x in f) / len(f)) if len(f) else SILENCE_DBFS for f in frames]
    return {
        "ms": round(n * 1000 / RATE),
        "rmsDbfs": round(dbfs_of_power(total), 1),
        "toneDbfs": round(20 * math.log10(tone / FULL_SCALE), 1) if tone > 0 else SILENCE_DBFS,
        "controlDbfs": round(20 * math.log10(control / FULL_SCALE), 1) if control > 0 else SILENCE_DBFS,
        "otherDbfs": round(dbfs_of_power(max(total - tone * tone / 2, 0.0)), 1),
        "quietestDbfs": round(min(frame_levels), 1),
        "loudestDbfs": round(max(frame_levels), 1),
        "quartersDbfs": [round(level, 1) for level in frame_levels],
        "peak": max((abs(x) for x in samples), default=0),
    }


class Ear:
    """Records the source without a break; counts every sample since the start."""

    def __init__(self, source, out):
        self.lock = threading.Condition()
        self.samples = array.array("h")
        self.first = 0  # number of the first sample kept in self.samples
        self.total = 0
        self.started = time.time()
        self.raw = open(os.path.join(out, "heard.raw"), "wb")
        self.process = subprocess.Popen(
            ["parec", "--device", source, "--format=s16le", f"--rate={RATE}", "--channels=1",
             "--raw", "--latency-msec=20"],
            stdout=subprocess.PIPE,
        )
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        rest = b""
        while True:
            data = self.process.stdout.read(CHUNK_BYTES)
            if not data:
                print("host-ear: the recorder ended", file=sys.stderr, flush=True)
                return
            data = rest + data
            whole = len(data) - len(data) % 2
            rest = data[whole:]
            chunk = array.array("h")
            chunk.frombytes(data[:whole])
            with self.lock:
                self.raw.write(data[:whole])
                self.samples.extend(chunk)
                self.total += len(chunk)
                if len(self.samples) > KEEP_SAMPLES:
                    drop = len(self.samples) - KEEP_SAMPLES
                    del self.samples[:drop]
                    self.first += drop
                self.lock.notify_all()

    def listen(self, ms):
        """Waits for the next ms of sound and returns it."""
        wanted = ms * RATE // 1000
        with self.lock:
            begin = self.total
            deadline = time.monotonic() + ms / 1000 + 10
            while self.total < begin + wanted:
                left = deadline - time.monotonic()
                if left <= 0:
                    raise RuntimeError(f"the recorder delivered {self.total - begin} of {wanted} samples")
                self.lock.wait(left)
            start = begin - self.first
            return self.samples[start:start + wanted].tolist(), begin / RATE

    def close(self):
        with self.lock:
            self.raw.close()


def to_wav(raw_path, wav_path):
    """Turns the raw recording into a WAV file that any player opens."""
    with open(raw_path, "rb") as raw, wave.open(wav_path, "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(RATE)
        while data := raw.read(1 << 20):
            wav.writeframes(data)


def serve(source, out, port):
    os.makedirs(out, exist_ok=True)
    ear = Ear(source, out)
    marks = open(os.path.join(out, "marks.txt"), "a", buffering=1, encoding="utf-8")

    class Handler(socketserver.StreamRequestHandler):
        def handle(self):
            line = self.rfile.readline(4096).decode("utf-8", "replace").strip()
            command, _, argument = line.partition(" ")
            try:
                if command == "listen":
                    ms = max(50, min(int(argument), 30_000))
                    samples, at = ear.listen(ms)
                    result = measure(samples)
                    result["atS"] = round(at, 2)
                    # When the recording ended, on the runner's clock: host-ear-report.py tells by
                    # it which errors of the emulator's driver fell while the ear listened.
                    result["endEpoch"] = round(time.time(), 3)
                    answer = json.dumps(result)
                    marks.write(f"{time.strftime('%H:%M:%S')} heard at {at:8.2f} s: {answer}\n")
                elif command == "mark":
                    marks.write(f"{time.strftime('%H:%M:%S')} mark at {ear.total / RATE:8.2f} s: {argument}\n")
                    answer = "ok"
                else:
                    answer = json.dumps({"error": f"unknown request {line!r}"})
            except Exception as error:  # the test reads the error from the answer
                answer = json.dumps({"error": str(error)})
            self.wfile.write((answer + "\n").encode("utf-8"))

    class Server(socketserver.ThreadingTCPServer):
        allow_reuse_address = True
        daemon_threads = True

    with Server(("127.0.0.1", port), Handler) as server:
        print(f"host-ear: listening to {source} on port {port}", flush=True)
        try:
            server.serve_forever()
        finally:
            ear.close()


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "--wav":
        to_wav(sys.argv[2], sys.argv[3])
        sys.exit(0)
    if len(sys.argv) < 3:
        print(__doc__, file=sys.stderr)
        sys.exit(2)
    serve(sys.argv[1], sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 8766)
