#!/bin/sh
set -eu

if [ "${1:-}" = filter ]; then
  exec awk '
    /"logger":"http\.log\.access/ { next }
    {
      source = "proxy"
      if (/"logger":"tls\.obtain"/) source = "tls.obtain"
      if (/"logger":"tls\.renew"/) source = "tls.renew"
      if (/"level":"error"/) {
        reason = ""
        if (/rateLimited|rate limit/) reason = " rate_limit"
        else if (/DNS problem|NXDOMAIN|:dns/) reason = " dns"
        else if (/unauthorized/) reason = " unauthorized"
        else if (/timeout|timed out/) reason = " timeout"
        else if (/connection refused|:connection/) reason = " connection"
        print "error " source reason
      } else if (source != "proxy") {
        if (/certificate (obtained|renewed) successfully/) print "info " source " success"
        else if (/(obtaining|renewing) certificate/) print "info " source " started"
      } else if (/^Error:/) print "error configuration"
      fflush()
    }'
fi

pipe=$(mktemp -d)/log
mkfifo "$pipe"
sh "$0" filter <"$pipe" &
exec caddy run --config /etc/caddy/Caddyfile --adapter caddyfile >"$pipe" 2>&1
