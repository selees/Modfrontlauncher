#!/system/bin/sh
# Stop leftover hardware helper shells and NFC reader processes.
# Do not kill the caller: its command line can mention the helper path.
self=$$
parent=$PPID
for p in /proc/[0-9]*; do
  pid=${p#/proc/}
  [ "$pid" = "$self" ] && continue
  [ "$pid" = "$parent" ] && continue
  cmd=$(tr '\0' ' ' < "$p/cmdline" 2>/dev/null)
  case "$cmd" in
    *front_hw_kill.sh*) continue ;;
    *front_nfc_reader*|*front_hw_helper.sh*)
      kill "$pid" 2>/dev/null
      ;;
  esac
done
sleep 1
rm -f /data/local/tmp/front-hw/helper.pid /data/local/tmp/front-hw/reader.pid
