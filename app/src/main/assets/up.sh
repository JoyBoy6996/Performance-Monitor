#!/system/bin/sh
# FrameScope daemon launcher. DaemonBootstrap supplies the credentials and verifies
# the helper's identity before enabling it. The launch message only confirms submission.
# Usage: sh up.sh PORT TOKEN [PACKAGE [APK]]
set -eu

port=${1:-}
token=${2:-}
package=${3:-com.qstats.fpsmonitor}
apk=${4:-}

case "$port" in
    ''|0*|*[!0-9]*) echo 'Invalid helper port' >&2; exit 1 ;;
esac
if [ "${#port}" -gt 5 ] || [ "$port" -lt 1024 ] || [ "$port" -gt 65535 ]; then
    echo 'Invalid helper port' >&2
    exit 1
fi
case "$token" in
    ''|*[!0-9a-fA-F]*) echo 'Invalid helper token' >&2; exit 1 ;;
esac
if [ "${#token}" -ne 64 ]; then
    echo 'Invalid helper token' >&2
    exit 1
fi
case "$package" in
    *[!A-Za-z0-9_.]*) echo 'Invalid package name' >&2; exit 1 ;;
esac
case "$(id -u)" in
    0|2000) ;;
    *) echo 'Run this launcher from an authorized Android shell' >&2; exit 1 ;;
esac

if [ -z "$apk" ]; then
    apk=$(pm path "$package" | head -n 1 | cut -d: -f2-)
fi
test -r "$apk" || { echo 'Installed APK is not readable' >&2; exit 1; }

log="/data/local/tmp/qstats_daemon_${port}.log"
umask 077
: > "$log" || { echo 'Cannot create daemon log' >&2; exit 1; }
export CLASSPATH="$apk"
set -- /system/bin/app_process /system/bin com.qstats.fpsmonitor.daemon.QstatsDaemonMain \
    --port "$port" --token "$token" --startup-lease
if command -v setsid >/dev/null 2>&1; then set -- setsid "$@"; fi
if command -v nohup >/dev/null 2>&1; then set -- nohup "$@"; fi

(trap '' HUP; exec "$@") > "$log" 2>&1 < /dev/null &
echo qstats-daemon-launched
