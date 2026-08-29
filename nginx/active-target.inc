# ---------------------------------------------------------------------------
# WHERE PRODUCTION TRAFFIC GOES. This is the cutover, and it is one line.
#
# Rewritten by scripts/switch-traffic.ps1 and applied with `nginx -s reload`.
# A reload is not a restart: the master process starts workers with the new
# config for new connections, and lets the old workers finish the requests they
# are already holding before they exit. Nothing in flight is dropped, and the
# listening socket is never closed - which is why the load generator sees zero
# failed requests across the switch.
#
# Valid values:
#   set $active_target "blue:8081";     BLUE v1  - legacy deployment
#   set $active_target "green:8082";    GREEN v2 - new deployment
# ---------------------------------------------------------------------------
set $active_target "green:8082";