# 기능별 API 호출량과 외부 한도

기준일 2026-11-27. Spring의 REST 요청과 공급사에 보내는 HTTP 요청을 따로 센다. 표의 기본 호출량은 캐시가 비어 있고 재시도 없이 필요한 조회를 완료하는 경우다. Collector의 수집·점수·발행 비용은 홈 화면 요청에 다시 발생하지 않는다.

[서비스 기획설명서](references/Chozy_서비스_기획설명서.pdf) §3~7·§9~10, 양 저장소의 `docs/references/` API 명세, [Collector 설계서 §7.2](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/references/Chozy_DataCollector_설계서_실측반영_20261119.md#72-기획서에-적힌-한도와-유의사항), 현재 컨트롤러·클라이언트·수집 코드를 대조했다.

## Spring 요청당 호출량

| 기능 | Chozy REST 요청 | 현재 외부 HTTP | 기획·미연동 경로 |
| --- | --- | --- | --- |
| 직접 입력 정밀분석 | `POST /search/analyses/manual` 1회 | **보통 4회, 최대 5회**. 검색광고 `GET /keywordstool` 1회 → 쿠팡 `GET products/search` 1회(결과가 비고 분석 키워드가 다르면 1회 추가) → HUB `POST /search-trend/v1/search` 2회(다년 완결 월 1회, 최근 56일 일간 1회) | 실데이터 엔진은 설정으로 활성화한다. 추가 예정 조회는 아래 표 참고 |
| 상품 URL 판별 | `POST /search/products/resolve-url` 1회 | **0회**, 상품 조회 제공자 미연동. 지원 URL은 제공자가 필요하면 503 | 유효 URL에 도매매 `getItemView` 또는 오너클랜 `item` 1회가 기획 기준. 도매꾹 링크도 같은 번호의 도매매 상품을 확인 |
| 상품 URL 정밀분석 | `POST /search/analyses/url` 1회 | **0회**, 소싱처 조회·분석 엔진 미연동 | 기획 §6.11은 리포트당 상품 상세 1회와 시장 호출을 산정했다. 현재 접수 코드가 URL 판별을 다시 수행하므로 판별→접수→분석에서 상세를 몇 번 재사용할지는 연동 구현에 달려 있다 |
| 진행 상태·저장 리포트 | `GET /search/analyses/{analysisId}/status` 폴링 N회 + 완료 후 `GET /search/reports/{reportId}` 1회. 최근 기록 `GET /search/analyses/recent` 페이지당 1회, 의견 `POST /search/reports/{reportId}/feedback` 제출당 1회 | 상태·조회·의견 각각 **0회**. 저장된 작업과 리포트 조회. 다시 분석하면 새 접수 1회와 해당 엔진의 호출 비용 발생 | 폴링 횟수는 화면 주기와 완료 시간에 따라 달라짐 |
| 리포트 추가 입력·재계산 | `PATCH /search/reports/{reportId}/inputs` 1회, 대분류 선택용 `GET /search/coupang-categories` 1회 | 판매가·대분류·CPC 변경과 대분류 목록 **0회**. 키워드·옵션 변경용 실제 조회 제공자는 미연동 | 키워드 변경은 영향받는 시장 조회, 옵션 변경은 상품·옵션 조회가 필요할 수 있다. 캐시와 연결 범위에 따라 횟수가 달라지며 새 무료 리포트는 차감하지 않는다 |
| 키워드 스크리닝 | `POST /search/screenings` 1회, 최근 기록 `GET /search/screenings/recent` 1회 | **0회**, 제공자 미연동. 유효 요청에 필수 외부 데이터가 없으면 503 | 고유 키워드 (K)개, 최대 10개. `ceil(K/5)`회씩 검색광고 `RelKwdStat` + HUB 검색어 트렌드. 10개면 각 2회로 합계 4회. 트렌드는 13개월 일간 요청을 재사용하고 기획상 당일 예산 60%를 넘으면 생략 |
| 쇼핑 반응 분석 | `GET /search/categories` 1회, `POST /search/screenings/{screeningId}/shopping-analysis` 카드·분야 선택당 1회 | **0회**, 쇼핑인사이트 제공자 미연동. 분야 목록은 로컬 11개 | 선택한 카드당 HUB `POST /shopping/v1/category/keywords` 1회. 기존 스크리닝 검색 추이 재사용 |
| 홈 추천·쿠팡 베스트·네이버 시즌·비교 | `GET /home/products/recommended`, `GET /home/keywords/coupang`, `GET /home/keywords/naver`, `GET /home/keywords/compare` 각각 조회당 1회 | 각각 **0회**. Collector 완료 발행본 조회. 마진 계산기는 입력·기본 요율을 사용 | Collector에서 공통 데이터를 수집하는 비용은 다음 절 참고 |
| 관심상품·알림 | `/favorites` 등록·목록, `/favorites/{favoriteId}` 조회·삭제, 하위 `/status`·`/sales-results`, `/home/notifications` 목록·개별/전체 읽음, `/my/notification-settings` 조회·변경 각각 동작당 1회 | 각각 **0회**. 저장 데이터 사용. 시장 갱신·외부 알림 전송 미연동 | 공급가·품절·공급 점수는 Collector 재사용으로 추가 0회. 시장가가 24시간 넘은 상세 열람은 쿠팡 1회, 주간 갱신은 상품당 1회(사용자별 5분 슬롯, 최대 50건·분당 10회 가안). 트렌드·지속성은 고유 키워드 5개당 HUB 2회, 일 200회 내부 배정 가안. 경쟁·검색량을 새로 조회할 때 검색광고는 5개당 1회 기준으로 산정 가능하며 주간 정확한 호출 정책은 미확정 |
| 계정·사용량 | `/auth` 가입·중복확인·로그인·재발급·로그아웃, `/my` 대시보드·프로필·비밀번호·광고동의·탈퇴, `GET /home/report-usage` 각각 동작당 1회 | 각각 **0회**. 본인인증·소셜 로그인은 미연동 | 공급사·인증 사업자 선택 후 호출량 산정 |

Spring 실데이터 검증(11월 27일)의 완료 작업은 쿠팡 1회, 검색광고 1회, 트렌드 2회였다. 같은 키의 성공 응답은 프로세스별 최대 256개를 10분 보관하며, 적중한 조회는 외부 HTTP 0회다. 간격 제한이 걸리면 HTTP를 보내기 전에 최대 2회 더 예약을 시도한다. 외부 HTTP 자체의 자동 재시도는 없다. 데이터랩 예약 결과가 `exhausted:day`면 트렌드·지속성을 생략하고 해당 리포트의 무료 횟수를 면제한다. 현재 Spring 코드에서 REST 전체에 공통으로 적용되는 요청 속도 제한은 확인되지 않았다. 무료 월 3회는 회원별 리포트 사용량이며, KST 기준 매월 1일 초기화된다. [Spring 검증 기록](https://github.com/Chozy-dev/Chozy-Server/blob/main/docs/CONTEXT.md#최신-검증)

### 리포트 기획의 추가 호출

| API | 기획 §6.11의 리포트당 요청 수 | 현재 직접 입력 |
| --- | --- | --- |
| 도매매 `getItemView` 또는 오너클랜 `item` | URL 상품 상세 1회. 90일 이력·공급사 집계는 DB | 직접 입력은 공급처 조회 0회 |
| 쿠팡 Wing 추천·메타 | 각 1회. 오너클랜은 추천 생략. 카테고리 코드 확보 후 메타 조회 | 0회. 내부 대분류·기본 수수료 사용 |
| 쿠팡 파트너스 `products/search` | 상품명 1회 + 키워드 가격 비교 최대 4회 | 상품명 1회 + 빈 결과 시 보조 1회. 키워드별 비교 미연동 |
| 검색광고 `RelKwdStat`·`Estimate` | 각 1회. Estimate는 `POST /estimate/average-position-bid/keyword` | 각각 1회·0회 |
| HUB 검색어 트렌드·쇼핑인사이트 | 트렌드 2회, 분야가 있으면 쇼핑인사이트 키워드 성별·연령 0~2회. [성별 조회](https://api.ncloud-docs.com/docs/naver-api-hub-shopping-insight-keyword-gender) · [연령별 조회](https://api.ncloud-docs.com/docs/naver-api-hub-shopping-insight-keyword-age) | 각각 2회·0회 |
| HUB 블로그·카페 검색 | 2회(각 1회), 출시 후 검토 | 0회 |
| LLM·KIPRISPlus | 상표 검색어 추출 0~1회, 상표 조회 0~2회 | 각각 0회. LLM 공급사 및 모델 미확정 |

## Collector 배치당 호출량

수집·상세·보완 요청의 계산식은 [Collector 배치당 호출량](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/API_USAGE.md#collector-배치당-호출량)을 참고한다.

## 외부 API 호출 한도

공급사 공식 한도와 실측 조건은 [외부 API 호출 한도](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/API_USAGE.md#외부-api-호출-한도)에 있다.

## 공식 안내·실측·기획의 차이

제공처별 한도의 적용 범위는 [공식 안내·실측·기획의 차이](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/API_USAGE.md#공식-안내실측기획의-차이)에서 확인한다.

## Chozy 내부 호출 예산

개발 검증의 로컬 예약량과 운영 공동 예약 계약은 [Chozy 내부 호출 예산](https://github.com/Chozy-dev/Chozy-DataCollector/blob/main/docs/API_USAGE.md#chozy-내부-호출-예산)에 있다. Spring에서 실데이터 분석을 활성화하는 방법은 [직접 입력 정밀분석 실데이터 검증](API_TESTING.md#직접-입력-정밀분석-실데이터-검증)을 따른다.
