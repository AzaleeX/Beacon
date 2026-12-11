#!/bin/sh
# Container entrypoint: makes /data writable for the beacon user (a bind-mounted folder is often owned
# by root or by the host user), then runs Beacon as that user, never as root.
set -e

if [ "$(id -u)" = "0" ]; then
    chown -R beacon:beacon /data
    # shellcheck disable=SC2086 # JAVA_OPTS holds several options on purpose.
    exec setpriv --reuid=beacon --regid=beacon --init-groups java $JAVA_OPTS -jar /opt/beacon/Beacon.jar "$@"
fi
# Started with --user: run as that user, /data must already be writable for it.
# shellcheck disable=SC2086
exec java $JAVA_OPTS -jar /opt/beacon/Beacon.jar "$@"
