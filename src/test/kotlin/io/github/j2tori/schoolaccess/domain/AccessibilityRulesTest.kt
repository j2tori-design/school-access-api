package io.github.j2tori.schoolaccess.domain

import io.github.j2tori.schoolaccess.domain.FacilityItem.*
import io.github.j2tori.schoolaccess.domain.Grade.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccessibilityRulesTest {

    private fun grades(vararg overrides: Pair<FacilityItem, Grade>): Map<FacilityItem, Grade> =
        FacilityItem.entries.associateWith { ADEQUATE } + overrides

    @Test
    fun `11개 모두 적정이면 완비이고 휠체어 경로도 끊기지 않는다`() {
        val e = AccessibilityRules.evaluate(grades())
        assertEquals(11, e.adequateCount)
        assertTrue(e.fullyAdequate)
        assertTrue(e.seamlessWheelchairRoute)
        assertFalse(e.connectionGap)
        assertNull(e.priority)
    }

    @Test
    fun `연결 항목 하나만 미설치이고 나머지가 적정이면 그 하나로 완비되는 후보`() {
        val e = AccessibilityRules.evaluate(grades(CORRIDOR to NONE))
        assertTrue(e.connectionGap)
        assertEquals(PriorityInfo(CORRIDOR, PriorityCategory.COMPLETE_AFTER_FIX), e.priority)
        assertFalse(e.seamlessWheelchairRoute)
    }

    @Test
    fun `단순설치가 남아 있으면 SIMPLE_REMAINS`() {
        val e = AccessibilityRules.evaluate(grades(GUIDANCE to NONE, URINAL to SIMPLE))
        assertEquals(PriorityCategory.SIMPLE_REMAINS, e.priority?.category)
    }

    @Test
    fun `연결 외 항목(경보피난)에 다른 미설치가 남으면 OTHER_MISSING_REMAINS`() {
        val e = AccessibilityRules.evaluate(grades(BRAILLE_BLOCK to NONE, ALARM_EVACUATION to NONE))
        assertEquals(1, e.linkMissingCount)
        assertEquals(PriorityCategory.OTHER_MISSING_REMAINS, e.priority?.category)
    }

    @Test
    fun `목적지(화장실)가 없으면 연결 공백도, 후보도 아니다`() {
        val e = AccessibilityRules.evaluate(grades(TOILET to NONE, CORRIDOR to NONE))
        assertFalse(e.destinationInstalled)
        assertFalse(e.connectionGap)
        assertNull(e.priority)
    }

    @Test
    fun `연결 항목 미설치가 둘 이상이면 후보가 아니다`() {
        val e = AccessibilityRules.evaluate(grades(CORRIDOR to NONE, GUIDANCE to NONE))
        assertEquals(2, e.linkMissingCount)
        assertNull(e.priority)
    }

    @Test
    fun `단순설치는 휠체어 경로를 끊는다 (적정 기준)`() {
        val e = AccessibilityRules.evaluate(grades(LEVEL_DIFFERENCE to SIMPLE))
        assertFalse(e.seamlessWheelchairRoute)
        assertFalse(e.connectionGap)
    }

    @Test
    fun `항목이 빠진 입력은 거부한다`() {
        assertFailsWith<IllegalArgumentException> {
            AccessibilityRules.evaluate(mapOf(CORRIDOR to ADEQUATE))
        }
    }
}
