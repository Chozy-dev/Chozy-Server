# Chozy 서버 배포 체크리스트

## 서울 비공개 스테이징 구성안

아래는 생성 전 설계다. 실제 계정 적용과 복원 시험은 별도다.

```text
개발자 AWS 세션 → SSM 전용 터널 → localhost:8443 HTTPS → Nginx → Spring
GitHub main 수동 배포 → OIDC → ECR → 전용 SSM 명령 → EC2 Docker
  EC2 t4g.medium · 외부 인바운드 없음 · 고정 IPv4로 공급사 HTTPS 연결
    ├ Spring Boot (Java 21) → TLS verify-full → 사설 RDS PostgreSQL 16
    └ Python 3.12 Collector → 무접속 plan만 허용, 수집 일정 없음
  RDS db.t4g.small · Single-AZ · 사설 서브넷 2개 · EC2 보안 그룹만 5432 허용
```

### 정상 요금과 예산

2026-12-30 기준 서울 온디맨드, 730시간, 크레딧·가입 할인 제외. AWS Price List의
[EC2](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/current/ap-northeast-2/index.csv),
[RDS](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonRDS/current/ap-northeast-2/index.csv),
[VPC](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonVPC/current/ap-northeast-2/index.csv),
[CloudWatch](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonCloudWatch/current/ap-northeast-2/index.csv),
[ECR](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonECR/current/ap-northeast-2/index.csv),
[Secrets Manager](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AWSSecretsManager/current/ap-northeast-2/index.csv)를 사용한다.

| 서비스 | 월 기준 | USD |
| --- | --- | ---: |
| EC2 | Linux 0.0416 × 730, Standard 크레딧 | 30.368 |
| RDS | PostgreSQL 0.051 × 730 | 37.230 |
| EBS gp3 | 30 × 0.0912 | 2.736 |
| RDS gp3 | 30 × 0.131 | 3.930 |
| 공인 IPv4 | 0.005 × 730 | 3.650 |
| Secrets Manager | 관리용과 앱 전용 2개 × 0.40 | 0.800 |
| ECR | 5GB × 0.10 | 0.500 |
| CloudWatch | 로그 수집 2GB, 보관 1GB, 사용자 지표 1개, 경보 6개 | 2.4514 |
| 추가 백업 여유 | RDS 무료 할당 초과 약 5GB | 0.500 |
| 요청·통신 여유 | 스테이징 소량 트래픽 가정 | 2.000 |
| 합계 | 세전 | 84.1654 |

[환율](https://wise.com/us/currency-converter/usd-to-krw-rate/history) 1,331.90원과 VAT 10% 적용 시 약 123,310원이다. 1,500원일 때 약 138,873원이다.
기본 사양으로 15만 원이 보장되지는 않는다. RDS 초과 CPU는 vCPU시간당 0.075달러다.
신규 생성 직전 환율, 전송량, 로그, ECR, 복원용 임시 인스턴스, 초과 CPU 예상분까지 다시 계산한다.
15만 원 초과 시 승인을 받은 뒤 진행한다. 예산 알림은 결제 차단 기능이 없다.

### 생성 및 배포 순서

1. 전용 AWS 세션의 계정과 리전, 기존 스택·고정 IP 한도·이름 충돌·가용 영역·DB 16 지원·GitHub OIDC 공급자를 확인한다. 기존 리소스는 변경하지 않는다. GitHub 공급자가 있으면 ARN만 ExistingGitHubProvider로 넣는다. 신규 스택 이름은 chozy-staging이다. Origin은 확인된 프론트 주소 하나만 사용한다.
2. Python 3.12에서 `python deploy/seoul.py > seoul.json`으로 UTF-8 템플릿을 만든다. CloudFormation 변경 세트를 CAPABILITY_IAM, Project=Chozy 태그, ap-northeast-2로 검토한다. 최초 생성은 Add만 허용한다. 자동 생성된 RDS 관리 비밀값·네트워크 인터페이스·볼륨·IAM 인스턴스 프로필 등 태그 전파를 대조하고 해당 스택 소유 리소스의 누락만 보완한다. 다른 프로젝트와 공유하는 기존 공급자에는 태그를 붙이지 않는다.
3. SNS AlertsTopic 구독과 수신, 월 12만·15만 원 예상 비용 알림을 확인한다. SSM 사용자에게 Host와 Chozy-Staging-HTTPS 세션 문서만 허용하고 셸과 임의 포트 전달은 허용하지 않는다. 전용 관리자가 인증서 지문을 전달하고 90일 만료 전에 교체한다. 개발자는 Session Manager 플러그인과 `aws ssm start-session --target <인스턴스ID> --document-name Chozy-Staging-HTTPS --region ap-northeast-2`를 사용한다. 검증한 tls.crt를 신뢰한 뒤 https://localhost:8443 에 접속한다. 프록시와 서버 요청 한도는 루프백 사용자가 공유한다. 비공개 스테이징에서만 개발자 3명분으로 분당 한도를 전체 360회, 그중 쓰기 60회로 설정한다. 사용자별로 나누지는 않는다. Nginx의 초당 10회와 순간 초과분 30회 제한은 유지한다. 프록시에서 차단해도 429가 반환되며 이때는 Spring의 C013 본문과 Retry-After가 없다. 공개 시 이 공유 설정을 그대로 사용하지 않는다.
4. 아래 신규 DB 설치 절차로 V13, 런타임 최소 권한, 복원, 테스트 계정을 확인한다. RuntimeSecret에 chozy_runtime의 password(32~128자 영숫자·밑줄·하이픈)와 jwt(난수 32바이트 이상을 Base64로 인코딩)를 JSON으로 안전하게 주입한다. 관리자 비밀값은 EC2 역할에 허용하지 않는다. 애플리케이션 비밀값은 호스트 관리자가 볼 수 있으므로 Docker 관리 권한을 개발자에게 부여하지 않는다.
5. 각 저장소의 CHOZY_STAGING_ROLE에 해당 역할 ARN, CHOZY_INSTANCE_ID에 Host ID를 설정한다. 보호된 main의 Seoul staging 워크플로를 수동 실행한다. PR 검증에는 AWS 권한이 없다. 서버는 인증 없는 마이페이지의 401과 `GET /auth/check-login-id?loginId=chozyprobe`의 DB 조회 성공을 모두 확인한다. 아이디 사용 가능 여부는 true와 false 모두 허용한다. 120초 동안 재시도한 뒤 실패하면 이전 이미지가 있을 때 복구를 시도한다. 기존 호스트에서는 컨테이너 이미지 교체만으로 시작 스크립트 변경이 반영되지 않는다. 배포 전에 호스트의 Nginx 설정과 `/opt/chozy/release`를 새 bootstrap.sh 기준으로 확인한다. 수집기는 네트워크가 차단된 plan만 확인한다. ECR 최근 5개 보관과 별도로 정상 digest와 JAR 해시를 기록한다. 전용 SSM 문서에 정상 digest를 지정해 재설치하고 실제 계정 동작까지 재확인한다.
6. RDS는 7일 자동 백업과 삭제 방지를 사용한다. 격리 복원으로 역할·행 수·V13·로그인과 복구 소요 시간을 확인한다. 장애 시 쓰기를 멈추고 복원본 전환 전후를 대조한다. EC2는 템플릿과 ECR로 재구축하고 인증서를 다시 검증한다. 단일 AZ라 복구 중 중단이 발생한다. Spring 로그는 CloudWatch에 14일 보관한다. 프록시 로그에 요청 URL이나 토큰을 남기지 않는다. Collector 상태와 체크포인트의 별도 백업·복원 전에는 수집하지 않는다.

### 수집 실측과 별도 대규모 산정

공급사 고정 IP 등록과 한도 확인 후 오너클랜 목록·이력·상세의 연속 정상 응답, 도매매 검색·상세·옵션 완전성부터 검증한다. 수집기 운영 승인과 공동 예산·쓰기 권한 분리가 선행된다. 자동 수집은 계속 끈다.

첫 실수집 10만 건과 24시간 변경분을 분리하고 공급사별 고유 키, 옵션, 누락, 재개, 점수와 발행 완료를 대조한다. 100만 → 300만 → 500만 → 1,500만으로 넘어가기 전에 각각 실측과 비용을 다시 검토한다. 합성 fixture의 기존 4GiB·25분 한도는 유지한다. 백업과 측정을 겹치지 않고 cold/warm 조건별 최소 3회 비교한다.

측정 구간 양끝의 `SELECT clock_timestamp(), pg_current_wal_lsn(), pg_database_size(current_database());`와 `pg_wal_lsn_diff`로 전체 인스턴스 WAL 증가량을 확인한다. 동시 쓰기와 배경 작업을 기록한다. 전용 측정 시간대 프록시 timing 로그를 모아 AWS CLI가 인증된 Python 3.12 환경에서 `python deploy/measure.py <시작ISO8601> <종료ISO8601> <로그파일>`로 5분 평균 CPU·크레딧·RAM·저장량·WAL 발생률과 API 2xx 응답의 p50/p95/p99(ms)를 요약한다. 응답시간은 `api.success`에서 확인한다. `non2xx_rate`는 전체 중 2xx 이외 응답의 비율(0~1)이며 `http4xx`에는 `http429`가 포함된다. 표본이나 성공 응답이 없으면 `incomplete`로 표시한다. 배포 점검과 부하 시험 구간은 분리한다. 짧은 시험은 컨테이너별 docker stats를 병행한다. 경보, 미수집 지표, 누락, API 차단, 잘못된 발행, 기준 대비 p95 두 배 악화 시 다음 단계로 진행하지 않는다.

**1,500만 건 용량 산정** · 전체 상품의 최신 점수는 유지한다. [수집기 홈 추천 저장 상한](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/validation/DATABASE_AND_SCORING.md#홈-추천-저장-상한)을 적용한 버전부터 새 발행본은 소싱처별로 최대 1,000행이다. 도매매와 오너클랜이 하루 한 번씩 30일 발행하면 최대 6만 행이 추가된다. 기존 발행본은 남고 자동 만료되지 않는다. 배포할 수집기 버전과 실제 발행 행 수를 확인한다.

상품·옵션·변경 이력·전체 점수·인덱스와 발행본을 구분해 측정한다. WAL·임시 정렬·백업·복원 여유와 동시 조회 부하도 포함해 RDS 사양과 비용을 다시 산정한다. 스테이징 30GB는 1,500만 건 운영 용량을 보장하지 않는다. 실측 전 대규모 구성을 생성하지 않는다.

[README](../README.md) · [구현 현황](CONTEXT.md) · [테스트 절차](API_TESTING.md) · [Collector 운영 전환](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/DEPLOYMENT.md)

배포 시점의 작업 순서와 기능 범위는 [AWS 배포 전 할 일](NEXT_STEPS.md)에서 정한다. 일반 가입을 차단하고 외부 연동을 끈 서버에서 로그인과 기본 조회를 확인한다. 이후 실제 데이터가 준비된 기능부터 하나씩 켠다.

<a name="현재-확인된-범위"></a>

## 배포 판단 기준

[로컬 검증 결과](VALIDATION.md)와 [수집기 검증](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/VALIDATION.md)을 먼저 확인한다. 아래 항목은 배포 대상에서 다시 점검한다. 오너클랜 응답과 두 소싱처의 URL 분석 조건이 충족되기 전에는 해당 연동을 끈다. [Spring 의존성 보안 검사](VALIDATION.md#spring-의존성-보안-검사)를 배포 후보 JAR 기준으로 반복하고 PostgreSQL 연동과 기동을 재검증한 뒤 공개 여부를 결정한다.

## 1. 비공개 서버 기동 전

- [ ] 배포 대상 호스트와 접근 허용 범위, 프론트 주소, 배포할 두 커밋과 이전 정상 빌드를 기록한다. 첫 배포라면 서비스 중지와 접근 차단 방법을 정한다.
- [ ] Java 21에서 배포 후보를 [격리 DB 포함 검증](API_TESTING.md#배포-후보-검증)하고 통과한 JAR를 사용한다. Spring Boot와 의존성 보안 패치를 검토한다.
- [ ] 대상 DB와 백업 시각을 확인하고 별도 사본에 복원해 본다. Spring 마이그레이션 관리자와 실행 계정, Collector 조회 계정과 공동 예산 계정을 구분한다. DB 포트는 필요한 호스트에만 허용한다.
- [ ] `chozy.flyway_schema_history`에서 누락·실패 버전을 확인하고 전용 계정으로 필요한 변경을 **V13까지** 적용한다. 기존 관심상품 조회도 V13이 필요하다. `prod` 기동 시 자동 적용되지 않는다. [권한과 마이그레이션](BACKEND.md#collector와-postgresql-경계)
- [ ] [비공개 설정 예시](../deploy/staging.env.example)를 기준으로 `SPRING_PROFILES_ACTIVE=prod`, `CHOZY_DB_*`, `JWT_SECRET_BASE64`, `CORS_ALLOWED_ORIGINS`를 주입한다. 비밀값은 Git과 로그에 남기지 않는다.
- [ ] HTTPS와 실제 프론트의 CORS를 확인한다. Swagger·OpenAPI 비공개, 일반 가입 403, 준비한 테스트 계정의 로그인 → 토큰 재발급 → 마이페이지 → 로그아웃을 확인한다. 해당 계정 외의 접근은 제한한다.

### 비공개 스테이징 준비

1. **접근 경계** · 방화벽이나 VPN에서 테스트 인원만 허용한다. 비회원 API도 있으므로 가입 차단과 CORS만으로 접근을 제한할 수 없다. [예시](../deploy/staging.env.example)는 같은 호스트에서 HTTPS 프록시가 `127.0.0.1:8080`으로 전달하는 구성이다. 다른 호스트나 컨테이너를 사용하면 내부 주소와 허용 대역을 별도로 검토한다. 프록시에서 사용자별 요청 제한을 적용하고 앱 포트와 DB 포트를 인터넷에 노출하지 않는다.
2. **복구점** · 대상 DB 이름·시각·소유자·기존 스키마 버전을 기록한다. 백업을 격리된 새 DB로 복원해 역할, 권한, 이력과 주요 테이블 건수를 확인한다. `pg_dump`에는 클러스터 역할이 포함되지 않으므로 다른 클러스터에는 역할을 먼저 준비한다. 복원한 환경에서는 외부 작업을 켜지 않는다.
3. **설치** · DB 관리자가 전용 마이그레이션 로그인과 다른 역할에 속하지 않은 새 실행 로그인을 준비한다. 최초 설치의 V1은 스키마가 이미 있어도 DB의 `CREATE` 권한이 필요하다. 필요한 동안 마이그레이션 계정에만 부여하고 설치 후 회수한다. 전용 Flyway로 `db/migration/chozy`의 V1~V13을 적용하고 `chozy` 스키마에서 `validate`한다. 기존 DB는 먼저 이력과 체크섬을 검사한다. Flyway CLI에는 배포 후보의 SQL 경로를 `filesystem:db/migration/chozy`로 지정한다. 저장소 루트에서는 `filesystem:src/main/resources/db/migration/chozy`를 사용한다.
4. **실행 권한** · 스키마 소유자가 대상 연결을 확인하고 아래 [스크립트](../deploy/runtime-grants.sql)를 실행한다. 접속 정보는 검토한 PostgreSQL 서비스 설정이나 환경변수로 공급한다. 예시의 `chozy_runtime`을 실제 실행 로그인으로 바꾼다. 이 스크립트는 V1~V13 이력과 실행 계정의 관리자 권한·역할 소속을 점검한다. 회원 추가·삭제 권한이나 Flyway 이력 변경 권한이 이미 있으면 중단한다. 열 단위로 허용된 회원 추가와 이력 변경도 검사한다. 기존 과다 권한을 회수하거나 Collector 권한을 변경하지 않는다. 새 로그인에 적용한 다음 실제 권한을 다시 확인한다.

   ```sh
   psql -X -c "SELECT current_database(), current_user, inet_server_addr(), inet_server_port()"
   psql -X -v runtime=chozy_runtime -f deploy/runtime-grants.sql
   ```

5. **기동** · 프론트의 정확한 HTTPS origin으로 예시 주소를 교체한다. 실행 계정의 DB 접속 정보와 32바이트 이상 난수로 만든 Base64 JWT 키를 비밀 저장소에서 주입한다. 환경 파일은 자동 로드되지 않는다. 빌드한 JAR의 SHA-256과 서버에 전달된 파일을 비교한 다음 Java 21로 `java -jar server-0.0.1-SNAPSHOT.jar`를 실행한다. 로그의 활성 프로필이 `prod, database`인지 확인한다. 별도 절차로 준비한 테스트 계정으로 [기본 동작](API_TESTING.md#배포-후보-검증)을 확인한다.

## 2. 기능을 켜기 전

이번에 제공할 기능만 확인한다. 조건을 충족하지 못한 기능은 [설정표](../README.md#운영-연동-설정)에서 비활성화하고 프론트에서도 노출하지 않는다.

- [ ] **홈** · Collector의 오너클랜·도매매 공급 추천, 쿠팡 베스트, 네이버 시즌 발행을 확인한다. 비교용 쿠팡 데이터는 네이버와 기준일이 같아야 한다. `APP_HOME_VERIFY_ON_STARTUP=true`로 기동하고 [조회값과 SQL 결과](API_TESTING.md#홈-공급-추천-발행본-검증)의 순위·발행 시각을 대조한다. 빈 배열로 200이 나와도 실데이터 확인은 미완료다.
- [ ] **공동 예산** · [Collector 정책 적용 순서](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/DEPLOYMENT.md#운영-공동-호출-예산-적용)에 따라 계정과 DB를 맞춘다. 쿠팡 검색·베스트 합산은 분당 40회, 최소 간격 1.5초다. `best`는 `default`보다 낮게 설정한다. 네이버 `ad`는 독립, `trend`와 `shopping`은 `hub` 아래에 둔다. 네이버 운영 상한은 계정 잔량과 예상 사용량을 보고 확정한다.
- [ ] **시장 분석** · 실행 계정의 예약·차단 권한과 `APP_MARKET_VERIFY_ON_STARTUP=true` 점검을 통과한다. 이후 [직접 입력 실데이터 한 건](API_TESTING.md#직접-입력-정밀분석-실데이터-검증)으로 실제 키, 리포트 결과, 공동 예약 증가량과 사용자 차감을 확인한다. 실패 시 중복 차감이 없어야 한다.
- [ ] **스크리닝·URL** · 회원·비회원 키워드와 쇼핑 반응을 확인한다. 두 소싱처에서 24시간 이내 관측한 판매 가능 상품으로 URL 판별 → 옵션 선택 → 분석 → 키워드·옵션 변경을 검증한다. 가격 미확정·미수집 상품은 503이며 기존 리포트는 유지돼야 한다.
- [ ] **관심상품·메일** · 테스트 계정으로 가격 변동·품절·재입고, 알림 설정과 삭제 후 추적 중단을 확인한다. 이메일을 제공할 경우 테스트 SMTP에서 STARTTLS, 수신 거부, 중복 발송 가능성을 점검한 뒤 발송을 켠다. [추적과 알림](FAVORITES_NOTIFICATIONS.md#v13-추적과-알림)

## 3. 정식 공개 전

- [ ] 신규 가입을 제공하려면 휴대폰 본인인증과 DI 중복 방지, 탈퇴 후 보존·비식별화·재가입 정책을 먼저 검증한다. 카카오·네이버 로그인은 후속 작업으로 유지한다. [계정 계약](ACCOUNTS.md#미구현-인증과-원본-차이)
- [ ] [서버 요청 제한](BACKEND.md#요청-제한)과 프록시의 사용자별 제한을 함께 점검한다. 부하 테스트로 응답 지연과 DB 연결 수를 확인하고 오류율·공급사 차단·공동 예산 잔량·마지막 발행 시각·메일 실패를 감시한다.
- [ ] 배포 직후 로그인, 홈 조회와 활성화한 분석을 재검증한다. 담당자와 확인 시각, 배포 커밋, DB 버전, 결과와 미해결 항목을 배포 기록에 남긴다.

**중단·복구** · DB 버전 불일치, 권한 오류, 중복 차감 또는 오발송이 발견되면 공개를 중단한다. 문제가 된 작업과 연동을 끄고 이전 정상 빌드로 복구한다. V13 이력이나 공동 예산 사용량을 지우지 않는다. 데이터 복구가 필요하면 신규 쓰기를 중지하고 검증한 복구점과 이후 변경분을 확인한다.
