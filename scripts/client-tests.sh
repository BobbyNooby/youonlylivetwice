#!/usr/bin/env bash
# Runs the client GameTests in a real Minecraft window on this machine, with no GitHub Actions run needed.
#
#   scripts/client-tests.sh                          every client test: YOLT's, then each mod's that has them, one
#                                                    window after the other
#   scripts/client-tests.sh CoordinateLeak,ServerList  only YOLT's tests whose class names start with these
#   scripts/client-tests.sh --mod hardcore           only one mod's, by its Gradle project name, against its own jar
#   scripts/client-tests.sh --pair                   YOLT's pair tests: two clients, two windows, one server
#   scripts/client-tests.sh --pair PairChat          only the pair tests whose class names start with these
#
# Screenshots land in build/run/clientGameTest/screenshots, logs in build/run/clientGameTest/logs; a mod's in the same
# folders under its own project, such as hardcore/build/run/clientGameTest/screenshots. A pair run keeps everything
# under build/run/pair: each client's game folder (leader/, follower/) and Gradle log, and the steps/ they share.
# On NixOS the game's native libraries (GLFW, OpenGL, OpenAL) find nothing in /usr/lib, so they come from nixpkgs here.
# Only Mesa's drivers are offered, so the client renders on the integrated GPU and never wakes a discrete NVIDIA card.
set -euo pipefail
cd "$(dirname "$0")/.."

# With no project, Gradle runs the task in the root and in every mod that has it; the build orders them
task=runProductionClientGameTest
args=()
pair=""
if [ "${1:-}" = "--mod" ]; then
  if [ $# -ne 2 ]; then
    echo "usage: $0 --mod <project>, such as $0 --mod hardcore" >&2
    exit 2
  fi
  task=":$2:runProductionClientGameTest"
elif [ "${1:-}" = "--pair" ]; then
  if [ $# -gt 2 ]; then
    echo "usage: $0 --pair [ClassPrefix,...], such as $0 --pair PairChat" >&2
    exit 2
  fi
  pair=${2:-Pair}
elif [ $# -gt 0 ]; then
  # The filter names YOLT's test classes, so only YOLT's run
  task=":runProductionClientGameTest"
  args+=("-Dyolt.clientTests=$1")
fi

if [ -e /etc/NIXOS ]; then
  libs=$(nix build --no-link --print-out-paths \
    nixpkgs#libGL nixpkgs#libx11 nixpkgs#libxcursor nixpkgs#libxrandr nixpkgs#libxi nixpkgs#libxxf86vm \
    nixpkgs#libxext nixpkgs#libxkbcommon nixpkgs#wayland nixpkgs#vulkan-loader nixpkgs#openal \
    nixpkgs#alsa-lib nixpkgs#libpulseaudio nixpkgs#udev | sed 's|$|/lib|' | paste -sd:)
  export LD_LIBRARY_PATH="$libs:/run/opengl-driver/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
  icd=/run/opengl-driver/share/vulkan/icd.d/radeon_icd.x86_64.json
  egl=/run/opengl-driver/share/glvnd/egl_vendor.d/50_mesa.json
  [ -e "$icd" ] && export VK_DRIVER_FILES="$icd"
  [ -e "$egl" ] && export __EGL_VENDOR_LIBRARY_FILENAMES="$egl"
  export __GLX_VENDOR_LIBRARY_NAME=mesa
fi

if [ -z "$pair" ]; then
  exec ./gradlew "$task" "${args[@]}"
fi

# ---- The pair run ----
# The leader's client starts the server on a fixed port, as every client test starts one, and the follower's client
# joins it. Each runs in a Gradle run of its own, so the two clients are two JVMs with their own game folders. They keep
# in step through files in build/run/pair/steps (see Pair.java in the client tests). Whatever happens, the script stops
# every process it started before it ends.
port=25599
dir=build/run/pair
steps=$dir/steps
# Free memory the second client needs, with its Gradle run and room to spare; its heap is capped in build.gradle. On a
# 15 GB laptop about 3.6 GB went between the second client's start and the run's lowest point, the first client's
# growth included.
need_mb=5000
# A whole pair run, both Gradle runs included, takes a few minutes; this only catches a hang
limit_s=1800
# The leader's build and its game's start take a minute or two; this only catches one that hangs before its first test
start_limit_s=600
# Once one side has failed, how long the other gets to notice and end by itself
grace_s=30
started=()

# Every process under the given one, children first
tree() {
  local child
  for child in $(pgrep -P "$1" || true); do
    tree "$child"
  done
  echo "$1"
}

free_mb() {
  # MemAvailable is Linux's; elsewhere there is nothing to read, and the check is skipped
  if [ -r /proc/meminfo ]; then
    awk '/^MemAvailable:/ { print int($2 / 1024) }' /proc/meminfo
  fi
}

stop_all() {
  local status=$?
  trap - EXIT INT TERM
  local pids=() pid
  for pid in "${started[@]}"; do
    pids+=($(tree "$pid"))
  done
  # A client whose Gradle run is gone already is still found by its game folder
  pids+=($(pgrep -f -- "--gameDir $PWD/$dir/" || true))
  local alive=()
  for pid in "${pids[@]}"; do
    kill -0 "$pid" 2>/dev/null && alive+=("$pid")
  done
  if [ ${#alive[@]} -gt 0 ]; then
    echo "Stopping what the pair run started: ${alive[*]}" >&2
    [ -d "$steps" ] && [ ! -e "$steps/abort" ] && echo "the script stopped the run" > "$steps/abort"
    kill -TERM "${alive[@]}" 2>/dev/null || true
    local waited=0
    while [ $waited -lt 20 ]; do
      local left=()
      for pid in "${alive[@]}"; do
        kill -0 "$pid" 2>/dev/null && left+=("$pid")
      done
      [ ${#left[@]} -eq 0 ] && break
      sleep 1
      waited=$((waited + 1))
    done
    for pid in "${alive[@]}"; do
      kill -0 "$pid" 2>/dev/null && kill -KILL "$pid" 2>/dev/null || true
    done
  fi
  # Reaps the Gradle runs this shell started, so none is left behind
  for pid in "${started[@]}"; do
    wait "$pid" 2>/dev/null || true
  done
  exit "$status"
}
trap stop_all EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Bash's own /dev/tcp: a connection that goes through means something listens there already
if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
  echo "Port $port is in use, and the pair run's server needs it. Stop what listens there and try again." >&2
  exit 1
fi
rm -rf "$dir"
mkdir -p "$steps"

# One side's Gradle run, in the background, with its own log
run_side() {
  ./gradlew --no-daemon --console=plain ":runPair$1" "-Dyolt.clientTests=$pair" "-Dyolt.pair.port=$port" \
    > "$dir/$2-gradle.log" 2>&1 &
  started+=($!)
}

echo "Starting the leader: its log is $dir/leader-gradle.log"
run_side Leader leader
leader=$!
# The leader's client writes this from its first pair test, once the build is done and the game is up
start_by=$((SECONDS + start_limit_s))
until [ -e "$steps/leader.started" ]; do
  if ! kill -0 "$leader" 2>/dev/null; then
    code=0
    wait "$leader" || code=$?
    echo "The leader's run ended (exit $code) before its client started: see $dir/leader-gradle.log" >&2
    exit 1
  fi
  if [ $SECONDS -ge $start_by ]; then
    echo "The leader's client didn't start its first pair test within $start_limit_s s, so the run is stopped:" \
      "see $dir/leader-gradle.log" >&2
    exit 1
  fi
  sleep 1
done

free=$(free_mb)
if [ -n "$free" ] && [ "$free" -lt "$need_mb" ]; then
  echo "Only $free MB of memory is free with the leader up, and the second client needs about $need_mb MB." \
    "Close something and try again." >&2
  echo "not enough memory for the second client ($free MB free)" > "$steps/abort"
  exit 1
fi
echo "Starting the follower (${free:-unknown} MB free): its log is $dir/follower-gradle.log"
run_side Follower follower
follower=$!

# Both runs end by themselves when the tests pass. When one fails, the other is told through the abort file, and gets
# a little while to end by itself before it is stopped.
failed=""
stop_at=$((SECONDS + limit_s))
leader_code="" follower_code=""
while [ -z "$leader_code" ] || [ -z "$follower_code" ]; do
  for side in leader follower; do
    pid=${!side}
    code_var=${side}_code
    if [ -z "${!code_var}" ] && ! kill -0 "$pid" 2>/dev/null; then
      code=0
      wait "$pid" || code=$?
      printf -v "$code_var" '%s' "$code"
      echo "The $side's run ended with exit code $code"
      if [ "$code" -ne 0 ] && [ -z "$failed" ]; then
        failed=$side
        echo "the $side's run failed (exit $code)" > "$steps/abort"
        stop_at=$((SECONDS + grace_s))
      fi
    fi
  done
  if [ $SECONDS -ge $stop_at ]; then
    [ -z "$failed" ] && echo "The pair run took over $limit_s s and is stopped" >&2 && failed=timeout
    break
  fi
  sleep 1
done

for side in leader follower; do
  echo "The $side: Gradle log $dir/$side-gradle.log, game log $dir/$side/logs/latest.log, screenshots $dir/$side/screenshots"
done
if [ -n "$failed" ]; then
  echo "The pair run failed ($failed). The steps both sides reached are in $steps" >&2
  exit 1
fi
echo "The pair run passed"
