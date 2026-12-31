package dev.local.expenses

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import java.util.UUID

@Entity
data class Category(@PrimaryKey val id:String = UUID.randomUUID().toString(), val name:String)

@Entity(indices=[Index("day")])
data class Entry(
    @PrimaryKey val id:String = UUID.randomUUID().toString(),
    val day:Long, val cents:Long, val kind:String, val category:String?=null
)


// A separate marker distinguishes an intentionally empty month from an unseen month.
@Entity
data class ExpenseMonth(@PrimaryKey val start:Long)

@Entity(primaryKeys=["start","category"])
data class MonthlyCategory(val start:Long,val category:String)

data class MonthLink(val start:Long,val category:String?)
val LocalDate.monthStart:Long get()=withDayOfMonth(1).toEpochDay()

// Baseline used only when opening dates earlier than all recorded months.
const val BASELINE = -400000000000L

fun seedMonths(db:SupportSQLiteDatabase) {
    db.execSQL("INSERT INTO ExpenseMonth(start) VALUES (?)",arrayOf(BASELINE))
    db.execSQL("INSERT OR IGNORE INTO ExpenseMonth(start) VALUES (?)",arrayOf(LocalDate.now().monthStart))
    db.query("SELECT DISTINCT day FROM Entry").use { rows ->
        val months=mutableSetOf<Long>()
        while(rows.moveToNext()) months.add(LocalDate.ofEpochDay(rows.getLong(0)).monthStart)
        for(start in months)db.execSQL("INSERT OR IGNORE INTO ExpenseMonth(start) VALUES (?)",arrayOf(start))
    }
    db.execSQL("INSERT INTO MonthlyCategory(start,category) SELECT m.start,c.id FROM ExpenseMonth m CROSS JOIN Category c ORDER BY m.start,c.rowid")
}

val MONTH_MIGRATION=object:Migration(1,2){
    override fun migrate(db:SupportSQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS ExpenseMonth (start INTEGER NOT NULL, PRIMARY KEY(start))")
        db.execSQL("CREATE TABLE IF NOT EXISTS MonthlyCategory (start INTEGER NOT NULL, category TEXT NOT NULL, PRIMARY KEY(start,category))")
        seedMonths(db)
    }
}

fun categoryList(catalog:List<Category>, links:List<MonthLink>, date:LocalDate, annual:Boolean):List<Category>{
    val start=date.monthStart
    val first=date.withDayOfYear(1).toEpochDay()
    val end=date.withDayOfYear(1).plusYears(1).toEpochDay()
    val nearest=links.filter { it.start<=start }.maxOfOrNull { it.start }
    val ids=links.asSequence().filter {
        if(annual)it.start in first until end else it.start==nearest
    }.mapNotNull { it.category }.distinct()
    val byId=catalog.associateBy { it.id }
    if(!annual)return ids.mapNotNull { byId[it] }.toList()
    val included=ids.toSet()
    return catalog.filter { it.id in included }
}

@Dao
abstract class Ledger {
    @Query("SELECT * FROM Entry ORDER BY day, rowid")
    protected abstract suspend fun allEntries():List<Entry>
    @Query("SELECT m.start AS start, c.category AS category FROM ExpenseMonth m LEFT JOIN MonthlyCategory c ON m.start=c.start ORDER BY m.start,c.rowid")
    protected abstract suspend fun allMonths():List<MonthLink>
    @Transaction open suspend fun snapshot()=Snapshot(catalog(),allMonths(),allEntries())

    @Query("DELETE FROM Entry WHERE id=:id")
    protected abstract suspend fun removeImportedTarget(id:String):Int

    @Transaction open suspend fun applyImport(plan:ImportPreview) {
        check(snapshot()==plan.snapshot) { "Ledger changed during review" }
        val byName=java.util.TreeMap<String,Category>(String.CASE_INSENSITIVE_ORDER)
        for(c in plan.snapshot.categories) byName[c.name]=c
        val starts=plan.changes.map { it.value.date.monthStart }+plan.additions.map { it.month.monthStart }
        for(start in starts.distinct().sorted()) openMonth(start)
        for(item in plan.additions) {
            val category=byName[item.name] ?: Category(name=item.name).also { add(it);byName[item.name]=it }
            attach(MonthlyCategory(item.month.monthStart,category.id))
        }
        for(change in plan.changes) {
            val v=change.value
            for(old in change.old) check(removeImportedTarget(old.id)==1)
            if(v.cents==0L) continue
            val id=if(v.kind=="expense") requireNotNull(byName[v.name]).id else null
            for(amount in v.amounts) {
                insertEntry(Entry(day=v.date.toEpochDay(),kind=v.kind,cents=amount,category=id))
            }
        }
    }
    @Query("SELECT * FROM Category ORDER BY rowid") abstract fun categories():Flow<List<Category>>
    @Query("SELECT * FROM Entry ORDER BY day DESC, rowid DESC") abstract fun entries():Flow<List<Entry>>
    @Query("UPDATE Entry SET cents=:cents WHERE id=:id AND day=:day AND kind=:kind AND cents=:previous")
    protected abstract suspend fun updateAmount(id:String,kind:String,cents:Long,day:Long,previous:Long):Int

    @Query("DELETE FROM Entry WHERE id=:id AND kind IN ('income','expense')")
    abstract suspend fun erase(id:String):Int

    suspend fun edit(row:Entry, value:Long, date:LocalDate):Boolean {
        require(row.day==date.toEpochDay() && value>0 && row.kind in setOf("expense","income"))
        val cents=if(row.kind=="income")value else -value
        return updateAmount(row.id,row.kind,cents,row.day,row.cents)==1
    }

    @Query("SELECT m.start AS start, c.category AS category FROM ExpenseMonth m LEFT JOIN MonthlyCategory c ON m.start=c.start ORDER BY m.start,c.rowid")
    abstract fun months():Flow<List<MonthLink>>

    @Insert(onConflict=OnConflictStrategy.IGNORE)
    protected abstract suspend fun createMonth(month:ExpenseMonth):Long

    @Query("INSERT INTO MonthlyCategory(start,category) SELECT :start,category FROM MonthlyCategory WHERE start=(SELECT MAX(start) FROM ExpenseMonth WHERE start<:start) ORDER BY rowid")
    protected abstract suspend fun inherit(start:Long)

    @Transaction open suspend fun openMonth(start:Long){
        require(start==LocalDate.ofEpochDay(start).monthStart)
        if(createMonth(ExpenseMonth(start)) != -1L) inherit(start)
    }

    @Query("SELECT * FROM Category ORDER BY rowid")
    protected abstract suspend fun catalog():List<Category>
    @Insert protected abstract suspend fun add(category:Category)
    @Insert(onConflict=OnConflictStrategy.IGNORE)
    protected abstract suspend fun attach(link:MonthlyCategory):Long

    @Transaction open suspend fun addToMonth(start:Long,name:String):Boolean {
        openMonth(start)
        val category=catalog().firstOrNull { it.name.equals(name,true) }
            ?: Category(name=name).also { add(it) }
        return attach(MonthlyCategory(start,category.id)) != -1L
    }

    @Query("SELECT EXISTS(SELECT 1 FROM MonthlyCategory WHERE start=:start AND category=:id)")
    protected abstract suspend fun active(start:Long,id:String):Boolean
    @Query("DELETE FROM MonthlyCategory WHERE start=:start AND category=:id")
    protected abstract suspend fun detach(start:Long,id:String):Int
    @Query("DELETE FROM Entry WHERE kind='expense' AND category=:id AND day>=:start AND day<:end")
    protected abstract suspend fun deleteExpenses(start:Long,end:Long,id:String)
    @Query("SELECT * FROM Entry WHERE kind='expense' AND category=:id AND day>=:start AND day<:end")
    protected abstract suspend fun expensesBetween(start:Long,end:Long,id:String):List<Entry>

    @Transaction open suspend fun removeMonth(start:Long,id:String,confirmed:List<Entry>):Boolean {
        val first=LocalDate.ofEpochDay(start)
        require(first.dayOfMonth==1)
        val end=first.plusMonths(1).toEpochDay()
        if(!active(start,id) || expensesBetween(start,end,id).toSet()!=confirmed.toSet())return false
        deleteExpenses(start,end,id)
        check(detach(start,id)==1)
        return true
    }

    @Insert protected abstract suspend fun insertEntry(entry:Entry)
    @Transaction open suspend fun record(entry:Entry):Boolean {
        val start=LocalDate.ofEpochDay(entry.day).monthStart
        openMonth(start)
        if(entry.kind=="expense" && !active(start,requireNotNull(entry.category)))return false
        insertEntry(entry)
        return true
    }
    @Query("SELECT COALESCE(SUM(cents),0) FROM Entry") abstract suspend fun balance():Long
    @Transaction open suspend fun adjust(target:Long) {
        val delta = target - balance()
        if(delta!=0L) record(Entry(day=LocalDate.now().toEpochDay(), cents=delta, kind="adjustment"))
    }
}

@Database(entities=[Category::class, Entry::class, ExpenseMonth::class, MonthlyCategory::class],version=2,exportSchema=false)
abstract class Store:RoomDatabase(){ abstract fun ledger():Ledger }

fun amount(text:String):Long? {
    val normalized=text.trim().replace(',','.')
    if(!Regex("-?[0-9]{1,10}([.][0-9]{1,2})?").matches(normalized)) return null
    return normalized.toBigDecimal().movePointRight(2).longValueExact()
}

fun List<Category>.bySpending(totals:Map<String?,Long>):List<Category> =
    sortedByDescending { totals[it.id] ?: 0L }

class Summary(entries:List<Entry>, val month:LocalDate, val yearly:Boolean) {
    val balance=entries.sumOf { it.cents }
    private val start=if(yearly) month.withDayOfYear(1) else month.withDayOfMonth(1)
    private val end=if(yearly) start.plusYears(1) else start.plusMonths(1)
    private val period=entries.filter { it.day in start.toEpochDay() until end.toEpochDay() }
    val deposits=period.filter { it.kind=="income" }
    val income=deposits.sumOf { it.cents }
    private val expenses=period.filter { it.kind=="expense" }
    val daily=expenses.filter { it.day==month.toEpochDay() }
    val dailyTotals=daily.groupBy { it.category }.mapValues { (_,rows)->rows.sumOf { -it.cents } }
    fun history(id:String)=expenses.filter { it.category==id }
    fun historyByDay(id:String)=history(id).groupBy { it.day }.toSortedMap(reverseOrder())
    val totals=expenses.groupBy { it.category }.mapValues { group -> group.value.sumOf { -it.cents } }
    val spent=totals.values.sum()
    fun bars(category:String?):LongArray {
        val result=LongArray(if(yearly) 12 else month.lengthOfMonth())
        expenses.filter { category==null || it.category==category }.forEach {
            val date=LocalDate.ofEpochDay(it.day)
            result[(if(yearly) date.monthValue else date.dayOfMonth)-1]-=it.cents
        }
        return result
    }
}
fun Entry.revised(value:Long,date:LocalDate):Entry {
    require(kind=="expense" && category!=null && value>0)
    return copy(cents=-value,day=date.toEpochDay())
}

fun monthAt(year:Int,slot:Int):LocalDate {
    require(slot in 0..11)
    return LocalDate.of(year,slot+1,1)
}

fun medianCents(bars:LongArray):Long? {
    val sorted=bars.filter { it>0 }.sorted()
    if(sorted.isEmpty())return null
    val lo=sorted[(sorted.size-1)/2]
    val hi=sorted[sorted.size/2]
    return lo+(hi-lo+1)/2
}

