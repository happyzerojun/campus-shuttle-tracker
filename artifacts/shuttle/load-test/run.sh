#!/usr/bin/env bash
# 부하 테스트 1회 실행: k6를 돌리면서 서버 프로세스와 k6가 쓴 CPU 시간을 함께 잰다.
#
#   ./run.sh <결과이름> [k6 환경값...]
#   예) ./run.sh spec-300                      # 버스 20대·5초 주기, 학생 300명, 60초
#       ./run.sh stress BUSES=100 SEND_INTERVAL_S=1 STUDENTS=300
#
# 결과는 results/<결과이름>.json 에 남는다. 끝나면 ./cleanup.sh 로 시험용 데이터를 지운다.
set -euo pipefail
cd "$(dirname "$0")"

name="${1:?결과 이름을 주세요 (예: spec-300)}"
shift
: "${ADMIN_PIN:?ADMIN_PIN 환경 변수가 필요합니다}"
base_url="${BASE_URL:-http://localhost:23133}"
port="${base_url##*:}"

env_args=(-e "RUN_NAME=$name" -e "BASE_URL=$base_url")
for kv in "$@"; do env_args+=(-e "$kv"); done

server_pid="$(lsof -ti "tcp:$port" -sTCP:LISTEN 2>/dev/null | head -1 || true)"
ticks() { awk '{print $14 + $15}' "/proc/$1/stat"; }
hz="$(getconf CLK_TCK)"

mkdir -p results
[ -n "$server_pid" ] && server_before="$(ticks "$server_pid")"
started="$(date +%s.%N)"
k6 run --quiet --no-usage-report "${env_args[@]}" shuttle-load.js > "results/$name.stdout" 2> "results/$name.stderr" &
k6_pid=$!
k6_ticks=0
while kill -0 "$k6_pid" 2>/dev/null; do
  k6_ticks="$(ticks "$k6_pid" 2>/dev/null || echo "$k6_ticks")"
  sleep 1
done
wait "$k6_pid" || echo "k6 종료 코드: $?" >&2
elapsed="$(echo "$(date +%s.%N) - $started" | bc)"

cat "results/$name.stdout"
grep -v '^$' "results/$name.stderr" | tail -5 >&2 || true
rm -f "results/$name.stdout" "results/$name.stderr"
if [ -n "$server_pid" ]; then
  server_cpu="$(echo "scale=2; ($(ticks "$server_pid") - $server_before) / $hz / $elapsed" | bc)"
else
  server_cpu="측정 불가"
fi
k6_cpu="$(echo "scale=2; $k6_ticks / $hz / $elapsed" | bc)"
# 차량 등록·정리 구간까지 포함한 전체 실행 시간 기준의 평균값이다.
echo "CPU(평균 코어 수, 전체 ${elapsed%.*}초 기준): 서버=$server_cpu  k6=$k6_cpu  / 머신 코어 $(nproc)개"
