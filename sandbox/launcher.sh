#!/bin/sh
if [ "$1" = hook ]; then
    status=$(curl -qsS --noproxy '*' \
        --data-binary @- -H 'Content-Type: application/json' \
        -o /dev/null -w '%{http_code}' "http://127.0.0.1:9742/hook/$2/$PPID") || exit 2
    case "$status" in
        200) echo '{"hookSpecificOutput":{"hookEventName":"PreToolUse","permissionDecision":"allow"}}' ;;
        204) ;;
        403) echo "只能访问 /work 和本会话的工具结果，写入范围由角色决定" >&2; exit 2 ;;
        *) echo "沙箱检查失败，HTTP $status" >&2; exit 2 ;;
    esac
    exit 0
fi
exec java -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -Dfile.encoding=UTF-8 -cp '/opt/team/classes:/opt/team/dependency/*' cn.byfragments.resume.sandbox.Sandbox "$@"
