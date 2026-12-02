# school-access-api

[![CI](https://github.com/j2tori-design/school-access-api/actions/workflows/ci.yml/badge.svg)](https://github.com/j2tori-design/school-access-api/actions/workflows/ci.yml)

서울 학교 장애인 편의시설 GraphQL API — **Kotlin · Spring WebFlux · Spring for GraphQL · MongoDB**

데이터시각화 팀 프로젝트(「화장실은 있었다. 거기까지 가는 길이 없었다.」)에서 분석한 결과를
**다른 서비스나 화면에서 바로 쓸 수 있는 API**로 바꿨습니다. 노트북 안에서만 돌던 분석 정의(연결 항목, 휠체어 경로,
우선 점검 후보)를 도메인 규칙으로 옮기고, 그 규칙이 분석 결과(평균 82.0%, 완비 37.4%, 휠체어 경로 57%, 후보 253곳)를
그대로 재현하는지 테스트로 확인합니다. 쓰기 API(현장 제보)는 **중복 요청·동시 요청에서도 기록이 정확한지**를 테스트로 확인합니다.

## 지표 산출 로직 디버깅 — 후보 253곳이 1,341곳으로 부풀던 문제

| 단계 | 내용 |
|---|---|
| 증상 | 요약 지표 `priorityCandidateCount`가 분석 보고서의 **253**이 아니라 **1,341**(학교 전체 수)로 나옴 |
| 발견 | 노트북 결과를 기대값으로 고정한 통합 테스트 `2025년 요약 지표가 분석 결과와 일치한다`가 실패 |
| 원인 | Spring Data는 값이 `null`인 필드(`disclosures.priority`)를 문서에 **아예 저장하지 않음**. MongoDB 일반 쿼리의 `{field: {$ne: null}}`은 "필드 없음"도 null로 보지만, 집계 **식** `{$ne: ["$field", null]}`에서는 "없음"과 null이 다른 값이라 모든 학교에서 참이 됨 |
| 수정 | BSON 비교 순서(없음 < null < 그 밖의 값)를 이용해 `{$gt: ["$field", null]}`로 "값이 있다"를 판별 — [`StatsService.present()`](src/main/kotlin/io/github/j2tori/schoolaccess/stats/StatsService.kt) |
| 재발 방지 | 통합 테스트가 253과 89 + 36 + 128 분해를 고정하고, CI는 배포한 API에 실제 GraphQL 요청을 보내 253을 다시 확인 ([`ci.yml`](.github/workflows/ci.yml)) |

교훈: 같은 "null이 아님"도 **쿼리 문법과 집계 식에서 의미가 다르다.** 숫자가 그럴듯해 보여도 분석 원본과 대조하는 테스트가 없었다면 지나쳤을 오류입니다.

## 지표 정의서

분석 노트북의 정의를 [`AccessibilityRules`](src/main/kotlin/io/github/j2tori/schoolaccess/domain/Accessibility.kt)로 옮기고, 집계는 [`StatsService`](src/main/kotlin/io/github/j2tori/schoolaccess/stats/StatsService.kt)에서 MongoDB 집계 파이프라인으로 계산합니다.
등급은 공시 원자료 그대로 적정 2 · 단순설치 1 · 미설치 0입니다.

| 지표 | 정의 | 산출식 | 2025년 값 | 검증 테스트 |
|---|---|---|---|---|
| 평균 적정설치율 | 11개 항목 중 '적정' 비율의 학교 평균 | `avg(adequateCount) / 11` | **82.0%** | 통합 `2025년 요약 지표가 분석 결과와 일치한다` |
| 완비율 | 11개 항목이 모두 적정인 학교 비율 | `count(adequateCount == 11) / 학교 수` | **37.4%** | 통합 (위와 같음), 단위 `11개 모두 적정이면 완비이고…` |
| 휠체어 경로 무단절률 | 주차구역 → 접근로 → 높이차이제거 → 출입구문 → 복도 → 수직이동 → 대변기 7개가 모두 적정인 학교 비율 (단순설치도 끊긴 것으로 봄) | `count(7개 모두 ADEQUATE) / 학교 수` | **57.0%** | 통합, 단위 `단순설치는 휠체어 경로를 끊는다` |
| 연결 공백 | 목적지(주차구역·대변기)는 설치돼 있는데, 연결 항목 7개(접근로·높이차이제거·출입구문·복도·수직이동·점자블록·유도안내) 중 미설치가 있는 학교 | `목적지 ≠ 미설치 AND 미설치 연결 수 ≥ 1` | — | 단위 `목적지(화장실)가 없으면 연결 공백도, 후보도 아니다` |
| 우선 점검 후보 | 연결 공백 중 미설치 연결 항목이 **정확히 1개**인 학교 — 하나만 고치면 길이 이어짐 | `연결 공백 AND 미설치 연결 수 == 1` | **253곳** | 통합 요약 + CI 배포 후 확인, 단위 `연결 항목 미설치가 둘 이상이면 후보가 아니다` |
| 후보 범주 | 그 하나를 고친 뒤의 상태: 11개 모두 적정 / 단순설치가 남음 / 연결 외 항목(소변기·경보피난)에 미설치가 남음 | 적정 수 == 10 → `COMPLETE_AFTER_FIX`, 단순설치 존재 → `SIMPLE_REMAINS`, 그 외 → `OTHER_MISSING_REMAINS` | **89 + 128 + 36** | 통합 `우선 점검 후보 253곳은 89 + 36 + 128로 나뉜다`, 단위 3개 |
| 2010년 이후 개교 비율 | 설립연도가 있는 학교 중 2010년 이후 설립 | `count(foundedYear ≥ 2010) / count(foundedYear 있음)` | **4.5%** | 통합 요약 |

- 파생 지표(`fullyAdequate`, `connectionGap`, `priority` 등)는 적재할 때 도메인 규칙으로 계산해 저장합니다. 분석 정의가 바뀌면 `AccessibilityRules` 한 곳만 고치면 됩니다. 단, 적재는 DB가 비어 있을 때만 하므로 이미 적재된 DB는 비우고 다시 적재해야 합니다.
- 학교 수는 1,341곳(초·중·고·특수), 공시 연도는 2021~2025입니다.

## 품질 보증 방식

테스트는 모두 30개이고, push·PR마다 GitHub Actions에서 실행합니다. 통합 테스트는 실제 CSV 전체(학교 1,341곳 × 5년)를 내장 MongoDB에 적재한 애플리케이션에 HTTP로 GraphQL을 보냅니다.

| 종류 | 개수 | 확인하는 것 | 위치 |
|---|---|---|---|
| 단위 (도메인 규칙) | 8 | 완비·휠체어 경로·연결 공백·우선 점검 후보 판정 규칙, 항목이 빠진 입력 거부 | `domain/AccessibilityRulesTest` |
| 통합 (지표·조회) | 13 | 분석 노트북 수치 재현(82.0% · 37.4% · 57.0% · 후보 253 = 89 + 36 + 128), 필터·페이지네이션, 커서로 끝까지 읽으면 중복·누락 없음, 정규식 특수문자 검색, 반경 검색 정렬, 오류 분류(BAD_REQUEST · NOT_FOUND) | `SchoolGraphQlIntegrationTest` |
| 통합 (동시성·멱등성) | 3 | 같은 제보 10번 동시 → 1건만 저장, 다른 제보 20개 동시 → 카운터 누락 없음, 같은 키에 다른 내용 → BAD_REQUEST | `survey/SurveyIdempotencyTest` |
| 계약 (공개한 사용법) | 5 | README "쿼리 예시"의 연산 5개가 현재 스키마로 검증되고, 조회 4개는 실제 실행해 오류가 없는지. 뮤테이션은 공유 DB를 바꾸지 않도록 검증만 | `contract/DocumentedQueryContractTest` |
| 스키마 스냅샷 | 1 | 노출 스키마가 커밋된 스냅샷(`src/test/resources/snapshots/schema.graphqls`)과 같은지. 필드 삭제·타입·nullable 변경이 리뷰 없이 들어가는 것을 막음. 의도한 변경은 `./gradlew test -PupdateSnapshots`로 갱신해 diff와 함께 커밋 | `contract/SchemaSnapshotTest` |

계약·스냅샷 테스트가 실제로 잡는지 확인한 것: 스키마에서 필드 하나(`surveyMismatchCount`)를 지우면 스냅샷 테스트가 그 줄을 "스냅샷에만 있음"으로 보여 주며 실패하고, README 예시에 없는 필드를 넣으면 해당 연산의 계약 테스트가 `FieldUndefined`로 실패합니다.

**CI 단계** (`.github/workflows/ci.yml`)

```mermaid
flowchart LR
    T["test<br/>./gradlew test (30개)"] --> S["요약 표<br/>클래스별 개수·실패·시간"]
    T --> A["아티팩트 (항상)<br/>JUnit XML · HTML 리포트 · 스냅샷 차이"]
    T --> B["k8s-e2e<br/>이미지 빌드 → kind 배포"]
    B --> K["스모크 테스트<br/>readiness → GraphQL 요청"]
```

| 단계 | 확인하는 것 |
|---|---|
| test | 테스트 30개. 결과를 작업 요약에 클래스별 표로 남기고, JUnit XML·HTML 리포트·스냅샷 차이 파일을 성공·실패와 관계없이 아티팩트로 업로드 |
| k8s-e2e 배포 | Docker 이미지 빌드 → kind 클러스터에 MongoDB와 API 배포 → 두 롤아웃 완료 대기 |
| 스모크 테스트 | `/actuator/health/readiness`가 응답하고(적재가 끝남), 배포된 API에 GraphQL로 2025년 요약을 물어 **우선 점검 후보가 253곳**인지 확인. 실패하면 Pod 상태와 로그를 출력 |

## 실행

| 방법 | 명령 | 필요한 것 |
|---|---|---|
| 로컬 (설치 없이) | `./gradlew bootTestRun` | JDK 21 — 내장 MongoDB가 자동으로 뜸 |
| Docker Compose | `docker compose up --build` | Docker — MongoDB 7.0 컨테이너 + API |
| Kubernetes (kind) | `docker build -t school-access-api:local .` → `kind load docker-image school-access-api:local` → `kubectl apply -f k8s/` | kind, kubectl |
| 운영 jar | `MONGODB_URI=mongodb://... java -jar build/libs/app.jar` | 실제 MongoDB(Atlas 등) |

- 처음 뜰 때 학교 공시 CSV를 적재하고, 이미 데이터가 있으면 건너뜁니다.
- GraphiQL: http://localhost:8080/graphiql
- 테스트: `./gradlew test` — 30개 (단위 8 · 통합 16 · 계약 5 · 스키마 스냅샷 1, 내장 MongoDB에 실제 CSV 전체 적재)

## 쿼리 예시

```graphql
# 2025년 요약
{ accessibilitySummary(year: 2025) {
    schoolCount averageAdequateRate fullyAdequateRate
    seamlessWheelchairRouteRate priorityCandidateCount } }

# 복도 하나만 고치면 11개 항목이 모두 적정이 되는 학교
{ priorityCandidates(missingItem: CORRIDOR, category: COMPLETE_AFTER_FIX) {
    name educationOffice disclosure { adequateCount } } }

# 홍익대 정문 1.5km 안의 학교와 휠체어 경로 상태
{ schoolsNear(latitude: 37.5514, longitude: 126.9250, radiusMeters: 1500) {
    name disclosure { seamlessWheelchairRoute facilities { label grade } } } }

# 커서 페이지네이션: 다음 페이지는 after에 pageInfo.endCursor를 넣는다
{ schoolsConnection(filter: { level: "특수" }, first: 10) {
    edges { node { name surveyReportCount } }
    pageInfo { hasNextPage endCursor } } }

# 현장 조사 제보: 공시 등급과 비교한 결과를 돌려줌.
# clientRequestId는 요청마다 새로 만들고(UUID 등), 네트워크 오류로 재시도할 때는 같은 값을 보낸다
mutation { submitSurveyReport(input: {
  clientRequestId: "6f1c2a9e-0b7d-4c1e-9a55-3f1d2e7b8c40",
  schoolCode: "S010000752", item: ENTRANCE_DOOR, observedGrade: ADEQUATE, reporter: "홍길동" }) {
  id disclosedGrade observedGrade mismatch } }
```

## 구조

```
domain/Accessibility.kt     11개 항목·3단계 등급·분석 규칙 (순수 Kotlin, 프레임워크 의존 없음)
school/School.kt            MongoDB 문서: 학교 1곳 = 문서 1개, 연도별 공시는 내장 배열, 제보 카운터
school/SchoolQueryService   검색·offset/커서 페이지네이션·위치 검색($nearSphere)·후보 조회($elemMatch)
stats/StatsService          집계 파이프라인($unwind → $match → $group)으로 요약·교육지원청 통계
survey/Survey.kt            현장 조사 제보 (입력 검증, 멱등성 키, 원자적 카운터)
graphql/                    스키마 매핑, @BatchMapping, 오류 분류
importer/                   CSV → MongoDB 적재 (비어 있을 때만), 인덱스 생성
src/test/.../LocalSchoolAccessApiApplication.kt   로컬 진입점 (내장 MongoDB + 앱)
Dockerfile                  멀티 스테이지, 계층 분리 jar, 비루트 사용자, JRE만
k8s/app.yaml                Deployment(프로브·리소스·무중단 롤링) + Service + HPA
k8s/mongo-local.yaml        로컬 클러스터 데모용 MongoDB (운영 배포 대상 아님)
.github/workflows/ci.yml    테스트 → 이미지 빌드 → kind 배포 → 실제 GraphQL 요청 확인
```

## 설계하면서 고민한 것

| 주제 | 결정 | 이유 |
|---|---|---|
| 데이터 모델링 | 연도별 공시를 학교 문서에 **내장**, 제보는 **별도 컬렉션** | 공시는 학교당 최대 5건으로 상한이 있고 항상 함께 읽힘. 제보는 계속 늘어나므로 분리 |
| 파생 지표 | 저장할 때 도메인 규칙으로 미리 계산 (`fullyAdequate`, `priority` 등) | 읽기가 훨씬 많은 데이터. 조회·집계 쿼리가 단순해지고 인덱스를 걸 수 있음 |
| 규칙 위치 | `AccessibilityRules`를 프레임워크와 분리 | DB 없이 단위 테스트 가능, 분석 정의가 바뀌면 한 곳만 수정 |
| 통계 | 애플리케이션이 아닌 **MongoDB 집계**로 계산 | 학교 1,341곳 × 5년을 앱으로 끌어오지 않음 |
| GraphQL N+1 | `School.surveyReports`를 `@BatchMapping`으로 | 학교 20곳 조회 시 제보 쿼리 20번 → 1번 |
| 중복 요청 | `clientRequestId` + **유니크 인덱스**, 중복이면 처음 결과 반환 | 재시도·더블클릭에도 한 건만 저장. 같은 키에 다른 내용이면 BAD_REQUEST |
| 동시 요청 | 조회 없이 바로 insert → `DuplicateKeyException`을 "이미 처리됨"으로 해석 | "조회 후 없으면 저장"은 동시 요청이 함께 조회를 통과하는 경쟁 조건이 있음 (아래) |
| 카운터 | 학교 문서의 `surveyReportCount`를 `$inc`로 갱신 | 읽고-더하고-쓰기는 동시 요청에서 숫자가 빠짐. 단일 문서 연산은 원자적 |
| 페이지네이션 | offset(`schools`)과 커서(`schoolsConnection`) 둘 다 | 커서는 뒤 페이지도 인덱스로 바로 이어 읽고, 중간에 데이터가 바뀌어도 중복·누락이 없음. offset은 전체 건수·n번째 페이지가 필요한 화면용 |
| 입력 안전성 | 검색어는 `Pattern.quote`, size·반경 상한 | 정규식 주입(ReDoS)·과도한 조회 방지 |
| 오류 응답 | NOT_FOUND / BAD_REQUEST / INTERNAL_ERROR 분류, 내부 메시지 숨김 | 클라이언트가 `extensions.classification`으로 분기 |
| 검증 | 분석 노트북 수치를 통합 테스트 기대값으로 | 노트북과 API가 같은 답을 낸다는 근거 |

### 테스트로 확인한 경쟁 조건

`SurveyIdempotencyTest`는 같은 요청 10개를 서로 다른 스레드에서 동시에 보내고, **한 건만 저장되고 10개 응답이 모두 같은 제보를 가리키는지** 확인합니다.
테스트가 정말 경쟁 상황을 만드는지 보려고 저장 로직을 "먼저 조회해서 없으면 저장"으로 바꿔 돌려 봤더니,
여러 요청이 함께 조회를 통과해 insert가 겹치면서 `E11000 duplicate key` 오류로 실패했습니다.
그래서 중복 판단은 애플리케이션이 아니라 DB의 유니크 제약에 맡기고, 그 오류를 "이미 처리된 요청"으로 해석합니다.

남은 한계: 제보 insert와 학교 카운터 `$inc`는 서로 다른 문서라 원자적이지 않습니다(그 사이에 서버가 죽으면 카운터가 1 적을 수 있음).
다중 문서 트랜잭션(레플리카셋 필요)을 쓰거나, `survey_reports`에서 다시 세어 맞추는 방법이 있습니다.

## 배포·운영

| 주제 | 결정 | 이유 |
|---|---|---|
| 운영 이미지 | 내장 MongoDB는 **테스트 의존성**으로만 (`testImplementation`) | 운영 jar·이미지에 테스트용 바이너리 다운로더가 섞이지 않게 |
| Docker 레이어 | Spring Boot 계층 추출(라이브러리 / 애플리케이션 분리) | 코드만 바뀌면 작은 애플리케이션 레이어(약 2MB)만 다시 받음, 라이브러리(약 58MB)는 캐시 |
| 헬스체크 | `startupProbe` → `liveness`, `readiness` 분리 | 느린 JVM 시작 중 재시작 방지, 적재가 끝나기 전엔 트래픽 안 받음 |
| 종료 | `server.shutdown=graceful` + `maxUnavailable: 0` | 롤링 업데이트 중 처리 중인 요청을 끊지 않음 |
| 여러 Pod 동시 기동 | 빈 DB에 두 Pod가 동시에 적재 → 늦은 쪽은 `_id` 충돌을 잡고 건너뜀 | replicas 2에서 실제로 생기는 경쟁 상태. 더 나은 방법은 적재를 Kubernetes Job으로 분리 |
| CI | 테스트 통과 후 이미지를 kind 클러스터에 배포하고 GraphQL 응답(후보 253곳)까지 확인 | "빌드가 된다"가 아니라 "배포해서 동작한다"를 매 push마다 확인 |

여기서는 공개 저장소에서 바로 돌아가는 GitHub Actions와 kind를 썼습니다. 같은 단계(test → build → deploy → smoke test)를
CircleCI 잡으로, kind를 EKS(+ ECR, 클러스터 정의는 Terraform)로 바꾸면 관리형 환경에서도 같은 흐름이 됩니다.

## 다음 단계 (아직 하지 않은 것)

- 쓰기 API 인증 (지금은 제보자 이름만 받음)
- 적재를 애플리케이션 시작에서 분리 (Kubernetes Job)
- 제보가 쌓이면 '공시와 현장이 다른 항목' 통계 쿼리
- GraphQL 쿼리 깊이·복잡도 제한

## 데이터 출처

학교알리미 정보공시 「장애인 편의시설 현황」 2021~2025, 학교 기본정보(좌표·설립연도).
전처리는 데이터시각화 프로젝트 `코드/01_전처리_학교패널.ipynb`. 범위는 초·중·고·특수학교.

## English summary

A GraphQL API (Kotlin, Spring WebFlux, Spring for GraphQL, MongoDB) built on the data from my data-visualization
project on wheelchair/visual-impairment accessibility in 1,341 Seoul schools. Domain rules from the analysis notebooks
are ported to Kotlin and verified by integration tests that reproduce the published figures (82.0% average adequacy,
37.4% fully adequate, 57% seamless wheelchair route, 253 priority schools). The write API is idempotent
(client request ID + unique index) and tested under concurrent requests; counters use atomic `$inc`.
Also includes geo search, MongoDB aggregation statistics, cursor pagination (Relay Connection), `@BatchMapping`
to avoid N+1, a layered Docker image, Kubernetes manifests with probes/HPA, and a CI pipeline that deploys to a
kind cluster and smoke-tests the live API.
