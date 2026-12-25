#!/usr/bin/env bash
# Names the failure of the step that ran emulator-audio.sh, so that a job without a test result
# reads as a fault of the environment, not as a bare cancellation. Run only when that step failed
# (if: failure() && steps.<id>.outcome == 'failure'); the job stays red: no test ran.
#
# Usage: emulator-audio-failed.sh <the folder that emulator-audio.sh was given>
set -euo pipefail
out=${1:?usage: emulator-audio-failed.sh <folder of emulator-audio.sh>}

# The packages are the only part that depends on something outside the runner. A failure after
# them (PulseAudio, Xvfb, the ear) is not the environment's until shown, and is named as such.
if [[ -e "$out/packages-installed" ]]; then
  title="Audio setup"
  message="the emulator's audio path did not start after its packages were installed; no test ran"
else
  title="Environment"
  message="environment: the apt mirror was too slow for the emulator's audio path; no test ran"
fi
echo "::error title=$title::$message"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  {
    echo "### $title failure"
    echo
    echo "$message. The log of the step that set up the emulator's audio says more."
  } >> "$GITHUB_STEP_SUMMARY"
fi
