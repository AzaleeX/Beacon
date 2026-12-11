#!/usr/bin/env sh
# Starts Beacon from the folder this script is in.
#
#   ./start.sh              start (the first start runs the setup wizard)
#   ./start.sh --setup      run the setup wizard again
#   BEACON_MEMORY=2G ./start.sh
#
# BEACON_MEMORY  heap size, 1G by default: enough for a few hundred players.
# JAVA           the java command, "java" by default.
# JAVA_OPTS      extra JVM options.

cd "$(dirname "$0")" || exit 1

JAVA="${JAVA:-java}"
MEMORY="${BEACON_MEMORY:-1G}"

if ! command -v "$JAVA" >/dev/null 2>&1; then
    echo "Java is not installed (or not on the PATH). Beacon needs Java 25 or newer:"
    echo "  https://adoptium.net/temurin/releases/?version=25"
    exit 1
fi

# "java -version" prints 'version "25.0.1"', or 'version "1.8.0_x"' on old installs.
JAVA_MAJOR=$("$JAVA" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1)
if [ -n "$JAVA_MAJOR" ] && [ "$JAVA_MAJOR" -lt 25 ]; then
    echo "Beacon needs Java 25 or newer, this is Java $JAVA_MAJOR ($(command -v "$JAVA"))."
    echo "Install Java 25 (https://adoptium.net/temurin/releases/?version=25) or point JAVA at it."
    exit 1
fi

if [ ! -f Beacon.jar ]; then
    echo "Beacon.jar is not in $(pwd). Put this script next to it."
    exit 1
fi

# shellcheck disable=SC2086 # JAVA_OPTS holds several options on purpose.
exec "$JAVA" -Xms"$MEMORY" -Xmx"$MEMORY" -XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:+AlwaysPreTouch \
    -XX:+ExitOnOutOfMemoryError $JAVA_OPTS -jar Beacon.jar "$@"
