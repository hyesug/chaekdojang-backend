#!/usr/bin/env bash
# 오래된 journald 파일을 지우기 전에 원본 그대로 보관하고, 검증한 뒤 그 파일만 지운다.
# journalctl --vacuum-* 는 쓰지 않는다(최근 기록이 섞인 파일까지 통째로 지울 수 있다).
#
# 사용법: sudo archive-journal.sh [보관 기준 일수=60]
#   DRY_RUN=1          지울 파일 목록만 출력
#   JOURNAL_DIR        기본 /var/log/journal
#   ARCHIVE_DIR        기본 /var/log/journal-archive
#   FREE_MARGIN_MB     보관 후에도 남아 있어야 할 여유 공간(기본 1024MB)
#
# 대상: 이미 닫힌 저널 파일(이름에 '@'가 있는 *.journal, *.journal~) 중 마지막 수정이 기준 일수보다 오래된 것.
#       현재 쓰는 system.journal, user-*.journal 은 건드리지 않는다.
# 순서: 여유 공간 확인 → 대상 목록·SHA256 기록 → tar.xz 보관 → 보관본에서 파일마다 SHA256을 다시 계산(디스크에 풀지 않음)
#       → 모두 같을 때만 원본 삭제. 중간에 실패하면 이번에 만든 보관본만 지우고 원본은 그대로 둔다.
# 보관본 확인: tar -xJf <보관본> -C /tmp/x && journalctl --file '/tmp/x/**/*.journal'
set -euo pipefail

DAYS="${1:-60}"
JOURNAL_DIR="${JOURNAL_DIR:-/var/log/journal}"
ARCHIVE_DIR="${ARCHIVE_DIR:-/var/log/journal-archive}"
FREE_MARGIN_MB="${FREE_MARGIN_MB:-1024}"
LOCK_FILE="${LOCK_FILE:-/tmp/chaekdojang-archive-journal.lock}"

case "$DAYS" in
  ''|*[!0-9]*) echo "보관 기준 일수는 숫자여야 합니다: $DAYS" >&2; exit 1 ;;
esac
if [ "$DAYS" -lt 7 ]; then
  echo "최근 7일 미만 기록은 정리하지 않습니다: $DAYS" >&2
  exit 1
fi

if command -v flock >/dev/null 2>&1; then
  exec 9>"$LOCK_FILE"
  flock -n 9 || { echo "다른 저널 보관이 진행 중입니다: 건너뜁니다."; exit 0; }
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

# 보관본은 원본보다 커지지 않는다고 보고, 원본 크기 + 여유분이 있어야 시작한다.
free_kb="$(df -Pk "$ARCHIVE_DIR" | awk 'NR==2 {print $4}')"
need_kb=$((total / 1024 + FREE_MARGIN_MB * 1024))
if [ "$free_kb" -lt "$need_kb" ]; then
  echo "여유 공간 부족: 남은 $((free_kb / 1024))MB, 필요 $((need_kb / 1024))MB. 아무것도 바꾸지 않았습니다." >&2
  exit 1
fi

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
archive="$ARCHIVE_DIR/journal-files_${stamp}.tar.xz"
manifest="$ARCHIVE_DIR/journal-files_${stamp}.sha256"
list="$(mktemp)"
done_ok=0
cleanup() {
  rm -f "$list"
  if [ "$done_ok" -ne 1 ]; then
    rm -f "$archive" "$manifest"   # 이번 실행에서 만든 미완성 보관본만 지운다
  fi
}
trap cleanup EXIT

(cd "$JOURNAL_DIR" && sha256sum -- "${files[@]}") > "$manifest"
printf '%s\n' "${files[@]}" > "$list"
low_priority=(nice -n 19)
if command -v ionice >/dev/null 2>&1; then
  low_priority+=(ionice -c3)
fi
"${low_priority[@]}" tar -C "$JOURNAL_DIR" -cJf "$archive" -T "$list"

# 보관본에서 파일을 하나씩 꺼내 해시를 계산한다(표준 출력으로만 풀어서 디스크를 더 쓰지 않음).
while read -r expected name; do
  name="${name#\*}"
  actual="$(tar -xJOf "$archive" -- "$name" | sha256sum | awk '{print $1}')"
  if [ "$actual" != "$expected" ]; then
    echo "보관본 검증 실패($name): 원본을 지우지 않습니다." >&2
    exit 1
  fi
done < "$manifest"

(cd "$ARCHIVE_DIR" && sha256sum "$(basename "$archive")" >> SHA256SUMS)
done_ok=1

for f in "${files[@]}"; do
  rm -f -- "$JOURNAL_DIR/$f"
done
echo "보관: $archive ($(du -h "$archive" | cut -f1)), 원본 ${#files[@]}개 삭제"
