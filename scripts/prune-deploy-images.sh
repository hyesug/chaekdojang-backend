#!/usr/bin/env bash
# 배포가 끝난 뒤 커밋별 태그 이미지를 정리한다.
# "정상 배포 기록"을 기준으로 지울 이미지를 고른다. 만든 시각 순서는 쓰지 않는다.
#
# 사용법: prune-deploy-images.sh <이미지 저장소> <태그 정규식> <배포 성공 기록 파일> [남길 성공 배포 수=3]
#   운영:     prune-deploy-images.sh ghcr.io/hyesug/chaekdojang-api '[0-9a-f]{40}' deploy_history/success-images.log 3
#   스테이징: prune-deploy-images.sh ghcr.io/hyesug/chaekdojang-api 'staging-[0-9a-f]{40}' deploy_history/success-staging-images.log 3
#   DRY_RUN=1 이면 지울 목록만 출력한다.
#   KEEP_REFS="a:tag b:tag" 로 반드시 남길 태그를 더 지정할 수 있다(기본: chaekdojang-api:local chaekdojang-api:rollback).
#
# 남기는 이미지(이미지 ID 기준)
# - 컨테이너(실행·중지 모두)가 쓰는 이미지
# - KEEP_REFS 태그가 가리키는 이미지(현재 local, 자동 롤백용 rollback)
# - 성공 기록 파일의 최근 N개(= 현재 + 직전 정상 배포 N-1개)
# 실패한 배포 이미지는 성공 기록에 없으므로 정상 이미지 개수에 들어가지 않는다.
#
# 안전장치
# - 성공 기록이 N개보다 적으면 아무것도 지우지 않는다.
# - 태그 단위(docker rmi <저장소:태그>)로만 지우고 -f, prune -a, 볼륨 삭제는 쓰지 않는다.
set -euo pipefail

REPO="${1:?이미지 저장소를 지정하세요}"
PATTERN="${2:?태그 정규식을 지정하세요}"
HISTORY="${3:?배포 성공 기록 파일을 지정하세요}"
KEEP="${4:-3}"
KEEP_REFS="${KEEP_REFS:-chaekdojang-api:local chaekdojang-api:rollback}"

case "$KEEP" in
  ''|*[!0-9]*) echo "남길 개수는 숫자여야 합니다: $KEEP" >&2; exit 1 ;;
esac
if [ "$KEEP" -lt 3 ]; then
  echo "실행 중 이미지와 정상 롤백 이미지 2개를 지키려면 3 이상이어야 합니다: $KEEP" >&2
  exit 1
fi

RECENT_MINUTES="${RECENT_MINUTES:-120}"
LOCK_FILE="${LOCK_FILE:-/tmp/chaekdojang-prune-images.lock}"

# 같은 서버에서 정리가 겹치지 않게 한다(배포 작업이 취소돼도 서버의 SSM 명령은 계속 돌 수 있음).
if command -v flock >/dev/null 2>&1; then
  exec 9>"$LOCK_FILE"
  if ! flock -n 9; then
    echo "다른 이미지 정리가 진행 중입니다: 건너뜁니다."
    exit 0
  fi
fi

image_id() {
  sudo docker image inspect -f '{{.Id}}' "$1" 2>/dev/null || true
}

# 최근 RECENT_MINUTES 안에 받았거나 태그한 이미지는 지우지 않는다.
# 동시에 진행 중인 다른 배포가 막 받은 이미지(아직 성공 기록 전)를 지우는 일을 막는다.
recently_tagged() {
  local t now ts
  t="$(sudo docker image inspect -f '{{.Metadata.LastTagTime}}' "$1" 2>/dev/null || true)"
  case "$t" in ''|0001-01-01*) return 1 ;; esac
  t="${t%% +*}"   # "2026-11-19 14:27:35.123 +0000 UTC" → "2026-11-19 14:27:35.123"
  t="${t%%.*}"    # 소수 초 제거
  ts="$(TZ=UTC date -d "$t" +%s 2>/dev/null || true)"
  # 시각을 해석하지 못하면 안전하게 "최근"으로 보고 지우지 않는다.
  case "$ts" in ''|*[!0-9]*) return 0 ;; esac
  now="$(date +%s)"
  [ $((now - ts)) -lt $((RECENT_MINUTES * 60)) ]
}

if [ ! -f "$HISTORY" ]; then
  echo "성공 기록 없음($HISTORY): 지우지 않습니다."
  exit 0
fi

# 성공 기록에서 같은 이미지가 여러 번 나와도 한 번으로 센다(최근 순).
recent_success="$(grep -v '^[[:space:]]*$' "$HISTORY" | tac | awk '!seen[$0]++' | head -n "$KEEP")"
recent_count="$(printf '%s\n' "$recent_success" | grep -c . || true)"
if [ "$recent_count" -lt "$KEEP" ]; then
  echo "성공 기록이 ${recent_count}개라 ${KEEP}개보다 적습니다: 지우지 않습니다."
  exit 0
fi

keep_ids=""
add_keep() {
  local id
  id="$(image_id "$1")"
  if [ -n "$id" ]; then
    keep_ids="$keep_ids $id"
    echo "keep $1"
  fi
}

for cid in $(sudo docker ps -aq); do
  keep_ids="$keep_ids $(sudo docker inspect -f '{{.Image}}' "$cid")"
done
for ref in $KEEP_REFS; do add_keep "$ref"; done
while read -r ref; do
  [ -n "$ref" ] && add_keep "$ref"
done <<EOF_RECENT
$recent_success
EOF_RECENT

# 정상 배포 이미지(성공 기록 최근 N개)가 서버에 실제로 남아 있는지 확인한다.
present=0
while read -r ref; do
  [ -n "$(image_id "$ref")" ] && present=$((present + 1))
done <<EOF_CHECK
$recent_success
EOF_CHECK
if [ "$present" -lt "$KEEP" ]; then
  echo "성공 기록 이미지 중 서버에 ${present}개만 있습니다: 지우지 않습니다."
  exit 0
fi

sudo docker images "$REPO" --format '{{.Tag}}' \
  | grep -E "^${PATTERN}\$" \
  | while read -r tag; do
      ref="$REPO:$tag"
      id="$(image_id "$ref")"
      case " $keep_ids " in
        *" $id "*) continue ;;
      esac
      if recently_tagged "$ref"; then
        echo "keep (최근 ${RECENT_MINUTES}분 안에 받은 이미지) $ref"
        continue
      fi
      if [ "${DRY_RUN:-0}" = "1" ]; then
        echo "dry-run remove $ref"
      elif sudo docker rmi "$ref" >/dev/null; then
        echo "removed $ref"
      else
        echo "skip $ref"
      fi
    done
