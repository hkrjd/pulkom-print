package com.otgprint.app.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SheetPlanTest {
    private val six = (0..5).toList()
    private val five = (0..4).toList()
    private fun pages(sides: List<Side>?) = sides?.map { it.pages }

    @Test
    fun oneSided() {
        val plan = planJob(five, 1, false, false, false)
        assertEquals(5, plan.sheets)
        assertNull(plan.second)
        assertEquals(listOf(listOf(0, 1), listOf(2, 3), listOf(4)), pages(planJob(five, 2, false, false, false).first))
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(4)), pages(planJob(five, 4, false, false, false).first))
    }

    @Test
    fun twoSidedInOrder() {
        val plan = planJob(six, 1, true, false, false)
        assertEquals(listOf(listOf(0), listOf(2), listOf(4)), pages(plan.first))
        assertEquals(listOf(listOf(1), listOf(3), listOf(5)), pages(plan.second))
        assertEquals(3, plan.sheets)
    }

    @Test
    fun twoSidedReversed() {
        assertEquals(listOf(listOf(5), listOf(3), listOf(1)), pages(planJob(six, 1, true, true, false).second))
    }

    @Test
    fun oddPageCount() {
        // In order, the last sheet has no back and nothing needs to feed for it.
        assertEquals(listOf(listOf(1), listOf(3)), pages(planJob(five, 1, true, false, false).second))
        // Reversed, that sheet feeds first, so it must pass through blank.
        assertEquals(listOf(emptyList(), listOf(3), listOf(1)), pages(planJob(five, 1, true, true, false).second))
    }

    @Test
    fun singlePageHasNoSecondSide() {
        assertNull(planJob(listOf(0), 1, true, true, false).second)
    }

    @Test
    fun backsTurnForTwoPerSheet() {
        assertEquals(false, planJob(six, 1, true, false, false).second!!.first().turned)
        assertEquals(true, planJob(six, 2, true, false, false).second!!.first().turned)
        assertEquals(false, planJob(six, 2, true, false, true).second!!.first().turned)
        assertEquals(true, planJob(six, 1, true, false, true).second!!.first().turned)
        assertEquals(false, planJob(six, 2, true, false, false).first.first().turned)
    }
}
