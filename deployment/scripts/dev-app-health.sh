#!/bin/bash
set -euo pipefail

# Management remains reachable only inside this container. Its readiness group
# includes database and migration checks; an HTTP 200 means all are UP.
exec 3<>/dev/tcp/127.0.0.1/9090
printf 'GET /actuator/health/readiness HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' >&3
IFS= read -r status_line <&3
[[ "$status_line" == *' 200 '* ]]
