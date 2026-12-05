---
name: 로그인 뒤 화면 검증 방법
description: PIN 로그인 뒤에만 보이는 관리자/기사 화면을 실제 브라우저로 확인한 방법
---

스크린샷 도구는 로그인을 할 수 없어 `/admin`, `/driver`는 로그인 폼만 찍힌다.

`/repl/tools/bin/chromium`이 있다. `--headless=new --no-sandbox --remote-debugging-port=<포트>`로 띄우고
Node 내장 `WebSocket`으로 CDP에 붙어 `Runtime.evaluate`(입력·클릭), `Page.captureScreenshot`,
`Emulation.setGeolocationOverride` + `Browser.grantPermissions`(기사 화면 위치), `Page.javascriptDialogOpening`(confirm 수락)을 쓰면
로그인 뒤 흐름을 끝까지 눌러 볼 수 있다. 접속 주소는 `http://localhost:80`.

**Why:** 별도 테스트 도구 설치 없이 몇 분 안에 관리자 등록/수정/삭제, 시뮬레이터, 기사 운행 흐름을 확인할 수 있었다.

**How to apply:** 임시 스크립트는 `/tmp`에 두고 저장소에 넣지 않는다. 틀린 PIN 로그인의 401은 브라우저 로그에 오류로 찍히지만 정상이다.
