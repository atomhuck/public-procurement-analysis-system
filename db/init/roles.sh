#!/bin/sh
# Одинаковая процедура для первого старта и обновления тома с V3.
sh /opt/procurement/ensure-roles.sh
if [ -f /opt/procurement/demo-marker.sh ]; then sh /opt/procurement/demo-marker.sh; fi
