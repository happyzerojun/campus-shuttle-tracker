---
name: Spring 설정 자리표시자 함정
description: 필수 환경 변수를 application.yml에서 받을 때 값이 없으면 기동이 실패하도록 만드는 올바른 방법
---

`@ConfigurationProperties`로 바인딩되는 값에 `${ADMIN_PIN}`처럼 기본값 없는 자리표시자를 쓰면, 환경 변수가 없을 때
기동이 실패하지 않고 문자열 `"${ADMIN_PIN}"`이 그대로 값이 된다. `@NotBlank`도 통과한다.

**Why:** 운영에서 변수를 빠뜨리면 관리자 PIN과 토큰 서명 키가 누구나 아는 고정 문자열이 된다. 실제로 jar를 변수 없이 띄워 보고 발견했다.

**How to apply:** 필수 값은 `${VAR:}`(빈 기본값)로 쓰고 `@NotBlank`/`@Size` 검증으로 기동을 막는다. 새 필수 변수를 추가하면
`env -u VAR java -jar ...`로 실제로 기동이 실패하는지 확인한다.
