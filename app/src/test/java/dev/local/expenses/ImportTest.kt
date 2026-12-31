package dev.local.expenses

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ImportTest {
    private val day=LocalDate.of(2026,1,3)
    private val old=listOf(-150L,-300L).map { Entry(day=day.toEpochDay(),kind="expense",category="a",cents=it) }
    private val snapshot=Snapshot(listOf(Category("a","Books")),emptyList(),old)
    private fun input(vararg values:Long)=ImportFile("calculations-2026.ods",values.map { DailyValue(day,"expense","books",it) })

    @Test fun unchangedTotalsPreserveIndividualEntries(){
        assertTrue(preview(snapshot,input(-450)).changes.isEmpty())
    }
    @Test fun changedTotalReplacesOnlyMatchingGroup(){
        val plan=preview(snapshot,input(-375))
        assertEquals(old,plan.changes.single().old)
        assertEquals(-375L,plan.balance)
        assertEquals(2,plan.removed)
        assertEquals(0L,preview(snapshot,input(0)).balance)
    }
    @Test(expected=IllegalArgumentException::class)
    fun rejectDuplicateTargets(){preview(snapshot,input(0,-200))}
    @Test fun directionInCode(){
        val tail="|192.168.1.20|54321|"+"a".repeat(43)+"|"+"b".repeat(43)
        assertTrue(destination("trackerI"+tail).importing)
        assertFalse(destination("tracker1"+tail).importing)
    }

    @Test fun emptyLedgerAddsCategoriesEvenWithoutAmounts(){
        val labels=listOf(SheetCategory(day.withDayOfMonth(1),"Books"))
        val plan=preview(Snapshot(emptyList(),emptyList(),emptyList()),ImportFile("calculations-2026.ods",emptyList(),labels))
        assertEquals(labels,plan.additions)
        assertTrue(plan.changes.isEmpty())
    }

    @Test fun splitWithSameTotalIsAppliedOnce(){
        val parts=listOf(-30200L,-9900L)
        val input=ImportFile("calculations-2026.ods",listOf(DailyValue(day,"expense","Books",-40100,parts)))
        val merged=snapshot.copy(entries=listOf(old.first().copy(cents=-40100)))
        val plan=preview(merged,input)
        assertEquals(1,plan.removed)
        assertEquals(2,plan.inserted)
        assertEquals(-40100L,plan.balance)
        val saved=plan.changes.single().value.amounts.map { Entry(day=day.toEpochDay(),kind="expense",category="a",cents=it) }
        assertEquals(parts,saved.map { it.cents })
        assertTrue(preview(snapshot.copy(entries=saved),input).changes.isEmpty())
    }
}
