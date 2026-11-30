# 홈 발행본 조회 계약

## 홈 공급 조건 우수 상품 조회

- 공개 `GET /home/products/recommended`는 필수 `source`(`DOMEME`, `OWNERCLAN`)와 선택 `size`(기본 10, 1~1000)를 받는다. 필수값 누락은 C008/400, 타입과 소싱처 코드 오류는 C005/400, 크기 범위 오류는 C001/400이다.
- `RecommendedProductReader`는 검토된 스키마의 `public.read_supply_home(source,size)`로 한 소싱처의 최신 완료 발행본을 순위순으로 읽는다. HTTP 응답은 발행본의 `updatedAt`을 반환하고 순위, 미확인 지표의 null, 실제 측정값 0을 유지한다. `shippingDays`는 소수를 포함할 수 있는 숫자 또는 null이다. 조회 결과에 발행본이 없으면 `updatedAt: null, items: []`를, 상품이 없는 완료 발행본은 `items: []`와 해당 발행본 시각을 반환한다. 두 경우 모두 200이다. [발행본 검증 절차](API_TESTING.md#홈-공급-추천-발행본-검증)
- 발행본 조회 제공자가 미등록이거나 데이터 소스를 사용할 수 없으면 H001/503을 반환한다. 추천 JDBC 설정은 홈 시장 발행본 JDBC와 독립적으로 활성화한다.

## 홈 쿠팡 베스트 상품 조회

- 공개 `GET /home/keywords/coupang`은 선택값 `categoryId`를 양의 정수로 받는다. 범위 오류는 C001/400이고 형식 오류는 C005/400이다. 날짜는 원본 명세에 따라 요청값으로 받지 않으며, 스냅샷 날짜 기준 최신 완료 발행본의 발행 시각을 `updatedAt`으로 반환한다.
- `CoupangBestReader`는 카테고리와 순위순 상품을 동일 완료 발행본에서 읽는다. 카테고리는 ID 오름차순으로 반환하고 미선택 시 첫 카테고리를 기본으로 선택한다. 요청한 ID가 그 발행본에 없으면 요청 ID와 발행 시각을 유지하고 상품만 빈 배열로 반환한다. 완료 발행본이 없으면 두 목록을 빈 배열로, `updatedAt`과 `selectedCategoryId`를 null로 반환한다.
- 순위 변동은 발행본 값을 유지한다. 전일 비교 기준이 없으면 `previousRank`, `rankChange`, `rankStatus`는 모두 null이다. 전일 발행본은 있지만 해당 상품이 전일 순위에 없으면 `rankStatus`는 `NEW`다. 조회 제공자가 미등록이거나 데이터 소스를 사용할 수 없으면 H002/503을 반환한다.

## 홈 네이버 시즌 키워드와 쿠팡 비교

- 공개 `GET /home/keywords/naver`와 `GET /home/keywords/compare`는 선택값 `themeCode`를 양의 정수로 받는다. 최신 완료 네이버 발행본을 기준으로 코드가 가장 작은 테마를 기본 선택하고 순위순 최대 10개를 사용한다. 요청한 테마가 발행본에 없으면 요청 코드와 빈 항목을 반환한다. 발행본 자체가 없으면 갱신 시각과 선택 코드는 null이다.
- 비교는 같은 기준일이며 상품이 있는 완료 쿠팡 발행본에서 키워드별 고유 일치 상품 수를 사용한다. 1개 이상과 0개를 각각 `matchedKeywords`와 `unmatchedKeywords`로 반환하고 두 발행 시각 중 나중 값을 사용한다. 비교할 쿠팡 발행본이 없으면 두 목록을 비우고 안내를 반환한다. 불완전한 일치 건수와 미등록 조회 제공자는 H003/503이다.

## Collector 조회와 읽기 권한

Collector의 `products/product_options/product_history/product_events`는 최신 상태/옵션/실제 변경 관측/출처 있는 사건이며 Spring 소유가 아니다. 점수 큐·산식·수집·완료 증표·발행은 Collector 책임이다. Spring에서 점수 산식을 복사하거나 홈 점수를 재계산하지 않는다. NULL/미확인/0을 구분하고 DOMEME/OWNERCLAN을 합쳐 순위 매기지 않는다.

쿠팡과 네이버 시즌 JDBC 조회는 각각 Collector의 `coupang_API/persistence/best.py:read_published`, `naver_API/queries.py:read_published/read_compare`의 발행 계약을 따른다. API마다 SQL 한 문장으로 최신 완료 배치를 고르므로 메타데이터와 상품·키워드를 같은 DB 스냅샷에서 읽는다. 비교는 같은 기준일의 완료 쿠팡 발행본에서 상품명과 키워드의 공백을 제거한 뒤 포함 여부를 확인하고, 카테고리를 가로질러 상품 ID를 중복 제거해 센다. 네이버 단독 조회는 쿠팡 객체에 의존하지 않는다.

홈 시장 조회 전용 Collector 로그인에는 `public` 스키마 `USAGE`와 아래 조회 권한이 필요하다. 테이블 이름은 Collector 운영 스키마의 `public` 기준이다. 연결에는 읽기 전용 기본 트랜잭션과 제한 시간을 설정한다. 운영 로그인과 권한 적용은 별도 배포 작업이다.

| 객체 | 필요한 SELECT 컬럼 |
| --- | --- |
| `coupang_best_batches` | `snapshot_date, published_at, status` |
| `coupang_best_categories` | `snapshot_date, category_id, category_name, status` |
| `coupang_best_published` | `snapshot_date, category_id, rank, product_id, product_name, price, is_rocket, previous_rank, rank_change, rank_status` |
| `naver_season_batches` | `snapshot_date, published_at, status` |
| `naver_season_themes` | `snapshot_date, theme_code, theme_name` |
| `naver_season_published` | `snapshot_date, theme_code, rank, keyword, monthly_search_count, growth_rate` |
