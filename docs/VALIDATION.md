# 서버 검증 결과

[현재 상태](CONTEXT.md) · [재현 절차](API_TESTING.md) · [배포 체크리스트](DEPLOYMENT.md) · [수집기 검증](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/VALIDATION.md)

## 2026-12-26 비공개 스테이징 리허설

서버 `07a000f` 기반 배포 후보를 Java 21에서 검증했다. **외부 공개는 보류한다.** 실제 대상의 접근 제어, HTTPS, 계정과 백업은 확인하지 않았다. 아래 결과는 격리 환경에 한정한다.

- **회귀** · `mvnw.cmd -B -Pdb-test verify`에서 기본 111개와 통합 82개가 실패·건너뜀 없이 통과했다. 아래 이전 점검의 실제 공급사 호출과 보관 상품 재생은 이번에 반복하지 않았다.
- **기동 보호** · 실제 JAR에서 문서 익명 공개, Hibernate 자동 생성, Flyway 활성화, 요청 제한 해제를 각각 설정했다. 네 경우 모두 Hikari 연결 풀을 시작하기 전에 실패했다.
- **복원** · PostgreSQL 16 전용 컨테이너에서 마이그레이션 계정으로 V1~V13을 적용하고 검증했다. V1에 필요한 DB CREATE 권한을 회수하고 스키마 소유자를 실행 계정으로 지정하면 권한 스크립트가 거부하는 것을 확인했다. 별도 실행 계정에 권한을 부여하고 테스트 회원이 있는 DB를 덤프해 다른 DB에 복원했다.
- **기본 동작** · 복원본에 비소유 계정으로 `prod` JAR를 연결했다. 가입 403, 비인증 Swagger·OpenAPI 401, 로그인·토큰 교체·마이페이지·관심상품 목록·로그아웃 200, 로그아웃 후 재발급 401을 확인했다. 허용한 origin의 사전 요청은 200, 다른 origin은 403이었다. 실제 공급사와 SMTP에는 연결하지 않았다.

## 2026-12-26 배포 전 로컬 점검

서버 `9b9a69b`와 Collector `807217b`를 기반으로 한 두 작업본을 확인했다. **외부 공개는 보류한다.** 실제 고객 데이터 없이 로컬에서 기동했으며 원격 배포와 운영 DB 변경은 수행하지 않았다.

### 기존 빌드와 통합 회귀

Java 21에서 `mvnw.cmd -B -Pdb-test verify`를 실행했다. 기본 102개와 PostgreSQL 16 통합 81개가 실패·건너뜀 없이 통과했다. 의존성 변경 후에도 같은 결과를 확인했다. V13 신규 설치와 기존 스키마 업그레이드, 중복 가입 차단, 토큰 교체, 무료 사용량 동시성, 리포트 수정 및 삭제 후 추적 중단을 포함한다.

- **보관 데이터** · 오너클랜 상품 20개를 격리 DB에 재생했다. 부모와 옵션의 시간 차이를 보존해 테스트 시각으로 옮기고 공통 옵션 가격을 대조했다. 최신 상품 수집 성공으로 집계하지 않았다.
- **모의 응답** · URL 분석 → 리포트 → 선택 옵션의 관심상품 등록 → 가격 변동·품절 알림 → 삭제 후 추적 중단을 확인했다. 실시간 공급처 변동은 검증 대상에 남는다.
- **테스트 메일** · 로컬 STARTTLS 서버와 임시 인증서를 사용했다. 재입고 알림 두 건 중 동의 계정만 한 건 수신했고 거부 계정은 발송 없이 대기열에서 빠졌다. 외부 수신자에게 발송하지 않았다.

### 실제 API와 로컬 JAR

격리 DB에 `dbdev`로 테스트 계정을 준비한 뒤 같은 DB로 최종 JAR를 `prod`에서 실행했다. Spring 업무 DB는 격리 DB 생성 계정을 썼다. 별도 임시 역할로 Collector 발행본 조회와 로컬 공동 예약을 검증했다. 대상 서버의 최소 권한과 HTTPS는 별도 확인이 필요하다.

| 항목 | 결과 |
| --- | --- |
| 인증·접근 | 가입 403/C006, 비인증 OpenAPI 401, 허용한 테스트 origin의 사전 요청 200. 로그인·마이페이지·토큰 재발급·로그아웃 200 |
| 정밀분석 | 텀블러 분석이 202로 접수돼 7단계 완료. 쿠팡 검색과 네이버 광고·트렌드 응답으로 리포트 생성. 두 번 조회한 뒤에도 무료 잔여 3→2 유지. 최초 실패 건은 3→3 유지 |
| 스크리닝 | 회원·비회원과 쇼핑 반응 모두 200. 일일 예산 60% 이내일 때 추세를 수신했고 이후에는 추세만 생략했다. |
| 공급 추천 | 도매매 4개 ID·순위·가격이 SQL과 일치했다. 옵션 완전성이 확인되지 않은 실제 도매매 URL은 503/R003으로 중단했다. |
| 시장 홈 | 쿠팡 주방용품 89개 ID 순서 및 네이버 테스트 테마 5·6·8의 각 10개 키워드 순서가 SQL과 일치했다. 같은 날짜의 비교 API도 테마별 10개를 반환했다. |
| 반복 요청 | 한 IP에서 선행 요청 후 8개 동시 작업으로 카테고리 조회 130회. 94회 성공, 36회 429/C013 및 Retry-After 반환. 전달 헤더를 바꿔도 제한이 적용됐다. 운영 부하 용량은 측정하지 않았다. |

첫 실호출에서 정밀분석이 5단계에서 실패하고 쇼핑 조회가 503을 반환했다. 공동 예약 함수가 초당 한도 소진을 간격 제한보다 먼저 반환할 수 있었다. 두 클라이언트가 다음 초에 예약을 다시 확인하도록 수정한 뒤 같은 입력이 성공했다. 공급사 HTTP 오류를 재전송하는 동작은 추가하지 않았다.

### 공개 전 남은 일

1. 오너클랜의 실제 목록·상세 조회가 시간 초과됐다. 공급처 응답이 회복되면 최신 상품으로 추천을 발행하고 두 공급처의 완전한 상품으로 URL 분석과 옵션 변경, 알림까지 재검증한다. 도매매 응답에 없는 옵션 완전성은 추정하지 않는다.
2. Spring Boot 4.1.4로 빌드한 배포 후보의 PostgreSQL 연동과 기동을 다시 검증한다.

### Spring 의존성 보안 검사

Spring Boot 4.1.4, Framework 7.0.12, Security 7.1.4로 전환했다. Maven 런타임 의존성 114개와 실행 JAR의 BOOT-INF/lib 라이브러리 103개를 각각 [OSV 일괄 조회](https://google.github.io/osv.dev/post-v1-querybatch/)로 확인한 결과 아래 기존 공지 9건을 포함해 일치하는 공지가 없었다. 배포 시점에 다시 조회한다.

| 이전 버전 | 전환 전 공지 |
| --- | --- |
| Boot autoconfigure 3.5.16 | [GHSA-qrf8-rpgm-gx6r](https://osv.dev/vulnerability/GHSA-qrf8-rpgm-gx6r) |
| Spring beans 6.2.19 | [GHSA-96vf-qc2m-7q49](https://osv.dev/vulnerability/GHSA-96vf-qc2m-7q49) |
| Spring web 6.2.19 | [GHSA-53cv-4frm-9p27](https://osv.dev/vulnerability/GHSA-53cv-4frm-9p27), [GHSA-549f-4rpc-3rw9](https://osv.dev/vulnerability/GHSA-549f-4rpc-3rw9) |
| Spring webmvc 6.2.19 | [GHSA-cqhh-73qg-8434](https://osv.dev/vulnerability/GHSA-cqhh-73qg-8434), [GHSA-j9f9-w8pj-32f8](https://osv.dev/vulnerability/GHSA-j9f9-w8pj-32f8), [GHSA-pc63-qcmh-9cmg](https://osv.dev/vulnerability/GHSA-pc63-qcmh-9cmg) |
| Security core·web 6.5.11 | 공통 [GHSA-vj7f-9q44-g5xv](https://osv.dev/vulnerability/GHSA-vj7f-9q44-g5xv), web [GHSA-jvvm-h938-83p5](https://osv.dev/vulnerability/GHSA-jvvm-h938-83p5) |

### 보안 공지와 현재 사용 범위

- Boot 경로 매칭과 Security 표현식 관련 공지는 `EndpointRequest`, `PathRequest`, `ELRequestMatcher`를 대상으로 한다. 현재 [보안 설정](../src/main/java/com/chozy/server/common/security/SecurityConfiguration.java)은 메서드와 경로를 명시하며 해당 API를 직접 사용하지 않는다.
- [민감값 비교 공지](https://spring.io/security/cve-2026-59276/)의 Digest 인증, KeyBasedPersistenceTokenService, Password4j 인코더, 메모리 OAuth2 인가 서버는 사용하지 않는다. 현재 인증은 BCrypt와 서명된 JWT를 사용한다.
- [바인딩 공지](https://spring.io/security/cve-2026-59282/)의 자동 확장 리스트와 사용자 지정 속성 경로 조합을 찾지 못했다. MVC에서 선언적 바인딩을 적용하고 중첩 경로 자동 확장을 껐다.
- 나머지 5건의 조건인 Jetty WebFlux 어댑터, EscapedErrors HTML 렌더링, XsltView, 함수형 SSE와 뷰 조각 SSE는 현재 Tomcat MVC JSON API에서 사용하지 않는다.

이 검토는 현재 소스와 설정을 기준으로 한다. 의존성의 패치 적용이나 모든 간접 호출 경로에 대한 안전성 보증을 의미하지 않는다.

## 이전 검증의 범위

- **직접 입력 실데이터** (11월 27일): 데이터랩 응답 형식 수정 후 작업 2가 7단계로 완료됐다. 리포트 1에 쿠팡 시장가·네이버 검색량·일간 및 월간 트렌드를 저장했다. 무료 잔여는 3회에서 2회로 줄고 재조회 후 유지됐다. 공동 예약 증가량은 쿠팡 검색 1회, 검색광고 1회, 데이터랩 2회였다. 실패한 분석의 리포트·사용량 미기록도 확인했다. [재현 절차](API_TESTING.md#직접-입력-정밀분석-실데이터-검증)
- **배포 리허설** (11월 28일): 격리 PostgreSQL에서 전용 계정으로 V1~V12를 적용하고, 비소유 런타임 계정으로 `prod` JAR를 기동했다. 별도 Collector 로그인으로 두 소싱처의 완료 발행본을 대조했고, 로그인·토큰 재발급 및 로그아웃·마이페이지, 일반 가입 차단, CORS, OpenAPI 비활성화, 외부 분석 비활성 시 503과 사용량 보존을 확인했다. 원격 배포 대상 연결은 대기 중이다. [배포 후보 검증](API_TESTING.md#배포-후보-검증)
- **홈 공급 추천** (11월 28일): PostgreSQL 16.15 격리 DB에서 오너클랜 백업 상품 5,240개와 도매매 보관 상세 응답 5개를 재생해 각각 1,494개와 1개를 발행했다. Spring 전용 로그인으로 두 소싱처의 기본 목록과 `size=1` 응답을 SQL 결과와 대조해 시각·순위·상품 필드가 일치했다. 발행 전 빈 결과와 발송 소요일 `0.4` 보존도 확인했다. 스테이징·운영 발행본은 별도 검증 대상이다. [재현 절차](API_TESTING.md#홈-공급-추천-발행본-검증)
- **홈 시장 발행본** (11월 26일): Collector DDL을 적용한 PostgreSQL 16.16에서 컬럼 읽기 전용 로그인으로 베스트·시즌·비교 API를 확인했다. 발행 완료 여부, 기본·명시 선택, 전일 비교 결측, 같은 기준일의 중복 제거와 권한 오류를 다뤘다.
