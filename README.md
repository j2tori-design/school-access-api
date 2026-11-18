# school-access-api

서울 학교 장애인 편의시설 GraphQL API — **Kotlin · Spring WebFlux · Spring for GraphQL · MongoDB**

데이터시각화 팀 프로젝트(「화장실은 있었다. 거기까지 가는 길이 없었다.」)에서 분석한 결과를
**다른 서비스나 화면에서 바로 쓸 수 있는 API**로 바꿨습니다. 노트북 안에서만 돌던 분석 정의(연결 항목, 휠체어 경로,
우선 점검 후보)를 도메인 규칙으로 옮기고, 그 규칙이 분석 결과(평균 82.0%, 완비 37.4%, 휠체어 경로 57%, 후보 253곳)를
그대로 재현하는지 테스트로 확인합니다.

## 실행

JDK 21만 있으면 됩니다. `MONGODB_URI`가 없으면 내장 MongoDB를 자동으로 띄우고 CSV(학교 1,352곳 × 최대 5년)를 적재합니다.

```bash
./gradlew bootRun
```

- GraphiQL: http://localhost:8080/graphiql
- 실제 MongoDB에 연결: `MONGODB_URI=mongodb://... ./gradlew bootRun`
- 테스트: `./gradlew test` (단위 8개 + 통합 11개)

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

# 현장 조사 제보: 공시 등급과 비교한 결과를 돌려줌
mutation { submitSurveyReport(input: {
  schoolCode: "S010000752", item: ENTRANCE_DOOR, observedGrade: ADEQUATE, reporter: "홍길동" }) {
  disclosedGrade observedGrade mismatch } }
```

## 구조

```
domain/Accessibility.kt     11개 항목·3단계 등급·분석 규칙 (순수 Kotlin, 프레임워크 의존 없음)
school/School.kt            MongoDB 문서: 학교 1곳 = 문서 1개, 연도별 공시는 내장 배열
school/SchoolQueryService   검색·페이지네이션·위치 검색($nearSphere)·후보 조회($elemMatch)
stats/StatsService          집계 파이프라인($unwind → $match → $group)으로 요약·교육지원청 통계
survey/Survey.kt            현장 조사 제보 (쓰기 + 입력 검증)
graphql/                    스키마 매핑, @BatchMapping, 오류 분류
importer/                   CSV → MongoDB 적재 (비어 있을 때만)
```

## 설계하면서 고민한 것

| 주제 | 결정 | 이유 |
|---|---|---|
| 데이터 모델링 | 연도별 공시를 학교 문서에 **내장** | 학교당 최대 5건이라 상한이 있고, 항상 학교와 함께 읽힘. 조인 없이 한 번에 읽힘 |
| 파생 지표 | 저장할 때 도메인 규칙으로 미리 계산 (`fullyAdequate`, `priority` 등) | 읽기가 훨씬 많은 데이터. 조회·집계 쿼리가 단순해지고 인덱스를 걸 수 있음 |
| 규칙 위치 | `AccessibilityRules`를 프레임워크와 분리 | DB 없이 단위 테스트 가능, 분석 정의가 바뀌면 한 곳만 수정 |
| 통계 | 애플리케이션이 아닌 **MongoDB 집계**로 계산 | 1,341건 × 5년을 앱으로 끌어오지 않음 |
| GraphQL N+1 | `School.surveyReports`를 `@BatchMapping`으로 | 학교 20곳 조회 시 제보 쿼리 20번 → 1번 |
| 입력 안전성 | 검색어는 `Pattern.quote`, size·반경 상한 | 정규식 주입(ReDoS)·과도한 조회 방지 |
| 오류 응답 | NOT_FOUND / BAD_REQUEST / INTERNAL_ERROR 분류, 내부 메시지 숨김 | 클라이언트가 `extensions.classification`으로 분기 |
| 검증 | 분석 노트북 수치를 통합 테스트 기대값으로 | 노트북과 API가 같은 답을 낸다는 근거 |

### 테스트로 잡은 버그

요약 통계의 우선 점검 후보 수가 253이 아니라 1,341(전체)로 나왔습니다. Spring Data는 `null` 필드를 저장하지 않는데,
MongoDB 집계 **식** 안에서는 없는 필드와 `null`이 같지 않아 `{$ne: [field, null]}`이 항상 참이 됐기 때문입니다.
BSON 비교 순서(없음 < null < 값)를 이용해 `{$gt: [field, null]}`로 바꿔 해결했습니다. (일반 쿼리의 `$ne: null`과 집계 식의 동작이 다름)

## 다음 단계 (아직 하지 않은 것)

- Dockerfile + Kubernetes 매니페스트, CircleCI(또는 GitHub Actions)로 테스트·이미지 빌드 자동화
- 커서 기반 페이지네이션(Relay Connection), 쓰기 API 인증
- 제보가 쌓이면 '공시와 현장이 다른 항목' 통계 쿼리 추가

## 데이터 출처

학교알리미 정보공시 「장애인 편의시설 현황」 2021~2025, 학교 기본정보(좌표·설립연도).
전처리는 데이터시각화 프로젝트 `코드/01_전처리_학교패널.ipynb`. 범위는 초·중·고·특수학교.
