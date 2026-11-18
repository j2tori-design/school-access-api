package io.github.j2tori.schoolaccess.domain

/** 학교 정보공시의 장애인 편의시설 11개 항목. label은 공시 원자료의 항목명(축약). */
enum class FacilityItem(val label: String) {
    ACCESS_ROAD("접근로"),
    PARKING("주차구역"),
    LEVEL_DIFFERENCE("높이차이제거"),
    ENTRANCE_DOOR("출입구문"),
    CORRIDOR("복도"),
    VERTICAL_MOVEMENT("수직이동"),
    TOILET("대변기"),
    URINAL("소변기"),
    BRAILLE_BLOCK("점자블록"),
    GUIDANCE("유도안내"),
    ALARM_EVACUATION("경보피난");

    companion object {
        fun fromLabel(label: String): FacilityItem =
            entries.firstOrNull { it.label == label } ?: throw IllegalArgumentException("알 수 없는 항목: $label")
    }
}

/** 공시 3단계 등급. score는 원자료 인코딩(적정 2, 단순 1, 미설치 0)과 같다. */
enum class Grade(val score: Int) {
    NONE(0), SIMPLE(1), ADEQUATE(2);

    companion object {
        fun of(score: Int): Grade =
            entries.firstOrNull { it.score == score } ?: throw IllegalArgumentException("알 수 없는 등급: $score")
    }
}

/** 미설치가 하나뿐인 학교를 그 하나를 고쳤을 때의 결과로 나눈 범주 (분석 보고서의 89 / 36 / 128). */
enum class PriorityCategory {
    /** 빠진 하나만 갖추면 11개 모두 적정 */
    COMPLETE_AFTER_FIX,
    /** 단순설치는 없지만 연결 외 항목(소변기·경보피난)에 다른 미설치가 남음 */
    OTHER_MISSING_REMAINS,
    /** 단순설치(규격 미달) 항목이 남음 */
    SIMPLE_REMAINS,
}

data class PriorityInfo(val missingItem: FacilityItem, val category: PriorityCategory)

/**
 * 데이터시각화 프로젝트(점선면조)의 분석 정의를 그대로 옮긴 규칙.
 * 노트북 01_전처리_학교패널 / 04_최종_발표 의 DEST_COLS, LINK_COLS, WHEEL 경로와 같다.
 */
object AccessibilityRules {
    /** 목적지 시설: 주차구역(출발)과 화장실(도착) */
    val DESTINATION = listOf(FacilityItem.PARKING, FacilityItem.TOILET)

    /** 목적지 사이를 이어 주는 연결 항목 7개 (이동 5 + 길찾기 2) */
    val LINK = listOf(
        FacilityItem.ACCESS_ROAD, FacilityItem.LEVEL_DIFFERENCE, FacilityItem.ENTRANCE_DOOR,
        FacilityItem.CORRIDOR, FacilityItem.VERTICAL_MOVEMENT,
        FacilityItem.BRAILLE_BLOCK, FacilityItem.GUIDANCE,
    )

    /** 휠체어 이용자 경로: 주차장 → 정문 가는 길 → 정문 턱 → 출입문 → 복도 → 층 이동 → 화장실 */
    val WHEELCHAIR_ROUTE = listOf(
        FacilityItem.PARKING, FacilityItem.ACCESS_ROAD, FacilityItem.LEVEL_DIFFERENCE,
        FacilityItem.ENTRANCE_DOOR, FacilityItem.CORRIDOR, FacilityItem.VERTICAL_MOVEMENT, FacilityItem.TOILET,
    )

    fun evaluate(grades: Map<FacilityItem, Grade>): Evaluation {
        require(grades.keys.containsAll(FacilityItem.entries)) {
            "11개 항목이 모두 있어야 합니다. 빠진 항목: ${FacilityItem.entries - grades.keys}"
        }
        val adequateCount = grades.values.count { it == Grade.ADEQUATE }
        val destinationInstalled = DESTINATION.all { grades.getValue(it) != Grade.NONE }
        val missingLinks = LINK.filter { grades.getValue(it) == Grade.NONE }
        val connectionGap = destinationInstalled && missingLinks.isNotEmpty()

        val priority = if (connectionGap && missingLinks.size == 1) {
            val category = when {
                adequateCount == FacilityItem.entries.size - 1 -> PriorityCategory.COMPLETE_AFTER_FIX
                grades.values.any { it == Grade.SIMPLE } -> PriorityCategory.SIMPLE_REMAINS
                else -> PriorityCategory.OTHER_MISSING_REMAINS
            }
            PriorityInfo(missingLinks.single(), category)
        } else null

        return Evaluation(
            adequateCount = adequateCount,
            fullyAdequate = adequateCount == FacilityItem.entries.size,
            destinationInstalled = destinationInstalled,
            linkMissingCount = missingLinks.size,
            connectionGap = connectionGap,
            seamlessWheelchairRoute = WHEELCHAIR_ROUTE.all { grades.getValue(it) == Grade.ADEQUATE },
            priority = priority,
        )
    }

    data class Evaluation(
        val adequateCount: Int,
        val fullyAdequate: Boolean,
        val destinationInstalled: Boolean,
        val linkMissingCount: Int,
        val connectionGap: Boolean,
        val seamlessWheelchairRoute: Boolean,
        val priority: PriorityInfo?,
    )
}
