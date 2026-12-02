#!/usr/bin/env bash
# 배포가 끝난 뒤, 커밋별 태그가 붙은 API 이미지를 최신 N개만 남기고 나머지 태그를 지운다.
#
# 사용법: prune-deploy-images.sh <이미지 저장소> <태그 정규식> [남길 개수=3]
#   운영:     prune-deploy-images.sh ghcr.io/hyesug/chaekdojang-api '[0-9a-f]{40}' 3
#   스테이징: prune-deploy-images.sh ghcr.io/hyesug/chaekdojang-api 'staging-[0-9a-f]{40}' 3
#   DRY_RUN=1 이면 지울 목록만 출력한다.
#
# 안전장치
# - 태그 단위(docker rmi <저장소:태그>)로만 지우고 -f 를 쓰지 않는다.
#   다른 태그(local, rollback)가 붙은 이미지는 태그만 떨어지고 이미지는 남는다.
# - 컨테이너가 쓰는 태그는 건너뛴다.
# - 볼륨·컨테이너·다른 저장소 이미지는 건드리지 않는다. prune -a 를 쓰지 않는다.
set -euo pipefail

REPO="${1:?이미지 저장소를 지정하세요}"
PATTERN="${2:?태그 정규식을 지정하세요}"
KEEP="${3:-3}"

case "$KEEP" in
  ''|*[!0-9]*) echo "남길 개수는 숫자여야 합니다: $KEEP" >&2; exit 1 ;;
esac
if [ "$KEEP" -lt 3 ]; then
  echo "실행 중 이미지와 직전 배포 2개를 지키려면 3개 이상 남겨야 합니다: $KEEP" >&2
  exit 1
fi

in_use="$(sudo docker ps -a --format '{{.Image}}')"

sudo docker images "$REPO" --format '{{.CreatedAt}}|{{.Tag}}' \
  | grep -E "\|${PATTERN}\$" \
  | sort -r \
  | awk -F'|' -v keep="$KEEP" 'NR > keep { print $2 }' \
  | while read -r tag; do
      ref="$REPO:$tag"
      if printf '%s\n' "$in_use" | grep -qxF "$ref"; then
        echo "keep (컨테이너 사용 중) $ref"
        continue
      fi
      if [ "${DRY_RUN:-0}" = "1" ]; then
        echo "dry-run remove $ref"
        continue
      fi
      if sudo docker rmi "$ref" >/dev/null; then
        echo "removed $ref"
      else
        echo "skip $ref"
      fi
    done
