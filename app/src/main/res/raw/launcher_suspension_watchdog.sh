#!/system/bin/sh
# Curbox launcher suspension watchdog.
#
# Runs as the shell user. Curbox starts it once through Shizuku in its own session, so it keeps
# running after Shizuku stops, after Curbox's process dies, and after Curbox is uninstalled.
#
# It pauses and unpauses apps to match $DIR/wanted.txt (lines of "package<TAB>dialog message").
# It unpauses every app it paused when:
#   - Android deletes $DIR, which happens when Curbox is uninstalled or its data is cleared.
#   - The phone starts shutting down, so a restart without Shizuku never leaves apps paused.
#
# Usage: sh launcher_suspension_watchdog.sh <curbox package> <curbox external files dir>

PKG="$1"
DIR="$2"
[ -z "$PKG" ] || [ -z "$DIR" ] && exit 1

STATE="/data/local/tmp/curbox_suspension_$PKG"
APPLIED="$STATE.applied"
SEEN="$STATE.seen"
PIDFILE="$STATE.pid"

# Only one watchdog per Curbox package.
if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
    exit 0
fi
echo $$ > "$PIDFILE"

# Start fresh: the first read of wanted.txt pauses every wanted app and records it.
: > "$APPLIED"
rm -f "$SEEN"

release_all() {
    while IFS= read -r p; do
        [ -n "$p" ] && cmd package unsuspend "$p" >/dev/null 2>&1
    done < "$APPLIED"
    : > "$APPLIED"
}

apply_wanted() {
    cp "$DIR/wanted.txt" "$SEEN"
    cut -f1 "$SEEN" > "$SEEN.packages"
    : > "$APPLIED.new"

    # Unpause apps that are no longer wanted, keep the rest.
    while IFS= read -r p; do
        [ -z "$p" ] && continue
        if grep -qxF "$p" "$SEEN.packages"; then
            echo "$p" >> "$APPLIED.new"
        else
            cmd package unsuspend "$p" >/dev/null 2>&1
        fi
    done < "$APPLIED"

    # Pause newly wanted apps.
    while IFS="$(printf '\t')" read -r p message; do
        [ -z "$p" ] && continue
        if ! grep -qxF "$p" "$APPLIED.new"; then
            cmd package suspend --dialogMessage "$message" "$p" >/dev/null 2>&1
            echo "$p" >> "$APPLIED.new"
        fi
    done < "$SEEN"

    mv "$APPLIED.new" "$APPLIED"
}

while true; do
    # The folder is checked twice so a storage hiccup is not mistaken for an uninstall.
    if { [ ! -d "$DIR" ] && sleep 1 && [ ! -d "$DIR" ]; } || [ -n "$(getprop sys.shutdown.requested)" ]; then
        release_all
        rm -f "$APPLIED" "$SEEN" "$SEEN.packages" "$PIDFILE"
        exit 0
    fi
    if [ -f "$DIR/wanted.txt" ] && ! cmp -s "$DIR/wanted.txt" "$SEEN"; then
        apply_wanted
    fi
    sleep 2
done
