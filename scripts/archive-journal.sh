#!/usr/bin/env bash
# 오래된 journald 파일을 지우기 전에 원본 그대로 보관하고, 검증한 뒤 그 파일만 지운다.
# journalctl --vacuum-* 는 쓰지 않는다(최근 기록이 섞인 파일까지 통째로 지울 수 있다).
#
# 사용법: sudo archive-journal.sh [보관 기준 일수=60]
#   DRY_RUN=1          지울 파일 목록만 출력
#   JOURNAL_DIR        기본 /var/log/journal
#   ARCHIVE_DIR        기본 /var/log/journal-archive
#
# 대상: 이미 닫힌 저널 파일(이름에 '@'가 있는 *.journal, *.journal~) 중 마지막 수정이 기준 일수보다 오래된 것.
#       현재 쓰는 system.journal, user-*.journal 은 건드리지 않는다.
# 순서: 대상 목록·SHA256 기록 → tar.xz 보관 → 보관본에서 파일마다 SHA256 다시 계산해 비교 → 모두 같을 때만 원본 삭제.
# 보관본 확인: tar -xJf <보관본> -C /tmp/x && journalctl --file '/tmp/x/**/*.journal'
set -euo pipefail

DAYS="${1:-60}"
JOURNAL_DIR="${JOURNAL_DIR:-/var/log/journal}"
ARCHIVE_DIR="${ARCHIVE_DIR:-/var/log/journal-archive}"

case "$DAYS" in
  ''|*[!0-9]*) echo "보관 기준 일수는 숫자여야 합니다: $DAYS" >&2; exit 1 ;;
esac
if [ "$DAYS" -lt 7 ]; then
  echo "최근 7일 미만 기록은 정리하지 않습니다: $DAYS" >&2
  exit 1
fi

mapfile -t files < <(
  find "$JOURNAL_DIR" -type f \( -name '*@*.journal' -o -name '*@*.journal~' \) -mtime +"$DAYS" -printf '%P\n' | sort
)

if [ "${#files[@]}" -eq 0 ]; then
  echo "정리할 저널 파일이 없습니다(기준 ${DAYS}일)."
  exit 0
fi

total=0
for f in "${files[@]}"; do
  total=$((total + $(stat -c %s "$JOURNAL_DIR/$f")))
done
echo "대상 ${#files[@]}개, $((total / 1048576))MB (기준 ${DAYS}일)"

if [ "${DRY_RUN:-0}" = "1" ]; then
  printf 'dry-run %s\n' "${files[@]}"
  exit 0
fi

mkdir -p "$ARCHIVE_DIR"
chmod 750 "$ARCHIVE_DIR"
stamp="$(date -u +%Y%m%dT%H%M%SZ)"
archive="$ARCHIVE_DIR/journal-files_${stamp}.tar.xz"
manifest="$ARCHIVE_DIR/journal-files_${stamp}.sha256"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

(cd "$JOURNAL_DIR" && sha256sum -- "${files[@]}") > "$manifest"
printf '%s\n' "${files[@]}" > "$work/list"
low_priority=(nice -n 19)
if command -v ionice >/dev/null 2>&1; then
  low_priority+=(ionice -c3)
fi
"${low_priority[@]}" tar -C "$JOURNAL_DIR" -cJf "$archive" -T "$work/list"

# 보관본을 풀어서 파일마다 해시를 다시 계산한다.
mkdir "$work/x"
tar -C "$work/x" -xJf "$archive"
if ! (cd "$work/x" && sha256sum --quiet -c "$manifest"); then
  echo "보관본 검증 실패: 원본을 지우지 않습니다. ($archive)" >&2
  exit 1
fi
(cd "$ARCHIVE_DIR" && sha256sum "$(basename "$archive")" >> SHA256SUMS)

for f in "${files[@]}"; do
  rm -f -- "$JOURNAL_DIR/$f"
done
echo "보관: $archive ($(du -h "$archive" | cut -f1)), 원본 ${#files[@]}개 삭제"
