#!/usr/bin/env bash
# db/schema.sql을 개발 DB에 적용한다. 멱등(IF NOT EXISTS)이라 반복 실행해도 안전하다.
# 운영 DB에는 실행하지 않는다: 운영 스키마는 Replit Publish가 개발 DB와의 차이를 계산해 반영한다.
set -euo pipefail
cd "$(dirname "$0")/.."

: "${DATABASE_URL:?DATABASE_URL 환경 변수가 필요합니다}"

psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -f db/schema.sql
echo "schema applied"
