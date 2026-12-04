#!/system/bin/sh
# 流光无障碍保活：Root 模块后端。
# 由 KernelSU / Magisk 在开机 late_start 阶段以 root 执行；只处理配置里列出的组件。
# 两件事：仍启用但进程消失 → 重绑；被关闭 / 从列表移除 → 自动加回（开机也先跑一轮）。
case "$0" in
  */*) MODDIR=${0%/*} ;;
  *) MODDIR=$(pwd) ;;
esac
STATE=/data/adb/flowglass
CONF=$STATE/a11y_keepalive.conf
LOG=$STATE/a11y_keepalive.log
PIDFILE=$STATE/a11y_keepalive.pid
INTERVAL=10
THROTTLE=60

mkdir -p "$STATE"

# 单实例：开机脚本与「立即启动」可能同时拉起。PID 可能被系统复用，
# 只有命令行确实是本模块 service.sh 的进程才算已有实例。
module_pid() {
  [ -n "$1" ] || return 1
  kill -0 "$1" 2>/dev/null || return 1
  # 以启动路径或当前目录两种形式核对 service.sh，兼容绝对路径启动与测试/相对启动。
  for candidate in "$MODDIR/service.sh" "$(pwd)/service.sh"; do
    tr '\000' '\n' < "/proc/$1/cmdline" 2>/dev/null | grep -Fxq "$candidate" && return 0
  done
  return 1
}
if [ -f "$PIDFILE" ]; then
  old=$(cat "$PIDFILE" 2>/dev/null)
  if module_pid "$old"; then exit 0; fi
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

valid_component() {
  case "$1" in
    *:*|*[[:space:]]*|*/*/*) return 1 ;;
    ?*/?*) return 0 ;;
    *) return 1 ;;
  esac
}

# settings get 返回一行；保留行末，区别成功读到空值与命令没有输出。
# 键从未写入时系统返回字面 null，这是已确认的空表；错误文本或不完整的列表
# 都不是可据以修改的快照。
read_enabled() {
  record=$(settings get secure enabled_accessibility_services </dev/null 2>&1 && printf '.') || return 1
  case "$record" in *'
.') cur=${record%??} ;; *) return 1 ;; esac
  case "$cur" in null) cur='' ;; esac
  parts=${cur:+$cur:}
  while [ -n "$parts" ]; do
    valid_component "${parts%%:*}" || return 1
    parts=${parts#*:}
  done
}

checked() { grep -Fxq -e "$1" "$CONF" 2>/dev/null; }

# settings 没有原子比较写入。写前复核准备修改的原值及此刻的勾选；
# 发现冲突就放弃本次操作，不用较早的快照重试。
still_current() { read_enabled && [ "$cur" = "$1" ] && checked "$2"; }
put_list() {
  still_current "$1" "$3" || return 1
  settings put secure enabled_accessibility_services "$2" >/dev/null 2>&1 </dev/null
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
  while IFS= read -r comp; do
    valid_component "$comp" && checked "$comp" && read_enabled || continue
    pkg=${comp%%/*}
    case ":$cur:" in
      *":$comp:"*)
        # 仍在启用列表：进程还在就认为绑定有效；进程消失才重绑。
        pidof "$pkg" >/dev/null 2>&1 && continue
        stopped=$(dumpsys package "$pkg" 2>/dev/null </dev/null | grep -m1 'stopped=')
        case "$stopped" in *stopped=true*) continue;; esac
        stamp_age_ok "$comp" || continue
        without=""
        rest=$cur:
        while [ -n "$rest" ]; do
          c=${rest%%:*}
          rest=${rest#*:}
          [ "$c" = "$comp" ] && continue
          without="${without:+$without:}$c"
        done
        put_list "$cur" "$without" "$comp" || continue
        log "rebind $comp"
        sleep 2
        # 等待期间其他项可能已经增删，只对最新列表补回仍勾选的目标。
        read_enabled || continue
        case ":$cur:" in *":$comp:"*) continue ;; esac
        put_list "$cur" "${cur:+$cur:}$comp" "$comp" || continue
        sleep 2
        read_enabled || continue
        case ":$cur:" in
          *":$comp:"*) ;;
          *) log "restore failed $comp" ;;
        esac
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
        still_current "$cur" "$comp" || continue
        appops set "$pkg" ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 </dev/null
        put_list "$cur" "${cur:+$cur:}$comp" "$comp" || continue
        read_enabled && checked "$comp" || continue
        case ":$cur:" in *":$comp:"*) ;; *) continue ;; esac
        settings put secure accessibility_enabled 1 >/dev/null 2>&1 </dev/null
        sleep 2
        read_enabled || continue
        case ":$cur:" in
          *":$comp:"*) log "enable $comp" ;;
          *) log "enable failed $comp" ;;
        esac
        ;;
    esac
  done < "$CONF"
  # 每一轮结束都裁剪：已卸载的目标每轮只写一行 missing package，不依赖 changed 也能限住。
  trim_log
done
