package dev.local.expenses

import java.time.LocalDate
import org.junit.Test
import org.junit.Assert.*

class SummaryTest {
    @Test fun statisticsOrderUsesSelectedPeriodAndKeepsOriginalList(){
        val date=LocalDate.of(2026,2,1)
        val cats=listOf(Category("z","Zoo"),Category("b","books"),Category("a","Art"),Category("c","Cafe"))
        fun expense(id:String,value:Long,day:LocalDate=date)=
            Entry(day=day.toEpochDay(),kind="expense",cents=-value,category=id)
        val entries=listOf(expense("b",200),expense("a",100),expense("a",100),
            expense("z",300,date.plusDays(1)),expense("a",400,date.minusMonths(1)))
        val month=Summary(entries,date,false)
        val year=Summary(entries,date,true)
        assertEquals(listOf("b","a","z","c"),cats.bySpending(month.dailyTotals).map { it.id })
        assertEquals(listOf("z","b","a","c"),cats.bySpending(month.totals).map { it.id })
        assertEquals(listOf("a","z","b","c"),cats.bySpending(year.totals).map { it.id })
        assertEquals(cats,cats.bySpending(Summary(entries,date.plusDays(2),false).dailyTotals))
        assertEquals(listOf("z","b","a","c"),cats.map { it.id })
    }
    @Test fun monthHistoryShowsNewestDaysFirstAndKeepsEachExpense(){
        val first=LocalDate.of(2024,2,1).toEpochDay()
        val last=first+28
        fun expense(day:Long,value:Long,id:String="food")=Entry(day=day,kind="expense",category=id,cents=-value)
        val rows=listOf(expense(first,100),expense(last,30200),expense(first-1,50),
            expense(last,9900),expense(last+1,20),expense(last,55,"books"),
            Entry(day=first,kind="income",cents=50000),Entry(day=last,kind="adjustment",cents=-30))
        val month=Summary(rows,LocalDate.ofEpochDay(first),false)
        val groups=month.historyByDay("food")
        assertEquals(listOf(last,first),groups.keys.toList())
        assertEquals(listOf(30200L,9900L),groups.getValue(last).map { -it.cents })
        assertEquals(40100L,groups.getValue(last).sumOf { -it.cents })
        assertEquals(month.totals["food"],groups.values.flatten().sumOf { -it.cents })
        assertTrue(month.historyByDay("missing").isEmpty())
    }

    @Test fun exactMoney(){
        assertEquals(8550L,amount("85,50"))
        assertEquals(1L,amount("0.01"))
        assertNull(amount("1.005"))
    }

    @Test fun periodAndBalance(){
        val date=LocalDate.of(2024,2,29)
        val d=date.toEpochDay()
        val entries=listOf(Entry(day=d,cents=10000,kind="income"),
            Entry(day=d,cents=-125,kind="expense",category="a"),
            Entry(day=d+1,cents=-30,kind="expense",category="b"),
            Entry(day=d,cents=200,kind="adjustment"))
        val feb=Summary(entries,date,false)
        val year=Summary(entries,date,true)
        assertEquals(10045L,feb.balance)
        assertEquals(feb.balance,year.balance)
        assertEquals(10000L,feb.income)
        assertEquals(125L,feb.bars(null)[28])
        assertEquals(155L,year.spent)
        assertEquals(0L,year.bars("a")[2])
        assertEquals(0L,Summary(entries,date.minusYears(1),true).spent)
    }

    @Test fun editingChangesOneRowAcrossPeriods(){
        val date=LocalDate.of(2026,1,31)
        val first=Entry(day=date.toEpochDay(),cents=-200,kind="expense",category="food")
        val second=first.copy(id="second")
        val changed=first.revised(350,date.plusDays(1))
        assertEquals(first.id,changed.id)
        val rows=listOf(changed,second)
        val jan=Summary(rows,date,false)
        assertEquals(listOf(second),jan.history("food"))
        assertEquals(-550L,jan.balance)
        assertEquals(350L,Summary(rows,date.plusDays(1),false).spent)
        assertEquals(550L,Summary(rows,date,true).totals["food"])
        assertThrows(IllegalArgumentException::class.java){first.revised(0,date)}
        assertThrows(IllegalArgumentException::class.java){first.copy(kind="income").revised(200,date)}
    }
    @Test fun emptyMonthAndAlreadyCreatedMonthAreIndependent(){
        val food=Category("food","Groceries")
        val catalog=listOf(food)
        val march=LocalDate.of(2026,3,1)
        val links=listOf(MonthLink(BASELINE,"food"),MonthLink(march.monthStart,null),
            MonthLink(march.plusMonths(2).monthStart,"food"))
        assertTrue(categoryList(catalog,links,march,false).isEmpty())
        assertTrue(categoryList(catalog,links,march.plusMonths(1),false).isEmpty())
        assertEquals(catalog,categoryList(catalog,links,march.plusMonths(2),false))
        assertEquals(catalog,categoryList(catalog,links,march,true))
    }

    @Test fun annualCategoriesUseStableIdsAndCalendarYears(){
        val a=Category("food","Groceries")
        val b=Category("bus","Transport")
        val jan=LocalDate.of(2026,1,1)
        val links=listOf(MonthLink(jan.minusMonths(1).monthStart,b.id),
            MonthLink(jan.monthStart,a.id),MonthLink(jan.plusMonths(1).monthStart,null),
            MonthLink(jan.plusMonths(2).monthStart,a.id))
        assertEquals(listOf(a),categoryList(listOf(a,b),links,jan,true))
        assertEquals(listOf(b),categoryList(listOf(a,b),links,jan.minusDays(1),true))
    }

    @Test fun annualDrillDown(){
        val rows=(0..11).map { Entry(day=LocalDate.of(2024,it+1,15).toEpochDay(),kind="expense",category="a",cents=-(it+1L)) }
        val bars=Summary(rows,LocalDate.of(2024,9,1),true).bars(null)
        for(i in 0..11){
            val target=monthAt(2024,i)
            assertEquals(i+1,target.monthValue)
            assertEquals(2024,target.year)
            assertEquals(bars[i],Summary(rows,target,false).spent)
        }
        assertEquals(29,monthAt(2024,1).lengthOfMonth())
    }
    @Test fun yearGraphShowsOnlySpendingForTheSelectedMonth(){
        val day=LocalDate.of(2024,2,29)
        val rows=listOf(
            Entry(day=day.toEpochDay(),kind="expense",category="food",cents=-30200),
            Entry(day=day.withDayOfMonth(1).toEpochDay(),kind="expense",category="books",cents=-9950),
            Entry(day=day.toEpochDay(),kind="income",cents=90000),
            Entry(day=day.toEpochDay(),kind="adjustment",cents=-1000),
            Entry(day=day.plusYears(1).toEpochDay(),kind="expense",category="food",cents=-500)
        )
        val bars=Summary(rows,day,true).bars(null)
        assertEquals(40150L,bars[1])
        assertEquals(0L,bars[2])
    }

    @Test fun medianSkipsEmptyMonths(){
        assertNull(medianCents(LongArray(12)))
        assertEquals(400L,medianCents(longArrayOf(0,800,100,400)))
        assertEquals(450L,medianCents(longArrayOf(0,800,100)))
    }
    @Test fun dayDoesNotLimitIncome(){
        val d=LocalDate.of(2026,3,31)
        val rows=listOf(Entry(day=d.toEpochDay(),cents=-100,kind="expense",category="a"),
            Entry(day=d.minusDays(1).toEpochDay(),cents=-150,kind="expense",category="a"),
            Entry(day=d.minusDays(1).toEpochDay(),cents=900,kind="income"))
        val s=Summary(rows,d,false)
        assertEquals(100L,s.dailyTotals["a"])
        assertEquals(250L,s.spent)
        assertEquals(900L,s.income)
    }
}
