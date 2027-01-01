package dev.local.expenses

import org.json.JSONObject
import java.time.LocalDate

data class DailyValue(val date:LocalDate,val kind:String,val name:String,val cents:Long,val parts:List<Long> = emptyList()) {
    val amounts get()=when {
        parts.isNotEmpty() -> parts
        cents==0L -> emptyList()
        else -> listOf(cents)
    }
}
data class SheetCategory(val month:LocalDate,val name:String)
data class ImportFile(val file:String,val values:List<DailyValue>,val categories:List<SheetCategory> = emptyList())
data class Change(val value:DailyValue,val old:List<Entry>) {
    val before get()=old.sumOf { it.cents }
}

class CurrencyMismatch(val required:LedgerCurrency):IllegalArgumentException()

fun importYear(file:String,currency:LedgerCurrency):Int {
    val match=requireNotNull(Regex("calculations-([0-9]{4})(?:-(UAH|EUR))?\\.ods").matchEntire(file))
    val required=LedgerCurrency.valueOf(match.groupValues[2].ifEmpty { "UAH" })
    if(currency!=required)throw CurrencyMismatch(required)
    return match.groupValues[1].toInt().also { require(it>0) }
}

fun parseImport(bytes:ByteArray,currency:LedgerCurrency):ImportFile {
    val root=JSONObject(bytes.decodeToString(throwOnInvalidSequence=true))
    val file=root.getString("file")
    val version=root.get("version")
    require(version==1 || version==2)
    val year=importYear(file,currency)
    val labels=root.getJSONArray("categories")
    require(labels.length()<=10000)
    val categories=List(labels.length()) { i ->
        val item=labels.getJSONObject(i)
        val month=java.time.YearMonth.parse(item.getString("month")).atDay(1)
        val name=item.getString("name")
        require(month.year==year && year in 1..9999)
        require(name.length in 1..24 && name.isNotBlank() && name==name.trim() && name.none { it.isISOControl() })
        SheetCategory(month,name)
    }
    val valid=categories.map { it.month.monthStart to it.name }.toSet()
    require(valid.size==categories.size)
    val rows=root.getJSONArray("values")
    require(rows.length() in 0..50000)
    var remaining=50000
    return ImportFile(file,List(rows.length()) { i ->
        val row=rows.getJSONObject(i)
        val date=LocalDate.parse(row.getString("date"))
        require(date.year in 1..9999 && date.year==year)
        val kind=row.getString("kind")
        val name=row.getString("name")
        val raw=row.get("cents")
        require(raw is Int || raw is Long)
        val cents=row.getLong("cents")
        val parts=if(row.has("parts")) {
            val terms=row.getJSONArray("parts")
            require(version==2 && kind=="expense" && terms.length() in 2..remaining)
            List(terms.length()) { index ->
                val term=terms.get(index)
                require(term is Int || term is Long)
                terms.getLong(index).also { require(it in -999999999999L..-1L) }
            }.also { require(it.sum()==cents) }
        } else {
            require(cents in -999999999999L..999999999999L)
            emptyList()
        }
        remaining-=maxOf(1,parts.size)
        require(remaining>=0)
        when(kind){
            "expense" -> require(cents<=0 && (date.monthStart to name) in valid)
            "income" -> require(cents>=0 && name.isEmpty())
            "adjustment" -> require(name.isEmpty())
            else -> error("Unknown kind")
        }
        DailyValue(date,kind,name,cents,parts)
    },categories)
}

data class ImportPreview(val file:String,val snapshot:Snapshot,val changes:List<Change>,val additions:List<SheetCategory>) {
    val removed get()=changes.sumOf { it.old.size }
    val inserted get()=changes.sumOf { it.value.amounts.size }
    val balance get()=snapshot.entries.sumOf { it.cents }+changes.sumOf { it.value.cents-it.before }
}

fun preview(snapshot:Snapshot,input:ImportFile):ImportPreview {
    val names=snapshot.categories.associateBy { it.id }
    val groups=snapshot.entries.groupBy { Triple(it.day,it.kind,it.category) }
    val seen=hashSetOf<Triple<Long,String,String>>()
    val ids=java.util.TreeMap<String,String>(String.CASE_INSENSITIVE_ORDER)
    for(c in names.values) ids[c.name]=c.id
    val changes=input.values.mapNotNull { v ->
        val day=v.date.toEpochDay()
        val id=if(v.kind=="expense") ids.getOrPut(v.name){"new:"+v.name} else null
        require(seen.add(Triple(day,v.kind,id.orEmpty())))
        val old=groups[Triple(day,v.kind,id)].orEmpty()
        val unchanged=if(v.parts.isEmpty()) old.sumOf { it.cents }==v.cents
            else old.map { it.cents }==v.parts
        if(unchanged) null else Change(v,old)
    }
    val linked=snapshot.months.toHashSet()
    val additions=input.categories.filter { MonthLink(it.month.monthStart,ids[it.name]?: "new:"+it.name) !in linked }
    return ImportPreview(input.file,snapshot,changes,additions)
}

