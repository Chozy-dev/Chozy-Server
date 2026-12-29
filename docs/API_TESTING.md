# Spring API 테스트

[검증 결과](VALIDATION.md)는 별도로 관리합니다. 배포 순서와 중단 조건은 [배포 체크리스트](DEPLOYMENT.md)에 있습니다. 여기서는 [홈 추천 대조](#홈-공급-추천-발행본-검증), [실데이터 분석](#직접-입력-정밀분석-실데이터-검증), [개발용 Swagger](#swagger에서-개발-api-테스트) 절차를 확인할 수 있습니다.

## 배포 후보 검증

1. 배포할 소스에서 `mvnw.cmd -B -Pdb-test verify`를 실행합니다. 격리 PostgreSQL로 신규 설치와 기존 데이터의 스키마 업그레이드를 확인합니다. [StagingDeploymentIT](../src/test/java/com/chozy/server/StagingDeploymentIT.java)는 실제 JAR에서 문서 공개·요청 제한 해제·Hibernate 자동 변경·Flyway 실행을 각각 설정해 DB 연결 풀 시작 전에 기동이 중단되는지 확인합니다. 전용 컨테이너 안에서 V13 적용, 관리자 및 과도한 권한이 있는 계정 거부, 실행 권한 적용, `pg_dump`와 별도 DB로의 `pg_restore`를 수행합니다. [설정 예시](../deploy/staging.env.example)를 읽고 임시 포트·테스트 origin·임시 자격증명으로 패키징한 JAR를 실행합니다. 이 테스트만 재현하려면 `.\mvnw.cmd -B -Pdb-test '-Dtest=DatabaseSafetyTest' '-Dit.test=StagingDeploymentIT' verify`를 사용합니다.
2. 배포 대상 DB의 적용 이력과 복구점을 확인한 뒤 필요한 Spring 마이그레이션을 전용 계정으로 적용합니다. Spring은 `prod`와 런타임 계정으로 기동합니다. Collector 조회 계정과 Spring 업무 DB 계정은 각각의 접속 설정을 사용합니다. [DB 권한과 마이그레이션](BACKEND.md#collector와-postgresql-경계)
3. 배포 대상 주소에서 테스트 계정으로 로그인, 토큰 재발급, 마이페이지 조회를 확인합니다. 실제 프론트 origin의 CORS와 공개 설정도 확인합니다. 홈 추천을 켠다면 두 소싱처의 실제 발행본을 [홈 공급 추천 발행본 검증](#홈-공급-추천-발행본-검증)에 따라 확인합니다.
4. 직접 입력 정밀분석을 켠다면 해당 환경의 공동 예산 정책과 예약 권한을 확인하고 [실데이터 검증](#직접-입력-정밀분석-실데이터-검증)을 실행합니다. 로컬에서 보관 데이터를 재생한 결과는 배포 대상의 실제 자격증명·발행본 검증과 구분해 기록합니다.

### 새 연결의 스테이징 점검

- V13 적용 후 Spring 계정에 관심상품과 알림 갱신, `chozy.favorite_observations` 조회·삽입 권한을 확인합니다. DB 변경 전 복구점을 확보하고 문제가 생기면 작업 스위치를 끄고 이전 서버 빌드로 되돌립니다. 이력 테이블이나 기존 열을 삭제하지 않습니다.
- [README 설정표](../README.md#운영-연동-설정)의 홈 기능 두 가지와 `APP_HOME_VERIFY_ON_STARTUP=true`를 함께 켜면 두 소싱처 상품, 쿠팡 상품, 네이버 키워드 및 같은 기준일의 비교 대상이 있어야 기동을 마칩니다. 발행 시각이 운영 기준에 맞는지도 따로 확인합니다.
- 시장 분석과 `APP_MARKET_VERIFY_ON_STARTUP=true`를 켜면 예약·차단 함수 권한과 공동 정책을 읽기만 합니다. 스크리닝을 켜면 쇼핑 정책과 예산 사용량 조회 권한도 검사합니다. API 키의 유효성은 이 검사로 확인할 수 없습니다.
- `CHOZY_CATALOG_DB_*`에는 별도 읽기 전용 로그인을 지정합니다. [카탈로그 조회문](../src/main/java/com/chozy/server/analysis/service/CollectorProductCatalog.java)의 두 테이블에 사용한 열만 허용합니다. 원본 JSON과 쓰기 권한은 필요 없습니다. 도매매와 오너클랜 각각에 대해 최근 24시간 이내의 완전한 상품으로 판별 → 옵션 선택 → 분석 → 리포트 수정 순으로 확인합니다. 수집되지 않은 상품이나 가격 미확정 옵션은 503이어야 합니다.
- 비회원·회원 스크리닝과 쇼핑 반응을 검증합니다. 공개 전 프록시에서 과도한 반복 요청을 제한하고 공동 호출량을 확인합니다. 관심상품은 테스트 회원에 한정한 격리 환경에서 공급가·품절·재입고, 설정 해제와 삭제 후 알림 중단을 확인합니다. 이메일은 실제 수신자에게 전달되지 않는 테스트 SMTP에서 먼저 검증합니다.

### 보관 상품 재생

기본 DB 테스트는 자체 데이터를 사용합니다. 추가로 격리 DB에서 오너클랜 상품을 재생하려면 검증용 JSON 파일 경로를 환경변수 `CHOZY_TEST_REPLAY`로 지정합니다. 최상위 `products`와 `options` 배열에는 [테스트용 테이블](../src/test/java/com/chozy/server/analysis/service/CollectorProductCatalogDatabaseIT.java)에 정의된 열만 담습니다. 전체 옵션의 가격이 같고 판매 가능한 상품을 사용합니다. 원본 수집 시각과 옵션 관측 시각의 차이는 보존하고 기준 시각만 테스트 트랜잭션 시각에 맞춥니다. 테스트 파일은 저장소 밖에 보관하고 검증 후 제거합니다.

## 홈 공급 추천 발행본 검증

Collector가 점수 계산을 마치고 완료 발행한 상품을 스테이징 또는 격리 사본에서 확인합니다. Spring은 조회할 때 Collector DB의 완료 발행본을 읽습니다. 이 검증에는 소싱처 동기화 API 호출이 필요하지 않습니다.

1. 추천 조회에 사용할 Spring 전용 로그인으로 Collector DB에 접속합니다. DB·로그인이 검증 대상과 일치하고 `can_execute`가 `true`인지 확인합니다.

   ```sql
   SELECT current_database(), current_user,
          has_function_privilege(
            current_user, to_regprocedure('public.read_supply_home(text,integer)'), 'EXECUTE'
          ) AS can_execute;
   ```

2. 같은 로그인으로 소싱처별 발행본을 조회합니다. 두 호출은 읽기 전용 트랜잭션에서도 실행할 수 있습니다.

   ```sql
   SELECT public.read_supply_home('DOMEME', 10);
   SELECT public.read_supply_home('OWNERCLAN', 10);
   ```

3. Spring에 `APP_HOME_RECOMMENDATIONS_ENABLED=true`와 [.env.example](../.env.example)의 `CHOZY_RECOMMENDATIONS_DB_*` 설정을 주입합니다. 로그인 토큰 없이 `GET /home/products/recommended?source=DOMEME`, `GET /home/products/recommended?source=OWNERCLAN`을 호출합니다. HTTP 200 응답에서 `updatedAt`이 SQL 결과와 같은 시각인지, `items`의 상품·순위와 소수 발송 소요일·NULL 지표가 일치하는지 대조합니다. `size=1`에서도 해당 소싱처의 1위가 반환되는지 확인합니다.
4. SQL 결과가 NULL이면 완료 발행본이 없으므로 HTTP 200에서 `updatedAt: null`, `items: []`가 반환됩니다. 실제 상품 검증을 완료하려면 Collector가 상품이 포함된 배치를 발행한 뒤 다시 대조합니다. 완료본의 상품 수가 0이면 갱신 시각과 빈 배열이 함께 반환됩니다. H001/503이면 추천 설정과 전용 로그인의 DB 연결·함수 실행 권한부터 확인합니다.

## 직접 입력 정밀분석 실데이터 검증

### 활성화 전 확인

1. 검증 전용 Spring 업무 DB에서 Flyway V13 적용을 확인합니다. `dbdev`는 기동 시 개발 DB에 대기 중인 migration을 적용합니다. `database`를 사용하면 대상 DB의 적용 이력을 미리 확인합니다. 시장 분석 워커는 활성화되면 기존 작업도 가져갈 수 있으므로 `chozy.manual_analysis_jobs`에 `PENDING`·`PROCESSING` 작업이 없고 검증 중 신규 접수가 테스트 회원으로 제한되는 환경을 사용합니다.
2. 승인된 공동 호출 한도 DB에 **Spring 전용 로그인**으로 접속합니다. 아래 조회로 대상 DB, 로그인과 두 함수의 접근 권한을 확인합니다. 두 행 모두 함수가 존재하고 `public_schema_usage`·`can_execute`가 `true`여야 합니다. 함수 실행 권한 확인에는 실제 예약이나 차단 호출이 필요하지 않습니다.

   ```sql
   SELECT current_database(), session_user;

   WITH budget_functions(signature) AS (
     VALUES ('public.reserve_api_call(text,text,boolean)'),
            ('public.block_api_account(text,text)')
   )
   SELECT signature,
          to_regprocedure(signature) IS NOT NULL AS function_exists,
          has_schema_privilege(session_user, 'public', 'USAGE') AS public_schema_usage,
          coalesce(has_function_privilege(session_user, to_regprocedure(signature), 'EXECUTE'), false)
            AS can_execute
   FROM budget_functions;
   ```
3. 같은 키의 다른 호출을 멈추고 [공동 정책](API_USAGE.md#chozy-내부-호출-예산)과 실제 공급사 잔량을 확인합니다. 기존 계정 별칭을 `CHOZY_MARKET_COUPANG_ACCOUNT`와 `CHOZY_MARKET_NAVER_ACCOUNT`에 지정합니다. 쿠팡 `default`, 네이버 독립 `ad`, `hub`와 하위 `trend`를 확인하고 스크리닝에는 `shopping`도 연결합니다. 필요한 정책 모두 `platform_integrated=true`이고 차단되지 않아야 합니다.
4. 위 조건을 확인한 후 [.env.example](../.env.example)의 시장 분석 설정과 `APP_ANALYSIS_MARKET_ENABLED=true`를 검증 인스턴스에 주입합니다. Spring Boot는 환경 파일을 자동으로 읽지 않습니다. 기존 로컬 설정이 `NAVER_SEARCHAD_*`·`NAVER_API_HUB_*`를 사용한다면 [.env.example](../.env.example)의 `NAVER_AD_*`·`NAVER_HUB_*` 이름으로 주입합니다. 공동 예산 DB와 공급처 연동은 실제 작업에서 확인합니다.

정책이 없는 검증 DB에서는 관리자 계정으로 정책을 등록한다. `platform_integrated=true`는 검증에서 사용하는 호출 경로가 실제로 공동 예약을 거칠 때 설정한다. 운영 예산은 서비스 트래픽과 공급사 한도를 확인한 뒤 별도로 산정한다.

### 한 건 실행과 판정

1. 테스트 회원의 JWT로 `GET /home/report-usage`를 조회해 `period`, `usedCount`, `remainingCount`를 기록합니다. 같은 집계 기간에 전후를 비교할 수 있고 잔여 사용량이 있는 회원으로 `POST /search/analyses/manual`을 한 번 요청합니다. 아래는 요청 형식 예시입니다. 실제 검증에는 시장 데이터가 나올 것으로 예상하는 상품을 선택합니다.

   ```json
   {
     "productName": "스테인리스 텀블러 500ml",
     "wholesalePrice": 8000,
     "shippingFee": 3000,
     "hasPricePolicy": false,
     "keyword": "텀블러"
   }
   ```
2. HTTP 202와 `data.analysisId`를 확인하고 `GET /search/analyses/{analysisId}/status`를 조회합니다. 대기 0, 작업 시작 1, 키워드 조회 4, 시장 데이터 조회 5는 조회 시점에 따라 건너뛸 수 있습니다. 완료는 `COMPLETED`, `currentStep: 7`, `reportId`로 확인합니다. `FAILED`이면 작업 ID, 마지막 단계, 실패 시각과 공동 정책 상태를 기록하고 원인을 확인한 뒤 새 요청 여부를 결정합니다.
3. `GET /search/reports/{reportId}`에서 작업 ID, 시장 표본과 시장가, 네이버 트렌드, 계산 대기나 결측 안내를 확인합니다. 필요하면 `PATCH /search/reports/{reportId}/inputs`로 `coupangCategoryCode`와 시장가가 없을 때의 `expectedSellingPrice`를 입력합니다. 정상 완료 시 `usedCount`는 1 증가하고 `remainingCount`는 1 감소해야 합니다. 재조회·추가 입력 후에도 그 값이 유지되는지 확인합니다. 데이터랩 일일 예산 소진으로 트렌드·지속성이 제외된 완료 건과 실패 건은 사용량이 유지돼야 합니다. 소진과 공급처 제한 응답은 격리 회귀에서 재현합니다.
4. 공동 예산 운영자와 실행 전후의 계정·API별 예약량을 같은 집계 구간에서 대조합니다. 캐시가 비어 있는 정상 수행의 기대값은 [Spring 요청당 호출량](API_USAGE.md#spring-요청당-호출량)과 대조합니다. 다른 작업의 동시 예약이나 구간 경계가 섞이면 시각과 집계 구간을 함께 기록합니다. 검증 기록에는 요청 시각, 작업·리포트 ID, 예약량과 차감량을 남깁니다.

## Swagger에서 개발 API 테스트

Swagger에서 인증·회원·홈·검색·리포트·관심상품·알림 API를 테스트하려면 기존 [격리 개발 DB](../README.md#격리-개발-db-실행)를 실행하고 `dbdev`로 Spring을 기동합니다. Swagger를 활성화하는 추가 플래그는 필요 없습니다. DB 없이 실행하는 `dev`에서는 공개 쇼핑인사이트 분야, 쿠팡 대분류·기본 수수료율(`GET /search/coupang-categories`), 지원하지 않는 상품 URL의 직접 입력 안내를 확인할 수 있습니다. 상품·옵션 조회 제공자 또는 정밀분석 엔진이 필요한 요청은 연결 전까지 R003/503을 반환합니다. 리포트 상세·의견·관심상품 등록에는 본인의 저장된 리포트가 필요합니다.

`GET /search/categories`는 로그인 없이 호출할 수 있습니다. `POST /search/screenings`에 Bearer 토큰을 붙이면 성공 결과가 회원 최근 기록에 저장됩니다. 스크리닝과 쇼핑 반응 계산에 필요한 네이버 데이터 연결 전에는 S001/503을 반환합니다.

`GET /home/products/recommended?source=DOMEME`는 로그인 없이 호출할 수 있습니다. 소싱처는 `DOMEME`, `OWNERCLAN` 중 하나이며 `size`를 생략하면 10개까지 요청합니다. `dbdev` 또는 `database`에서 [.env.example](../.env.example)의 추천 조회 설정과 `APP_HOME_RECOMMENDATIONS_ENABLED=true`를 주입하면 Collector의 최신 완료 발행본을 읽습니다. Collector DB 로그인에는 `public.read_supply_home(text, integer)` 실행 권한이 필요합니다. 설정 전에는 H001/503을 반환합니다.

홈 시장 조회에는 `APP_HOME_MARKET_PUBLICATIONS_ENABLED=true`와 [.env.example](../.env.example)의 접속 설정을 사용합니다. [읽기 권한](HOME.md#collector-조회와-읽기-권한)과 [카테고리 기본값 및 비교 계약](HOME.md#홈-쿠팡-베스트-상품-조회)을 참고합니다.

`dbdev` Swagger에서 회원탈퇴를 테스트하려면 테스트용 회원으로 로그인하고 `DELETE /my/account`에 현재 비밀번호를 `password`로 보냅니다. 성공하면 해당 계정의 로그인과 기존 토큰 사용이 차단됩니다.

본인 완료 리포트의 `PATCH /search/reports/{reportId}/inputs`에 `{"cpc": 0}`을 보내 등급을 다시 계산하거나 `{"cpc": null}`로 CPC를 초기화할 수 있습니다. 수정 결과는 리포트 상세에서 확인됩니다.

- API 기본 주소 `http://localhost:8080`
- Swagger UI [http://localhost:8080/swagger-ui/index.html](http://localhost:8080/swagger-ui/index.html)
- OpenAPI 3.1 JSON [http://localhost:8080/v3/api-docs](http://localhost:8080/v3/api-docs)

IntelliJ의 Active profiles는 `dbdev`로 지정하고, 기존 DB 비밀번호와 32바이트 이상 Base64 개발 JWT 키를 `CHOZY_DEV_DB_PASSWORD`와 `JWT_SECRET_BASE64`로 주입합니다. 아래 PowerShell 예시는 `.env.dbdev`에 있는 따옴표 없는 `CHOZY_DEV_DB_PASSWORD=값` 항목을 사용합니다. 서버 재시작 후 기존 토큰을 유지하려면 보관한 개발 JWT 키를 다시 주입합니다.

```powershell
$passwordLine = Get-Content -LiteralPath .env.dbdev | Where-Object { $_ -match '^CHOZY_DEV_DB_PASSWORD=' } |
    Select-Object -First 1
if (-not $passwordLine) { throw 'CHOZY_DEV_DB_PASSWORD가 .env.dbdev에 없습니다.' }
$env:CHOZY_DEV_DB_PASSWORD = ($passwordLine -split '=', 2)[1].Trim()
if (-not $env:JWT_SECRET_BASE64) {
    $jwtKey = New-Object byte[] 32
    $random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $random.GetBytes($jwtKey) } finally { $random.Dispose() }
    $env:JWT_SECRET_BASE64 = [Convert]::ToBase64String($jwtKey)
}
# Swagger UI는 같은 origin을 사용합니다. 아래는 별도로 실행하는 프론트엔드용 예시입니다.
$env:CORS_ALLOWED_ORIGINS='http://localhost:3000,http://localhost:5173'
.\mvnw.cmd spring-boot:run '-Dspring-boot.run.profiles=dbdev' '-Dspring-boot.run.arguments=--server.address=127.0.0.1'
```

1. Swagger의 `POST /auth/signup`과 `POST /auth/login`에서 **Try it out → Execute**를 실행합니다. 사용 중인 개발 계정이 있으면 가입을 생략합니다.
2. 로그인 응답의 `data.accessToken` 값만 **Authorize → bearerAuth**에 입력합니다. Swagger가 `Authorization: Bearer <accessToken>` 헤더를 붙입니다.
3. `GET /my/dashboard`나 `GET /home/report-usage`에서 **Try it out → Execute**를 실행합니다. 새로고침하면 Swagger 인증 입력은 유지되지 않습니다.
4. `POST /auth/reissue`는 Access 헤더 없이 본문에 `refreshToken`을 보냅니다. 성공하면 새 Access와 Refresh를 저장하고 Swagger의 **Authorize** 값도 교체합니다. `POST /auth/logout`은 Access 헤더와 Refresh 본문을 모두 받습니다. 비밀번호 변경 성공 후에는 기존 토큰을 지우고 다시 로그인합니다.

CORS는 `CORS_ALLOWED_ORIGINS`에 실제 프론트엔드 origin을 쉼표로 구분해 설정합니다. 스킴·호스트·포트가 정확히 일치해야 하므로 `localhost`와 `127.0.0.1`을 각각 사용한다면 별도로 등록합니다. `Authorization`, `Content-Type`, `Accept` 헤더를 허용하며 쿠키 자격 증명은 사용하지 않습니다. 운영 프로필의 Swagger 기본값은 비활성입니다.

가입 예시:

```json
{
  "loginId": "chozy123",
  "password": "ExamplePassword123!",
  "nickname": "초보셀러",
  "email": "chozy123@example.com",
  "termsAgreed": true,
  "privacyAgreed": true
}
```

일반 가입은 본인인증 없는 임시 개발 경로입니다. dbdev만 기본 허용하고 database는 기본 차단, prod는 설정을 켜도 서버에서 차단합니다. 본인인증/DI·카카오·네이버 로그인은 미구현입니다. 로그아웃은 Refresh를 폐기하며 기존 Access는 잔여 만료 시간까지 유효합니다. 정책·미확정 계약·V3 저장 구조는 [계정 계약](ACCOUNTS.md#일반-계정-인증)을 참고합니다.

`PATCH /my/password` 변경 성공 후에는 기존 Access와 Refresh 모두 차단됩니다. 홈·마이페이지의 무료 정밀분석 한도는 `FREE_MONTHLY_REPORT_LIMIT`에서 설정하며 기본값은 3입니다. 자세한 저장·집계 정책은 [계정 계약](ACCOUNTS.md#마이페이지와-무료-정밀분석-사용량)을 참고합니다.
