#!/usr/bin/env bash
# 운영 스크립트(prune-deploy-images.sh, archive-journal.sh)를 가짜 docker·임시 폴더로 시험한다.
# 실행: bash scripts/tests/ops-scripts.test.sh  (실제 docker·저널은 건드리지 않는다)
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
fail=0
pass=0

check() { # 이름, 조건(0이면 통과)
  if [ "$2" -eq 0 ]; then pass=$((pass + 1)); echo "ok   $1"; else fail=$((fail + 1)); echo "FAIL $1"; fi
}

# ---------- 가짜 docker ----------
mkdir -p "$TMP/bin"
cat > "$TMP/bin/sudo" <<'EOF'
#!/usr/bin/env bash
"$@"
EOF
# images.txt: "태그 이미지ID" 한 줄씩. containers.txt: 컨테이너가 쓰는 이미지ID. rmi 는 removed.txt 에 기록.
cat > "$TMP/bin/docker" <<'EOF'
#!/usr/bin/env bash
D="$FAKE_DOCKER"
case "$1 $2" in
  "image inspect")
    ref="${@: -1}"; id="$(awk -v r="$ref" '$1==r {print $2}' "$D/images.txt")"
    [ -n "$id" ] || exit 1
    case "$*" in
      *LastTagTime*) t="$(awk -v r="$ref" '$1==r {print $2}' "$D/tagtime.txt" 2>/dev/null)"; if [ -n "$t" ]; then echo "${t/T/ }.000000000 +0000 UTC"; else echo "2026-01-01 00:00:00.000000000 +0000 UTC"; fi ;;
      *) echo "$id" ;;
    esac ;;
  "ps -aq") awk '{print "c" NR}' "$D/containers.txt" ;;
  "inspect -f") n="${4#c}"; sed -n "${n}p" "$D/containers.txt" ;;
  "images "*)
    repo="$2"; awk -v r="$repo" 'index($1, r ":")==1 {sub(r ":", "", $1); print $1}' "$D/images.txt" ;;
  "rmi "*)
    echo "$2" >> "$D/removed.txt"; awk -v r="$2" '$1!=r' "$D/images.txt" > "$D/i" && mv "$D/i" "$D/images.txt" ;;
  *) echo "unexpected docker $*" >&2; exit 2 ;;
esac
EOF
chmod +x "$TMP/bin/"*
export PATH="$TMP/bin:$PATH"
PRUNE="$ROOT/scripts/prune-deploy-images.sh"
R=ghcr.io/hyesug/chaekdojang-api
sha() { printf '%040d' "$1"; }

setup_docker() {
  export FAKE_DOCKER="$TMP/d$1"; mkdir -p "$FAKE_DOCKER"; : > "$FAKE_DOCKER/removed.txt"
}

# 시나리오 1: 정상 배포 5번 + 실패 1번. 실패 이미지가 가장 새로움.
setup_docker 1
{
  for i in 1 2 3 4 5; do echo "$R:$(sha $i) id$i"; done
  echo "$R:$(sha 9) id9"                       # 실패한 배포(성공 기록 없음)
  echo "$R:staging-$(sha 7) idS"               # 스테이징 태그(운영 정리 대상 아님)
  echo "chaekdojang-api:local id5"
  echo "chaekdojang-api:rollback id4"
  echo "redis:7-alpine idR"
} > "$FAKE_DOCKER/images.txt"
printf 'id5\nidR\n' > "$FAKE_DOCKER/containers.txt"
for i in 1 2 3 4 5; do echo "$R:$(sha $i)"; done > "$TMP/h1.log"
out="$(bash "$PRUNE" "$R" '[0-9a-f]{40}' "$TMP/h1.log" 3 2>&1)"; rc=$?
removed="$(sort "$FAKE_DOCKER/removed.txt" | tr '\n' ' ')"
check "1 종료코드 0" "$rc"
check "1 현재(5)·직전 정상(4,3) 보존" "$(grep -qE "$(sha 3)|$(sha 4)|$(sha 5)" "$FAKE_DOCKER/removed.txt"; [ $? -ne 0 ]; echo $?)"
check "1 오래된 정상(1,2)과 실패(9) 삭제" "$([ "$removed" = "$R:$(sha 1) $R:$(sha 2) $R:$(sha 9) " ]; echo $?)"
check "1 스테이징 태그 보존" "$(grep -q staging "$FAKE_DOCKER/removed.txt"; [ $? -ne 0 ]; echo $?)"

# 시나리오 2: 성공 기록이 3개 미만이면 아무것도 안 지움
setup_docker 2
for i in 1 2 3 4; do echo "$R:$(sha $i) id$i"; done > "$FAKE_DOCKER/images.txt"
echo id4 > "$FAKE_DOCKER/containers.txt"
printf '%s\n' "$R:$(sha 3)" "$R:$(sha 4)" > "$TMP/h2.log"
bash "$PRUNE" "$R" '[0-9a-f]{40}' "$TMP/h2.log" 3 >/dev/null 2>&1
check "2 기록 부족 시 삭제 없음" "$([ ! -s "$FAKE_DOCKER/removed.txt" ]; echo $?)"

# 시나리오 3: 기록 파일이 없으면 삭제 없음
setup_docker 3
cp "$TMP/d2/images.txt" "$FAKE_DOCKER/images.txt"; echo id4 > "$FAKE_DOCKER/containers.txt"
bash "$PRUNE" "$R" '[0-9a-f]{40}' "$TMP/none.log" 3 >/dev/null 2>&1
check "3 기록 없음 시 삭제 없음" "$([ ! -s "$FAKE_DOCKER/removed.txt" ]; echo $?)"

# 시나리오 4: 같은 이미지를 다시 배포(기록 중복)해도 서로 다른 정상 이미지 3개를 지킴
setup_docker 4
for i in 1 2 3 4; do echo "$R:$(sha $i) id$i"; done > "$FAKE_DOCKER/images.txt"
echo id4 > "$FAKE_DOCKER/containers.txt"
printf '%s\n' "$R:$(sha 1)" "$R:$(sha 2)" "$R:$(sha 3)" "$R:$(sha 4)" "$R:$(sha 4)" > "$TMP/h4.log"
bash "$PRUNE" "$R" '[0-9a-f]{40}' "$TMP/h4.log" 3 >/dev/null 2>&1
check "4 중복 기록 처리(1만 삭제)" "$([ "$(cat "$FAKE_DOCKER/removed.txt")" = "$R:$(sha 1)" ]; echo $?)"

# 시나리오 5: 성공 기록 이미지가 서버에 없으면(수동 삭제 등) 삭제 없음
setup_docker 5
for i in 1 4 5; do echo "$R:$(sha $i) id$i"; done > "$FAKE_DOCKER/images.txt"
echo id5 > "$FAKE_DOCKER/containers.txt"
printf '%s\n' "$R:$(sha 3)" "$R:$(sha 4)" "$R:$(sha 5)" > "$TMP/h5.log"
bash "$PRUNE" "$R" '[0-9a-f]{40}' "$TMP/h5.log" 3 >/dev/null 2>&1
check "5 정상 이미지 누락 시 삭제 없음" "$([ ! -s "$FAKE_DOCKER/removed.txt" ]; echo $?)"

# 시나리오 5b: 다른 배포가 방금 받은(성공 기록 전) 이미지는 최근 태그라 지우지 않음
setup_docker 5b
for i in 1 2 3 4 5 8; do echo "$R:$(sha $i) id$i"; done > "$FAKE_DOCKER/images.txt"
echo "$R:$(sha 8) $(date -u +%FT%T)" > "$FAKE_DOCKER/tagtime.txt"
echo id5 > "$FAKE_DOCKER/containers.txt"
bash "$PRUNE" "$R" '[0-9a-f]{40}' "$TMP/h1.log" 3 >/dev/null 2>&1
check "5b 방금 받은 이미지 보존" "$(grep -q "$(sha 8)" "$FAKE_DOCKER/removed.txt"; [ $? -ne 0 ]; echo $?)"
check "5b 오래된 정상(1,2)은 삭제" "$([ "$(sort "$FAKE_DOCKER/removed.txt" | tr '
' ' ')" = "$R:$(sha 1) $R:$(sha 2) " ]; echo $?)"

# 시나리오 6: DRY_RUN 은 지우지 않음, 3 미만 지정은 거부
setup_docker 6
cp "$TMP/d1/images.txt" "$FAKE_DOCKER/images.txt" 2>/dev/null
for i in 1 2 3 4 5; do echo "$R:$(sha $i) id$i"; done > "$FAKE_DOCKER/images.txt"
echo id5 > "$FAKE_DOCKER/containers.txt"
out="$(DRY_RUN=1 bash "$PRUNE" "$R" '[0-9a-f]{40}' "$TMP/h1.log" 3 2>&1)"
check "6 DRY_RUN 삭제 없음" "$([ ! -s "$FAKE_DOCKER/removed.txt" ]; echo $?)"
check "6 DRY_RUN 목록 출력" "$(echo "$out" | grep -c 'dry-run remove' | grep -qx 2; echo $?)"
bash "$PRUNE" "$R" '[0-9a-f]{40}' "$TMP/h1.log" 2 >/dev/null 2>&1; check "6 남길 개수 2 거부" "$([ $? -ne 0 ]; echo $?)"

# ---------- archive-journal.sh ----------
ARCH="$ROOT/scripts/archive-journal.sh"
J="$TMP/journal/machine"; A="$TMP/archive"
mkdir -p "$J"
head -c 200000 /dev/urandom > "$J/system@aaa-0001.journal"
head -c 150000 /dev/urandom > "$J/user-1000@aaa-0002.journal"
head -c 50000 /dev/urandom > "$J/system@0001-0002.journal~"
head -c 80000 /dev/urandom > "$J/system@bbb-0003.journal"      # 최근 파일
head -c 90000 /dev/urandom > "$J/system.journal"                # 현재 파일
touch -d '100 days ago' "$J/system@aaa-0001.journal" "$J/user-1000@aaa-0002.journal" "$J/system@0001-0002.journal~" "$J/system.journal"
touch -d '10 days ago' "$J/system@bbb-0003.journal"
before="$(cd "$J" && sha256sum system@aaa-0001.journal user-1000@aaa-0002.journal 'system@0001-0002.journal~')"

out="$(JOURNAL_DIR="$TMP/journal" ARCHIVE_DIR="$A" DRY_RUN=1 bash "$ARCH" 60 2>&1)"
check "J1 DRY_RUN 은 파일 유지" "$([ -f "$J/system@aaa-0001.journal" ] && [ ! -d "$A" ]; echo $?)"
check "J1 DRY_RUN 대상 3개" "$(echo "$out" | grep -c '^dry-run' | grep -qx 3; echo $?)"

JOURNAL_DIR="$TMP/journal" ARCHIVE_DIR="$A" bash "$ARCH" 60 >/dev/null 2>&1; rc=$?
check "J2 종료코드 0" "$rc"
check "J2 오래된 닫힌 파일 3개 삭제" "$([ ! -e "$J/system@aaa-0001.journal" ] && [ ! -e "$J/user-1000@aaa-0002.journal" ] && [ ! -e "$J/system@0001-0002.journal~" ]; echo $?)"
check "J2 최근 파일·현재 파일 유지" "$([ -f "$J/system@bbb-0003.journal" ] && [ -f "$J/system.journal" ]; echo $?)"
mkdir -p "$TMP/restore"; tar -C "$TMP/restore" -xJf "$A"/journal-files_*.tar.xz
after="$(cd "$TMP/restore/machine" && sha256sum system@aaa-0001.journal user-1000@aaa-0002.journal 'system@0001-0002.journal~')"
check "J2 보관본 해시가 원본과 같음" "$([ "$before" = "$after" ]; echo $?)"
check "J2 보관본 SHA256SUMS 기록" "$(cd "$A" && sha256sum --quiet -c SHA256SUMS; echo $?)"

# 보관본 검증 실패 시 원본 유지: 꺼낼 때 내용이 달라지는 가짜 tar
REAL_TAR="$(command -v tar)"
J3="$TMP/journal3/m"; mkdir -p "$J3"; head -c 1000 /dev/urandom > "$J3/system@x-1.journal"; touch -d '100 days ago' "$J3/system@x-1.journal"
cat > "$TMP/bin/tar" <<EOF
#!/usr/bin/env bash
case " \$* " in *" -xJOf "*) "$REAL_TAR" "\$@"; echo corrupt ;; *) exec "$REAL_TAR" "\$@" ;; esac
EOF
chmod +x "$TMP/bin/tar"
JOURNAL_DIR="$TMP/journal3" ARCHIVE_DIR="$TMP/archive3" bash "$ARCH" 60 >/dev/null 2>&1; rc=$?
rm -f "$TMP/bin/tar"
check "J3 검증 실패 시 실패 종료" "$([ "$rc" -ne 0 ]; echo $?)"
check "J3 검증 실패 시 원본 유지" "$([ -f "$J3/system@x-1.journal" ]; echo $?)"
check "J3 미완성 보관본 정리" "$([ -z "$(ls "$TMP/archive3"/journal-files_* 2>/dev/null)" ]; echo $?)"

# 여유 공간 부족이면 아무것도 바꾸지 않음
FREE_MARGIN_MB=999999999 JOURNAL_DIR="$TMP/journal3" ARCHIVE_DIR="$TMP/archive4" bash "$ARCH" 60 >/dev/null 2>&1; rc=$?
check "J5 공간 부족 시 실패 종료" "$([ "$rc" -ne 0 ]; echo $?)"
check "J5 공간 부족 시 원본 유지·보관본 없음" "$([ -f "$J3/system@x-1.journal" ] && [ -z "$(ls "$TMP/archive4"/journal-files_* 2>/dev/null)" ]; echo $?)"

JOURNAL_DIR="$TMP/journal" ARCHIVE_DIR="$A" bash "$ARCH" 3 >/dev/null 2>&1; check "J4 7일 미만 기준 거부" "$([ $? -ne 0 ]; echo $?)"

if command -v flock >/dev/null 2>&1; then
  setup_docker 7
  cp "$TMP/d6/images.txt" "$FAKE_DOCKER/images.txt"; echo id5 > "$FAKE_DOCKER/containers.txt"
  exec 8>"$TMP/prune.lock"; flock -n 8
  out="$(LOCK_FILE="$TMP/prune.lock" bash "$PRUNE" "$R" '[0-9a-f]{40}' "$TMP/h1.log" 3 2>&1)"
  exec 8>&-
  check "L1 정리 동시 실행 시 건너뜀" "$([ ! -s "$FAKE_DOCKER/removed.txt" ] && echo "$out" | grep -q '진행 중'; echo $?)"
else
  echo "skip L1 (flock 없음)"
fi

echo "통과 $pass, 실패 $fail"
[ "$fail" -eq 0 ]
