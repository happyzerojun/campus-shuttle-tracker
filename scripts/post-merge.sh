#!/bin/bash
set -e
pnpm install --frozen-lockfile
# 셔틀 서비스(Spring Boot)의 스키마 원본은 artifacts/shuttle/db/schema.sql 이다.
# 멱등(IF NOT EXISTS)이라 반복 실행해도 안전하다.
# 주의: Drizzle push(`pnpm --filter db push`)는 여기서 실행하지 않는다.
# lib/db 스키마가 비어 있어, 실행하면 셔틀 테이블을 지우려고 한다.
pnpm --filter @workspace/shuttle run db:apply
