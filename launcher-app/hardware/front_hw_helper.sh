#!/system/bin/sh
# Root helper: apply Grok Bot LED state and supervise the NFC UID reader.
# Started as root. Survives app restarts. Boot hook restarts it after reboot.

unset LD_LIBRARY_PATH
[ "$(id -u)" = "0" ] || exit 0

BASE_DIR=/data/local/tmp/front-hw
APP_DIR=/data/data/com.tossfront.launcher/files/front_hw
LED_CMD="$APP_DIR/led.cmd"
HW_STATUS="$APP_DIR/hw.status"
NFC_EVENT_APP="$APP_DIR/nfc.event"
NFC_EVENT_HW="$BASE_DIR/nfc.event"
NFC_STATUS="$BASE_DIR/nfc.status"
PID_FILE="$BASE_DIR/helper.pid"
READER="$BASE_DIR/front_nfc_reader"
LOG="$BASE_DIR/helper.log"

mkdir -p "$BASE_DIR" "$APP_DIR"
chmod 777 "$BASE_DIR" "$APP_DIR" 2>/dev/null

if [ -f "$PID_FILE" ]; then
  old=$(cat "$PID_FILE" 2>/dev/null)
  if [ -n "$old" ] && [ "$old" != "$$" ] && kill -0 "$old" 2>/dev/null; then
    exit 0
  fi
fi
echo $$ > "$PID_FILE"

log() {
  echo "$(date +%H:%M:%S) $*" >> "$LOG"
}

read_kv() {
  # $1 file, $2 key
  [ -f "$1" ] || return 1
  sed -n "s/^$2=//p" "$1" | head -n 1
}

max_of() {
  v=$(cat "/sys/class/leds/$1/max_brightness" 2>/dev/null)
  [ -n "$v" ] || v=255
  echo "$v"
}

clamp() {
  val=$1
  max=$2
  [ -n "$val" ] || val=0
  [ "$val" -lt 0 ] 2>/dev/null && val=0
  [ "$val" -gt "$max" ] 2>/dev/null && val=$max
  echo "$val"
}

write_led() {
  r=$1
  g=$2
  b=$3
  echo "$r" > /sys/class/leds/red/brightness 2>/dev/null
  echo "$g" > /sys/class/leds/green/brightness 2>/dev/null
  echo "$b" > /sys/class/leds/blue/brightness 2>/dev/null
  # Payment LED nodes exist only after SP LED init; ignore missing nodes.
  [ -e /sys/class/sunmi/base/led_red ] && echo "$r" > /sys/class/sunmi/base/led_red 2>/dev/null
  [ -e /sys/class/sunmi/base/led_green ] && echo "$g" > /sys/class/sunmi/base/led_green 2>/dev/null
  [ -e /sys/class/sunmi/base/led_blue ] && echo "$b" > /sys/class/sunmi/base/led_blue 2>/dev/null
  if [ -e /sys/class/sunmi/base/led_yellow ]; then
    if [ "$r" -gt 40 ] && [ "$g" -gt 40 ] && [ "$b" -lt 40 ]; then
      echo 1 > /sys/class/sunmi/base/led_yellow 2>/dev/null
    else
      echo 0 > /sys/class/sunmi/base/led_yellow 2>/dev/null
    fi
  fi
}

buzz() {
  [ -e /sys/class/sunmi/base/sp_buzzer ] || return 0
  echo 80 > /sys/class/sunmi/base/sp_buzzer 2>/dev/null
}

MAXR=$(max_of red)
MAXG=$(max_of green)
MAXB=$(max_of blue)

start_reader() {
  [ -x "$READER" ] || return 0
  if [ -f "$BASE_DIR/reader.pid" ]; then
    rp=$(cat "$BASE_DIR/reader.pid" 2>/dev/null)
    if [ -n "$rp" ] && kill -0 "$rp" 2>/dev/null; then
      return 0
    fi
  fi
  enabled=$(read_kv "$APP_DIR/nfc.cfg" enabled)
  [ "$enabled" = "0" ] && return 0
  ln -sf /dev/ttyS3 /dev/ttyMT1 2>/dev/null
  mkdir -p /data/data/com.sunmi.pay.hardware_v3/liteosFS /sdcard/sunmi/libbase "$BASE_DIR"
  chmod 777 /data/data/com.sunmi.pay.hardware_v3 /data/data/com.sunmi.pay.hardware_v3/liteosFS 2>/dev/null
  MODEL=$(read_kv "$APP_DIR/nfc.cfg" model)
  [ -n "$MODEL" ] || MODEL=P2
  LD_LIBRARY_PATH="$BASE_DIR" "$READER" "$BASE_DIR/libbase.so" "$NFC_EVENT_HW" "$NFC_STATUS" "$MODEL" >> "$BASE_DIR/reader.log" 2>&1 &
  echo $! > "$BASE_DIR/reader.pid"
  log "reader started pid=$(cat $BASE_DIR/reader.pid) model=$MODEL"
}

stop_reader() {
  if [ -f "$BASE_DIR/reader.pid" ]; then
    rp=$(cat "$BASE_DIR/reader.pid" 2>/dev/null)
    [ -n "$rp" ] && kill "$rp" 2>/dev/null
    rm -f "$BASE_DIR/reader.pid"
  fi
}

last_event_sig=""
last_rgb=""
phase=0
tick=0

log "helper start"

while true; do
  APP_UID=$(stat -c %u /data/data/com.tossfront.launcher 2>/dev/null)
  mkdir -p "$APP_DIR"
  chmod 777 "$APP_DIR" 2>/dev/null

  enabled_nfc=$(read_kv "$APP_DIR/nfc.cfg" enabled)
  if [ "$enabled_nfc" = "0" ]; then
    stop_reader
  else
    start_reader
  fi

  if [ -f "$APP_DIR/feedback.req" ]; then
    rm -f "$APP_DIR/feedback.req"
    buzz
    write_led 0 "$MAXG" "$MAXB"
    last_rgb="feedback"
  fi

  # Copy a new UID event, but do not buzz here. Status checks and poll
  # retries must stay silent. The buzzer runs only for feedback.req above.
  if [ -f "$NFC_EVENT_HW" ]; then
    sig=$(cat "$NFC_EVENT_HW" 2>/dev/null)
    uid=$(printf '%s\n' "$sig" | sed -n 's/^uid=//p' | head -n 1)
    case "$uid" in
      ""|POLL*) ;;
      *)
        if [ -n "$sig" ] && [ "$sig" != "$last_event_sig" ]; then
          last_event_sig="$sig"
          cp "$NFC_EVENT_HW" "$NFC_EVENT_APP" 2>/dev/null
          chmod 666 "$NFC_EVENT_APP" 2>/dev/null
          log "nfc event copied uid=$uid"
        fi
        ;;
    esac
  fi

  mode=$(read_kv "$LED_CMD" mode)
  r=$(read_kv "$LED_CMD" r)
  g=$(read_kv "$LED_CMD" g)
  b=$(read_kv "$LED_CMD" b)
  period=$(read_kv "$LED_CMD" period)
  led_on=$(read_kv "$LED_CMD" enabled)
  [ -n "$period" ] || period=8
  [ -n "$r" ] || r=0
  [ -n "$g" ] || g=0
  [ -n "$b" ] || b=0

  if [ "$led_on" = "0" ]; then
    out_r=0
    out_g=0
    out_b=0
    applied="off"
  else
    r=$(clamp "$r" "$MAXR")
    g=$(clamp "$g" "$MAXG")
    b=$(clamp "$b" "$MAXB")
    out_r=$r
    out_g=$g
    out_b=$b
    if [ "$mode" = "blink" ] || [ "$mode" = "pulse" ]; then
      phase=$(( (phase + 1) % period ))
      half=$(( period / 2 ))
      [ "$half" -lt 1 ] && half=1
      if [ "$mode" = "blink" ]; then
        if [ "$phase" -ge "$half" ]; then
          out_r=0
          out_g=0
          out_b=0
        fi
      elif [ "$phase" -lt "$half" ]; then
        out_r=$(( r / 4 ))
        out_g=$(( g / 4 ))
        out_b=$(( b / 4 ))
      fi
    fi
    applied="on"
  fi
  rgb="$out_r,$out_g,$out_b"
  if [ "$rgb" != "$last_rgb" ]; then
    write_led "$out_r" "$out_g" "$out_b"
    last_rgb="$rgb"
  fi

  tick=$((tick + 1))
  if [ $((tick % 4)) -eq 0 ]; then
    nfc_state=$(read_kv "$NFC_STATUS" state)
    [ -n "$nfc_state" ] || nfc_state=absent
    nfc_err=$(read_kv "$NFC_STATUS" error)
    nfc_rc=$(read_kv "$NFC_STATUS" rc)
    reader_alive=0
    if [ -f "$BASE_DIR/reader.pid" ]; then
      rp=$(cat "$BASE_DIR/reader.pid" 2>/dev/null)
      if [ -n "$rp" ] && kill -0 "$rp" 2>/dev/null; then
        reader_alive=1
      fi
    fi
    cur_r=$(cat /sys/class/leds/red/brightness 2>/dev/null)
    cur_g=$(cat /sys/class/leds/green/brightness 2>/dev/null)
    cur_b=$(cat /sys/class/leds/blue/brightness 2>/dev/null)
    cat > "$HW_STATUS" <<EOF
helper=1
heartbeat=$(date +%s)
led=$applied
red=${cur_r:-?}
green=${cur_g:-?}
blue=${cur_b:-?}
nfc=$nfc_state
nfcError=${nfc_err}
nfcRc=${nfc_rc}
reader=$reader_alive
EOF
    chmod 666 "$HW_STATUS" 2>/dev/null
    [ -n "$APP_UID" ] && chown "$APP_UID" "$HW_STATUS" "$APP_DIR" 2>/dev/null
  fi

  # Restart reader if it exited unexpectedly.
  if [ "$enabled_nfc" != "0" ] && [ -x "$READER" ]; then
    if [ -f "$BASE_DIR/reader.pid" ]; then
      rp=$(cat "$BASE_DIR/reader.pid" 2>/dev/null)
      if [ -n "$rp" ] && ! kill -0 "$rp" 2>/dev/null; then
        log "reader exited, restarting"
        rm -f "$BASE_DIR/reader.pid"
      fi
    fi
  fi

  usleep 150000 2>/dev/null || sleep 1
done
