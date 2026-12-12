#!/system/bin/sh
# Restart the hardware helper after boot and keep it running.
BASE_DIR=/data/local/tmp/front-hw
# Wireless ADB does not stay on 5555 across reboot unless it is enabled again.
setprop persist.internet_adb_enable 1
setprop service.adb.tcp.port 5555
sleep 12
while true; do
  alive=0
  if [ -f "$BASE_DIR/helper.pid" ]; then
    pid=$(cat "$BASE_DIR/helper.pid" 2>/dev/null)
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
      alive=1
    fi
  fi
  if [ "$alive" = "0" ] && [ -f "$BASE_DIR/front_hw_helper.sh" ]; then
    setsid /system/bin/sh "$BASE_DIR/front_hw_helper.sh" </dev/null >/data/local/tmp/front-hw/helper.stdout 2>&1 &
  fi
  sleep 8
done
