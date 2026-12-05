#!/usr/bin/env bash
# 부하 테스트가 만든 차량(이름이 "부하테스트-"로 시작)과 그 운행·위치 이력을 개발 DB에서 지운다.
# 운행 기록이 있는 차량은 관리자 API로 지울 수 없어 SQL로 지운다. 개발 DB 전용.
set -euo pipefail
: "${DATABASE_URL:?DATABASE_URL 환경 변수가 필요합니다}"

# 서버가 메모리에 모아 둔 위치 이력을 DB에 쓰는 주기(5초)가 한 번 지나가길 기다린다.
# 먼저 지우면 뒤늦게 저장되는 이력이 "없는 운행"을 가리키게 된다.
sleep 6
psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -q <<'SQL'
BEGIN;
CREATE TEMP TABLE load_bus ON COMMIT DROP AS SELECT id FROM bus WHERE name LIKE '부하테스트-%';
DELETE FROM location_history WHERE bus_id IN (SELECT id FROM load_bus);
DELETE FROM bus_location_latest WHERE bus_id IN (SELECT id FROM load_bus);
DELETE FROM trip WHERE bus_id IN (SELECT id FROM load_bus);
DELETE FROM bus WHERE id IN (SELECT id FROM load_bus);
SELECT '삭제한 시험용 차량 수: ' || (SELECT count(*) FROM load_bus) AS result;
COMMIT;
SQL
