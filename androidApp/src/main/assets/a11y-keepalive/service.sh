#!/system/bin/sh
# 流光无障碍保活：Root 模块后端。
# 由 KernelSU / Magisk 在开机 late_start 阶段以 root 执行；只处理配置里列出的组件。
# 两件事：仍启用但进程消失 → 重绑；被关闭 / 从列表移除 → 自动加回（开机也先跑一轮）。
MODDIR=${0%/*}
STATE=/data/adb/flowglass
CONF=$STATE/a11y_keepalive.conf
LOG=$STATE/a11y_keepalive.log
PIDFILE=$STATE/a11y_keepalive.pid
INTERVAL=10
THROTTLE=60

mkdir -p "$STATE"

# 单实例：开机脚本与「立即启动」可能同时拉起。
if [ -f "$PIDFILE" ]; then
  old=$(cat "$PIDFILE" 2>/dev/null)
  if [ -n "$old" ] && kill -0 "$old" 2>/dev/null; then exit 0; fi
fi
echo $$ > "$PIDFILE"
trap 'rm -f "$PIDFILE"; exit 0' TERM INT

log() { echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"; }

trim_log() {
  [ -f "$LOG" ] || return 0
  lines=$(wc -l < "$LOG" 2>/dev/null)
  case "$lines" in ''|*[!0-9]*) return 0;; esac
  [ "$lines" -gt 200 ] || return 0
  tail -n 100 "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
}

# 每个组件 60 秒最多写一次；成功时先记账再返回。
stamp_age_ok() {
  stamp="$STATE/last_$(echo "$1" | tr '/.' '__')"
  now=$(date +%s)
  last=$(cat "$stamp" 2>/dev/null || echo 0)
  case "$last" in ''|*[!0-9]*) last=0;; esac
  [ $((now - last)) -ge "$THROTTLE" ] || return 1
  echo "$now" > "$stamp"
  return 0
}

log "started pid=$$"
first=1
while true; do
  # 开机后第一轮不等满一个周期；之后按 INTERVAL 轮询。
  if [ "$first" = 1 ]; then
    sleep 5
    first=0
  else
    sleep "$INTERVAL"
  fi
  [ -f "$CONF" ] || continue
  # 勾选列表是唯一依据：关闭唯一的无障碍服务会连带把系统总开关置 0，这里仍然加回。
  # 要停止请在应用里关闭保活开关（那会清空配置）。
  cur=$(settings get secure enabled_accessibility_services)
  case "$cur" in ''|null) cur="" ;; esac
  changed=0
  while IFS= read -r comp; do
    [ -n "$comp" ] || continue
    pkg=${comp%%/*}
    case ":$cur:" in
      *":$comp:"*)
        # 仍在启用列表：进程还在就认为绑定有效；进程消失才重绑。
        pidof "$pkg" >/dev/null 2>&1 && continue
        stopped=$(dumpsys package "$pkg" 2>/dev/null </dev/null | grep -m1 'stopped=')
        case "$stopped" in *stopped=true*) continue;; esac
        stamp_age_ok "$comp" || continue
        log "rebind $comp"
        without=""
        for c in $(echo "$cur" | tr ':' ' '); do
          [ "$c" = "$comp" ] && continue
          without="${without:+$without:}$c"
        done
        settings put secure enabled_accessibility_services "$without" >/dev/null 2>&1 </dev/null
        sleep 2
        settings put secure enabled_accessibility_services "$cur" >/dev/null 2>&1 </dev/null
        sleep 2
        after=$(settings get secure enabled_accessibility_services </dev/null)
        case ":$after:" in
          *":$comp:"*) ;;
          *) settings put secure enabled_accessibility_services "$cur" >/dev/null 2>&1 </dev/null; log "restore failed $comp";;
        esac
        cur=$(settings get secure enabled_accessibility_services </dev/null)
        case "$cur" in ''|null) cur="" ;; esac
        changed=1
        ;;
      *)
        # 被关闭 / 从列表移除：把勾选的服务加回去（旧版在这里直接跳过）。
        # 应用卸载后不再每轮尝试。注意 while ... done < CONF 会把 conf 变成整个循环的 stdin，
        # pm/dumpsys 继承它时 Binder 调用会失败（cmd: Failed transaction），必须显式关掉。
        pm list packages "$pkg" 2>/dev/null </dev/null | grep -qx "package:$pkg" || { log "missing package $pkg"; continue; }
        stopped=$(dumpsys package "$pkg" 2>/dev/null </dev/null | grep -m1 'stopped=')
        case "$stopped" in *stopped=true*) continue;; esac
        stamp_age_ok "$comp" || continue
        # Android 13+ 的「受限设置」会让系统再次丢弃组件，先放行；旧系统没有该 op，忽略报错。
        appops set "$pkg" ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 </dev/null
        if [ -n "$cur" ]; then next="$cur:$comp"; else next="$comp"; fi
        settings put secure enabled_accessibility_services "$next" >/dev/null 2>&1 </dev/null
        settings put secure accessibility_enabled 1 >/dev/null 2>&1 </dev/null
        sleep 2
        after=$(settings get secure enabled_accessibility_services </dev/null)
        case ":$after:" in
          *":$comp:"*) log "enable $comp" ;;
          *) log "enable failed $comp" ;;
        esac
        cur=$(settings get secure enabled_accessibility_services </dev/null)
        case "$cur" in ''|null) cur="" ;; esac
        changed=1
        ;;
    esac
  done < "$CONF"
  [ "$changed" = 1 ] && trim_log
done
