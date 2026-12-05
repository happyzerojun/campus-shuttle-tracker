#!/usr/bin/env bash
# 개발 서버 실행 (Replit 워크플로가 PORT, BASE_PATH를 주입한다).
set -euo pipefail
cd "$(dirname "$0")/.."

: "${PORT:?PORT 환경 변수가 필요합니다 (워크플로로 실행하세요)}"

# 템플릿 수정이 새로고침만으로 반영되도록 개발에서는 캐시를 끈다.
export THYMELEAF_CACHE="${THYMELEAF_CACHE:-false}"

exec mvn -B -q spring-boot:run
