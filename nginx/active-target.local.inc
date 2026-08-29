# Local (non-Docker) equivalent of active-target.inc.
#
#   set $active_target "127.0.0.1:8081";   BLUE v1
#   set $active_target "127.0.0.1:8082";   GREEN v2
#
# Edit the line, then run: nginx -s reload
set $active_target "127.0.0.1:8081";