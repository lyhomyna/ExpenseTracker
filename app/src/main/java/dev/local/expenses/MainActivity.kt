package dev.local.expenses

import android.os.Bundle
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlin.math.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.semantics.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

private val symbols=listOf(Icons.Outlined.ShoppingBasket,Icons.Outlined.DirectionsBus,Icons.Outlined.LocalCafe,Icons.Outlined.Home,Icons.Outlined.Category,Icons.Outlined.FavoriteBorder,Icons.Outlined.FitnessCenter,Icons.Outlined.Checkroom)
private val colors=TrackerColors.categories
enum class LedgerCurrency(val symbol:String,val database:String) {
    UAH("₴","expenses.db"), EUR("€","expenses-eur.db");
    fun money(v:Long)="%,.2f".format(Locale.US,v.toBigDecimal().movePointLeft(2)).removeSuffix(".00")+" "+symbol
}
val LocalCurrency=staticCompositionLocalOf { LedgerCurrency.UAH }
private val shape=TrackerShapes.card
private val LocalDate.label:String get()=format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.US))

class MainActivity:ComponentActivity(){
    companion object { private val stores=mutableMapOf<LedgerCurrency,Store>() }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.decorView.filterTouchesWhenObscured = true
        enableEdgeToEdge()
        fun database(currency:LedgerCurrency)=stores.getOrPut(currency) {
            Room.databaseBuilder(applicationContext,Store::class.java,currency.database)
            .addMigrations(MONTH_MIGRATION)
            .addCallback(object:androidx.room.RoomDatabase.Callback(){
                override fun onCreate(db:SupportSQLiteDatabase){
                    seedMonths(db)
                }
            }).build()
        }
        val prefs=getSharedPreferences("appearance", MODE_PRIVATE)
        setContent {
            var currency by remember {
                mutableStateOf(LedgerCurrency.entries.firstOrNull { it.name==prefs.getString("currency",null) } ?: LedgerCurrency.UAH)
            }
            var dark by remember { mutableStateOf(prefs.getBoolean("dark",false)) }
            SideEffect {
                val controller=androidx.core.view.WindowCompat.getInsetsController(window,window.decorView)
                controller.isAppearanceLightStatusBars=!dark
                controller.isAppearanceLightNavigationBars=!dark
            }
            TrackerTheme(dark){
                Surface(Modifier.fillMaxSize()){
                    key(currency) {
                        CompositionLocalProvider(LocalCurrency provides currency) {
                            val db=remember(currency){ database(currency).ledger() }
                            Tracker(db,dark,theme={ dark=!dark;prefs.edit().putBoolean("dark",dark).apply() }) { next ->
                                prefs.edit().putString("currency",next.name).apply()
                                currency=next
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable fun Action(icon:ImageVector,name:String,click:()->Unit){
    IconButton(onClick=click,modifier=Modifier.background(MaterialTheme.colorScheme.surfaceContainer,CircleShape)){
        Icon(icon,name,Modifier.size(TrackerSize.icon))
    }
}

@Composable private fun Tracker(db:Ledger,dark:Boolean,theme:()->Unit,switch:(LedgerCurrency)->Unit){
    val currency=LocalCurrency.current
    val money=currency::money
    val links by remember(db){db.months()}.collectAsState(emptyList())
    val catalog by remember(db){db.categories()}.collectAsState(emptyList())
    val entries by remember(db){db.entries()}.collectAsState(emptyList())
    var stats by rememberSaveable { mutableStateOf(false) }
    var year by rememberSaveable { mutableStateOf(false) }

    var stamp by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    var periodStamp by rememberSaveable { mutableLongStateOf(stamp) }
    var page by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var dialog by rememberSaveable { mutableStateOf("") }
    val incomePage=page=="income"
    val detail=page.isNotEmpty()
    val home=!detail&&!stats
    val date=LocalDate.ofEpochDay(if(stats||incomePage)periodStamp else stamp)
    val annual=stats&&year
    val summary=remember(entries,date,annual){Summary(entries,date,annual)}
    val cats=remember(catalog,links,date.monthStart,annual){
        categoryList(catalog,links,date,annual)
    }
    val category=cats.find { it.id==page }
    val context=LocalContext.current
    val displayedTotals=if(stats) summary.totals else summary.dailyTotals
    val rows=remember(cats,displayedTotals){cats.bySpending(displayedTotals)}
    LaunchedEffect(db,stats,incomePage,date.monthStart){
        if(!stats&&!incomePage)try {
            db.openMonth(date.monthStart)
        } catch(e:android.database.sqlite.SQLiteException){
            android.widget.Toast.makeText(context,"Could not initialize this month.",android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(detail,category,catalog,links,date.monthStart){
        if(detail&&!incomePage&&category==null&&catalog.isNotEmpty()&&links.isNotEmpty()){
            page=""
            android.widget.Toast.makeText(context,"Category unavailable in "+date.label,android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val palette=MaterialTheme.colorScheme
    val tint=palette.primary
    val scope=rememberCoroutineScope()
    fun change(d:LocalDate){
        if(stats||incomePage)periodStamp=d.toEpochDay() else stamp=d.toEpochDay()
        selected=null
    }
    fun navigate(){
        if(home){stats=true;periodStamp=stamp;year=false}
        else {stats=false;page=""}
        selected=null
    }
    BackHandler(!home&&dialog.isEmpty()){navigate()}
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
    // Reserve room for the list and keypad in short windows and at large font scales.
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val minHeight = (if(detail) TrackerSize.detailHeight else TrackerSize.screenHeight) + TrackerSize.textReserve * (scale-1f)
    val overflow = maxHeight < minHeight
    val outerScroll = rememberScrollState()
    LaunchedEffect(page,stats) { outerScroll.scrollTo(0) }
    Column(Modifier.widthIn(max=TrackerSize.maxWidth).fillMaxWidth()
        .then(if(overflow) Modifier.verticalScroll(outerScroll).height(minHeight) else Modifier.fillMaxHeight())
        .padding(horizontal=Spacing.screen),verticalArrangement=Arrangement.spacedBy(Spacing.section)){
        Row(Modifier.fillMaxWidth().padding(top=Spacing.sm),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(Spacing.xs)){
            Text(when{stats->"Statistics";incomePage->"Income";else->category?.name?:"Expenses"},Modifier.weight(1f),style=TrackerType.title,maxLines=2,overflow=TextOverflow.Ellipsis)

            if(home)Action(Icons.Outlined.Add,"Add category"){dialog="category"}
            Action(if(home)Icons.Outlined.BarChart else Icons.Outlined.Home,if(home)"Statistics" else "Expenses"){navigate()}
            DataMenu(db,dark,theme,switch)
        }
        if(home) Row(Modifier.height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(Spacing.sm)){
            for(income in listOf(false,true)){
                val bg=if(!income)palette.surfaceContainer else palette.tertiaryContainer
                Column(Modifier.weight(1f).fillMaxHeight().clip(shape).background(bg).clickable { if(income){periodStamp=stamp;page="income"}else dialog="balance" }.padding(Spacing.card),verticalArrangement=Arrangement.spacedBy(Spacing.xs)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text(if(!income)"Balance" else "Monthly income",Modifier.weight(1f),style=TrackerType.secondary)
                        Icon(if(income)Icons.Outlined.AddCircleOutline else Icons.Outlined.Edit,null,Modifier.size(TrackerSize.hintIcon))
                    }
                    Text(if(income)(if(summary.income>0)"+" else "")+money(summary.income) else money(summary.balance),style=TrackerType.amount)
                }
            }
        }
        Column(Modifier.fillMaxWidth().clip(shape).background(palette.primaryContainer).padding(horizontal=Spacing.card,vertical=Spacing.sm),horizontalAlignment=Alignment.CenterHorizontally){
            if(stats)Row(Modifier.background(palette.surface.copy(alpha=.4f),CircleShape).padding(Spacing.xs)){
                listOf(false,true).forEach { annual ->
                    Box(Modifier.weight(1f).heightIn(min=TrackerSize.touch).clip(CircleShape).background(selectedFill(year==annual)).clickable {year=annual;selected=null},contentAlignment=Alignment.Center){
                        Text(if(annual)"Year" else "Month",fontWeight=FontWeight.Medium)
                    }
                }
            }

            DateControls(date,stats||incomePage,annual){change(it)}
            val shown=when{
                incomePage->summary.income
                stats->summary.spent
                category!=null->summary.dailyTotals[page]?:0L
                else->summary.dailyTotals.values.sum()
            }
            if(home)Text("Daily expenses",style=TrackerType.caption)
            Text(money(shown),style=if(detail)TrackerType.title else TrackerType.total)
            if(home)Days(summary,tint){change(it)}
        }
        if(detail){
            if(category!=null||incomePage)Detail(category,entries,db,date,{navigate()})
        }else{
            fun pick(id:String){selected=if(selected==id)null else id}
            var historyId by rememberSaveable(stats,annual,date.monthStart){mutableStateOf<String?>(null)}
            fun showHistory(id:String){historyId=id}
            if(stats && !annual) cats.find { it.id==historyId }?.let { c ->
                CategoryHistory(c,summary){historyId=null}
            }
            if(annual)YearGraph(summary,tint){ month->change(month);year=false }
            else if(stats)Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
                Pie(cats,summary,selected,::pick,::showHistory)
            }
            val listState=key(stats,annual,date){rememberLazyListState()}
            LazyColumn(Modifier.weight(1f),state=listState){
                if(cats.isEmpty()&&home)item{Text("Tap + to add your first category.")}
                items(rows,key={it.id}){ c ->
                    val value=displayedTotals[c.id]?:0L
                    val active=selected==c.id
                    Row(Modifier.fillMaxWidth().then(if(active)Modifier.border(TrackerSize.stroke,c.tint(),TrackerShapes.badge) else Modifier)
                        .then(when {
                            home -> Modifier.clickable { page=c.id }
                            annual -> Modifier
                            else -> Modifier.combinedClickable(
                                onClick={if(value>0)pick(c.id)},
                                onLongClickLabel="Show expenses by day",
                                onLongClick={showHistory(c.id)}
                            )
                        }).heightIn(min=TrackerSize.row).padding(vertical=Spacing.sm,horizontal=Spacing.xs),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(Spacing.rowGap)){
                        Box(Modifier.size(if(stats)TrackerSize.touch else TrackerSize.badge,TrackerSize.badge).background(if(stats)c.tint() else c.tint().copy(alpha=.23f),TrackerShapes.badge),contentAlignment=Alignment.Center){
                            if(stats)Text(percent(value,summary.spent),style=TrackerType.secondary,color=Color.Black,fontWeight=FontWeight.Bold)
                            else Icon(symbols.getOrNull(c.id.removePrefix("default-").toIntOrNull()?:-1)?:Icons.Outlined.Sell,null,Modifier.size(TrackerSize.icon))
                        }
                        Text(c.name,Modifier.weight(1f),fontWeight=FontWeight.Medium)
                        Text(money(value),fontWeight=FontWeight.Medium)
                        if(home)Icon(Icons.Outlined.ChevronRight,null,Modifier.size(TrackerSize.hintIcon))
                    }
                    HorizontalDivider(color=palette.surfaceContainer)
                }
            }
        }
    }
    }
    if(dialog.isNotEmpty()){
        val nameMode=dialog=="category"
        var input by remember(dialog){mutableStateOf(if(nameMode)"" else summary.balance.toBigDecimal().movePointLeft(2).toPlainString())}
        var error by remember {mutableStateOf("")}
        var busy by remember {mutableStateOf(false)}
        AlertDialog(onDismissRequest={if(!busy)dialog=""},title={Text(if(nameMode)"Add category · "+date.label else "Set current balance")},text={
            Column{
                FocusedInput(input,if(nameMode)"Category name" else "Amount (${currency.symbol})",nameMode){ input=it;error="" }
                if(!nameMode)Text("This adjustment does not count as income or spending.",style=TrackerType.secondary)
                if(error.isNotEmpty())Text(error,color=palette.error)
            }
        },dismissButton={TextButton({dialog=""},enabled=!busy){Text("Cancel")}},confirmButton={
            Button(enabled=!busy,onClick={
                val name=input.trim()
                when {
                    nameMode&&name.length !in 1..24->error="Enter a name (1–24 characters)."
                    nameMode&&cats.any{it.name.equals(name,true)}->error="This category already exists."
                    !nameMode&&amount(input)==null->error="Enter a valid amount."
                    else->{busy=true;scope.launch {
                        try{
                            if(nameMode){
                                if(!db.addToMonth(date.monthStart,name)){
                                    error="This category already exists this month."
                                    busy=false
                                    return@launch
                                }
                            }else db.adjust(amount(input)!!)
                            dialog=""
                        }catch(e:android.database.sqlite.SQLiteException){error="Could not save.";busy=false}
                    }}
                }
            }){Text(if(nameMode)"Add category" else "Save")}
        })
    }
}

@Composable private fun DateControls(chosen:LocalDate,period:Boolean,year:Boolean,change:(LocalDate)->Unit){
    val context=LocalContext.current
    val unit=if(period&&year)"Year" else if(period)"Month" else "Day"
    val shift:(Long)->LocalDate={ n -> when(unit){
        "Year"->chosen.withDayOfYear(1).plusYears(n)
        "Month"->chosen.withDayOfMonth(1).plusMonths(n)
        else->chosen.plusDays(n)
    }}
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
        IconButton({change(shift(-1))}){Icon(Icons.Outlined.ChevronLeft,"Previous "+unit)}
        TextButton(onClick={
            val config=android.content.res.Configuration(context.resources.configuration)
            config.setLocale(Locale.US)
            val picker=android.app.DatePickerDialog(android.view.ContextThemeWrapper(context,android.R.style.Theme_Material_Light_Dialog_Alert).apply { applyOverrideConfiguration(config) },
                { _,y,m,d -> change(LocalDate.of(y,m+1,if(period)1 else d)) },
                chosen.year,chosen.monthValue-1,chosen.dayOfMonth)
            picker.datePicker.maxDate=System.currentTimeMillis()
            picker.show()
        }){ Text(if(!period)chosen.format(DateTimeFormatter.ofPattern("d MMM yyyy",Locale.US)) else if(year)chosen.year.toString() else chosen.label) }
        IconButton({change(shift(1))},enabled=shift(1)<=LocalDate.now()){Icon(Icons.Outlined.ChevronRight,"Next "+unit)}
    }
}

@Composable private fun FocusedInput(
    initial:String, label:String, textMode:Boolean=false, onValue:(String)->Unit
){
    val requester=remember { FocusRequester() }
    val keyboard=LocalSoftwareKeyboardController.current
    var field by remember { mutableStateOf(TextFieldValue(initial,TextRange(0,initial.length))) }
    OutlinedTextField(field,{ next ->
        if(next.text.length<=24){field=next;onValue(next.text)}
    },modifier=Modifier.fillMaxWidth().focusRequester(requester),singleLine=true,
        label={Text(label)},keyboardOptions=KeyboardOptions(
            keyboardType=if(textMode)KeyboardType.Text else KeyboardType.Decimal))
    LaunchedEffect(requester){
        withFrameNanos { }
        requester.requestFocus()
        withFrameNanos { }
        keyboard?.show()
    }
}


private fun percent(value:Long,total:Long):String {
    val p=value*100.0/total.coerceAtLeast(1)
    return if(p>0 && p<1)"<1%" else p.roundToInt().toString()+"%"
}
private fun Category.paletteIndex()=id.removePrefix("default-").toIntOrNull()?:Math.floorMod(id.hashCode(),colors.size)
private fun Category.tint()=colors[paletteIndex()%colors.size]

@Composable private fun YearGraph(summary:Summary,accent:Color,onMonth:(LocalDate)->Unit){
    val bars=summary.bars(null)
    val median=medianCents(bars)
    val ink=MaterialTheme.colorScheme.onSurface
    val line=if(ink.luminance()>.5f) TrackerColors.medianDark else TrackerColors.medianLight
    val haptic=androidx.compose.ui.platform.LocalHapticFeedback.current
    val currency=LocalCurrency.current
    val money=currency::money
    val year=summary.month.year
    var highlighted by remember(year){mutableStateOf<Int?>(null)}
    val selectedMonth=highlighted
    fun showAmount(index:Int){ highlighted=if(highlighted==index)null else index }
    val ceiling=maxOf(100L,bars.max()).toDouble()
    val unit=10.0.pow(floor(log10(ceiling/4)))
    val step=listOf(1.0,1.5,2.0,2.5,3.0,4.0,5.0,6.0,8.0,10.0).first { it*unit*4>=ceiling }*unit
    Column(Modifier.padding(horizontal=Spacing.xs)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(currency.symbol,Modifier.weight(1f))
            if(selectedMonth!=null){
                Text(monthAt(year,selectedMonth).label,Modifier.padding(horizontal=Spacing.sm),style=TrackerType.secondary)
                Text(money(bars[selectedMonth]),Modifier.semantics { liveRegion=LiveRegionMode.Polite },fontWeight=FontWeight.Bold)
            }else if(median!=null){
                Canvas(Modifier.size(TrackerSize.legendWidth,TrackerSize.stroke)){
                    drawLine(line,Offset.Zero,Offset(size.width,0f),TrackerSize.stroke.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(10f,6f)))
                }
                Text("Monthly median",Modifier.padding(horizontal=Spacing.sm),style=TrackerType.secondary)
                Text(money(median),fontWeight=FontWeight.Bold)
            }else Text("No expenses this year")
        }
        Box(Modifier.fillMaxWidth().height(TrackerSize.yearHeight).padding(top=Spacing.lg,start=TrackerSize.axisWidth)){
            Canvas(Modifier.fillMaxSize().padding(bottom=Spacing.xl)){
                val paint=android.graphics.Paint(1).apply {
                    textSize=TrackerType.axis.toPx();color=ink.toArgb();textAlign=android.graphics.Paint.Align.RIGHT
                }
                for(j in 0..4){
                    val y=size.height*(1-j/4f)
                    drawLine(ink.copy(alpha=.12f),Offset(0f,y),Offset(size.width,y))
                    val v=j*step/100
                    val label=when{
                        v>=1e6->"${v/1e6}M"
                        v>=1e3->"${v/1e3}K"
                        else->v.toString()
                    }.replace(Regex("[.]0(?=[KM]?$)"),"")
                    drawContext.canvas.nativeCanvas.drawText(label,-Spacing.sm.toPx(),y+Spacing.xs.toPx(),paint)
                }
                val w=size.width/12
                paint.textAlign=android.graphics.Paint.Align.CENTER
                bars.forEachIndexed { i,v ->
                    val h=(size.height*v/(4*step)).toFloat()
                    val active=selectedMonth==i
                    if(active)drawRoundRect(accent.copy(alpha=.14f),Offset(i*w,0f),Size(w,size.height+Spacing.xl.toPx()),CornerRadius(TrackerSize.barCorner.toPx()))
                    val color=if(selectedMonth==null||active)accent else accent.copy(alpha=.42f)
                    if(v>0)drawRoundRect(color,Offset((i+.11f)*w,size.height-h),Size(.78f*w,h),CornerRadius(TrackerSize.barCorner.toPx()))
                    drawContext.canvas.nativeCanvas.drawText("JFMAMJJASOND"[i].toString(),(i+.5f)*w,size.height+Spacing.lg.toPx(),paint)
                }
                if(median!=null){
                    val y=size.height-(size.height*median/(4*step)).toFloat()
                    drawLine(line,Offset(0f,y),Offset(size.width,y),TrackerSize.stroke.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(14f,8f)))
                }
            }
            Row(Modifier.fillMaxSize()){
                bars.forEachIndexed { i,value ->
                    val month=monthAt(year,i)
                    val enabled=month<=LocalDate.now()
                    Box(Modifier.weight(1f).fillMaxHeight().semantics {
                        contentDescription=month.label+", "+money(value)
                        if(enabled){
                            selected=selectedMonth==i
                            onClick(if(selectedMonth==i)"Show monthly median" else "Show spending"){showAmount(i);true}
                            onLongClick("Open month"){onMonth(month);true}
                        }
                    }.pointerInput(month,enabled){
                        if(enabled)detectTapGestures(onTap={showAmount(i)},onLongPress={
                            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            onMonth(month)
                        })
                    })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun CategoryHistory(category:Category,summary:Summary,close:()->Unit){
    val money=LocalCurrency.current::money
    val groups=remember(summary,category.id){summary.historyByDay(category.id).entries.toList()}
    val dayFormat=remember { DateTimeFormatter.ofPattern("EEE, MMM d",Locale.US) }
    val palette=MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest=close,sheetState=rememberBottomSheetState(SheetValue.Hidden,setOf(SheetValue.Hidden,SheetValue.Expanded)),
        containerColor=palette.surface){
        Column(Modifier.fillMaxWidth().padding(horizontal=Spacing.screen).padding(bottom=Spacing.lg)){
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(Spacing.sm)){
                Box(Modifier.size(Spacing.lg).background(category.tint(),CircleShape))
                Text(category.name,Modifier.weight(1f),style=TrackerType.title)
                IconButton(onClick=close){Icon(Icons.Outlined.Close,"Close")}
            }
            Row(Modifier.fillMaxWidth().padding(vertical=Spacing.md),verticalAlignment=Alignment.CenterVertically){
                Text(summary.month.label,Modifier.weight(1f))
                Text(money(summary.totals[category.id]?:0L),style=TrackerType.amount)
            }
            HorizontalDivider()
            LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false)){
                if(groups.isEmpty())item{Text("No expenses this month",Modifier.padding(vertical=Spacing.xl))}
                items(groups,key={it.key}){ (day,entries) ->
                    Column(Modifier.fillMaxWidth().padding(vertical=Spacing.md)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text(LocalDate.ofEpochDay(day).format(dayFormat),Modifier.weight(1f))
                            Text(money(entries.sumOf { -it.cents }),fontWeight=FontWeight.Bold)
                        }
                        if(entries.size>1)Text(entries.joinToString(" + "){money(-it.cents)},
                            Modifier.padding(top=Spacing.xs),style=TrackerType.secondary,color=palette.onSurfaceVariant)
                    }
                    HorizontalDivider(color=palette.surfaceContainer)
                }
            }
        }
    }
}

@Composable private fun Pie(cats:List<Category>,summary:Summary,selected:String?,pick:(String)->Unit,showHistory:(String)->Unit){
    val total=summary.spent
    val emphasis = cats.associate { c ->
        c.id to key(c.id) {
            animateFloatAsState(if(selected==null)0f else if(selected==c.id)1f else -1f,
                tween(TrackerMotion.selection),label="Slice emphasis")
        }
    }
    Box(Modifier.size(TrackerSize.pie),contentAlignment=Alignment.Center){
        if(total==0L)Text("No expenses") else Canvas(Modifier.fillMaxSize().padding(Spacing.md).pointerInput(cats,summary,selected){
            fun hit(p:Offset,action:(String)->Unit){
                val x=p.x-size.width/2f
                val y=p.y-size.height/2f
                if(hypot(x,y)<=size.width/2f+Spacing.md.toPx()){
                    val angle=(Math.toDegrees(atan2(y.toDouble(),x.toDouble()))+450)%360
                    var limit=0.0
                    for(c in cats){
                        limit+=360.0*(summary.totals[c.id]?:0L)/total
                        if(angle<limit){ action(c.id);break }
                    }
                }
            }
            detectTapGestures(onTap={hit(it,pick)},onLongPress={hit(it,showHistory)})
        }){
            val paint=android.graphics.Paint(1).apply{
                textSize=TrackerType.caption.fontSize.toPx();isFakeBoldText=true;textAlign=android.graphics.Paint.Align.CENTER
            }
            var start=-90f
            val labels=mutableListOf<Pair<Offset,String>>()
            cats.forEach { c ->
                val v=summary.totals[c.id]?:0L
                val arc=360f*v/total
                val angle=Math.toRadians((start+arc/2).toDouble())
                val direction=Offset(cos(angle).toFloat(),sin(angle).toFloat())
                val power=emphasis.getValue(c.id).value
                val shift=if(v<total)direction*(TrackerSize.pieLift.toPx()*power.coerceAtLeast(0f)) else Offset.Zero
                if(arc>0)drawArc(c.tint(),start,arc,true,topLeft=shift,size=size,alpha=1f+.62f*power.coerceAtMost(0f))
                if(arc>=10){
                    val pos=center+shift+direction*(if(v==total)0f else size.width*.36f)
                    if(labels.none{abs(it.first.x-pos.x)<paint.measureText("100%")&&abs(it.first.y-pos.y)<paint.textSize*1.25f})
                        labels.add(pos to percent(v,total))
                }
                start+=arc
            }
            labels.forEach { (point,label)->drawContext.canvas.nativeCanvas.drawText(label,point.x,point.y+Spacing.xs.toPx(),paint) }
        }
    }
}

@Composable private fun Days(summary:Summary,tint:Color,change:(LocalDate)->Unit){
    val date=summary.month
    val bars=summary.bars(null)
    val peak=bars.max().coerceAtLeast(1)
    val ink=MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().height(TrackerSize.daysHeight).padding(top=Spacing.sm).pointerInput(date.withDayOfMonth(1)){
        detectTapGestures(onPress={ p->
            fun select(x:Float){
                val day=date.withDayOfMonth((x/size.width*bars.size).toInt().coerceIn(bars.indices)+1)
                if(day<=LocalDate.now())change(day)
            }
            select(p.x)
        })
    }.pointerInput(date.withDayOfMonth(1)){
        detectHorizontalDragGestures { event,_ ->
            val d=date.withDayOfMonth((event.position.x/size.width*bars.size).toInt().coerceIn(bars.indices)+1)
            if(d<=LocalDate.now())change(d)
        }
    }){
        val w=size.width/bars.size
        val bottom=size.height-Spacing.xl.toPx()
        val paint=android.graphics.Paint(1).apply {textSize=TrackerType.axis.toPx();textAlign=android.graphics.Paint.Align.CENTER}
        for(j in 0..3)drawLine(ink.copy(alpha=.09f),Offset(0f,bottom*j/3),Offset(size.width,bottom*j/3))
        bars.forEachIndexed { i,v ->
            val d=i+1
            val active=d==date.dayOfMonth
            val h=max(TrackerSize.stroke.toPx(),bottom*v/peak)
            val x=(i+.5f)*w
            if(active)drawRect(tint.copy(alpha=.14f),Offset(i*w,0f),Size(w,bottom))
            drawRoundRect(if(active)tint else tint.copy(alpha=.46f),Offset(x-w*.35f,bottom-h),Size(w*.70f,h),CornerRadius(TrackerSize.barCorner.toPx()))
            if(active||(abs(d-date.dayOfMonth)>=3&&(d==1||d==bars.size||d%5==0&&bars.size-d>=3))){
                val y=bottom+Spacing.md.toPx()
                if(active)drawCircle(tint,TrackerSize.dayRadius.toPx(),Offset(x,y))
                paint.color=(if(active)if(tint.luminance()>.45f)Color.Black else Color.White else ink).toArgb()
                drawContext.canvas.nativeCanvas.drawText(d.toString(),x,y+Spacing.xs.toPx(),paint)
            }
        }
    }
}

@Composable private fun Detail(category:Category?,entries:List<Entry>,db:Ledger,
    date:LocalDate,close:()->Unit){
    val currency=LocalCurrency.current
    val money=currency::money
    val income=category==null
    val summary=remember(entries,date){ Summary(entries,date,false) }
    val rows=if(income)summary.deposits else summary.daily.filter{it.category==category.id}
    val scope=rememberCoroutineScope()
    var deleting by remember(date) {mutableStateOf(false)}
    var editing by remember(date){mutableStateOf<Entry?>(null)}
    var input by remember(date){mutableStateOf("")}
    var replace by remember(date){mutableStateOf(false)}
    var keyboard by remember {mutableStateOf(true)}
    var busy by remember {mutableStateOf(false)}
    val snackbar=remember {SnackbarHostState()}
    val listState=rememberLazyListState()
    fun reset(){editing=null;input="";replace=false}
    fun message(text:String){scope.launch { snackbar.showSnackbar(text) }}
    BackHandler { when { editing!=null->reset();keyboard->keyboard=false;else->close() } }
    val label=if(income)"income" else "expense"
    fun save(){
        val value=amount(input)?:return
        if(value<=0||busy)return
        val row=editing
        busy=true
        scope.launch {
            try{
                if(row==null){
                    if(!db.record(Entry(day=date.toEpochDay(),cents=if(income)value else -value,
                        kind=label,category=category?.id))){message("This category is no longer available.");return@launch}
                    listState.scrollToItem(0)
                }else if(!db.edit(row,value,LocalDate.ofEpochDay(row.day))){
                    message("Entry has changed. Try again.")
                }
                reset()
            }catch(e:android.database.sqlite.SQLiteException){message("Unable to save.")}
            finally { busy=false }
        }
    }
    val palette=MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(if(income)"Income" else "Expenses",Modifier.weight(1f),fontWeight=FontWeight.Bold)
            Text(rows.size.toString()+if(rows.size==1)" entry" else " entries",style=TrackerType.secondary)
            if(!income)IconButton({deleting=true},enabled=!busy){Icon(Icons.Outlined.Delete,"Delete category")}
        }
        Box(Modifier.weight(1f)){
            LazyColumn(Modifier.fillMaxSize(),state=listState){
                if(rows.isEmpty())item{Text(if(income)"No income this month" else "No expenses on this day",Modifier.padding(Spacing.md))}
                itemsIndexed(rows,key={_,row->row.id}) { i,row ->
                    var dx by remember {mutableFloatStateOf(0f)}
                    Box(Modifier.fillMaxWidth().clip(TrackerShapes.row).background(TrackerColors.delete)){
                        Icon(Icons.Outlined.Delete,"Delete",Modifier.align(Alignment.CenterEnd).padding(end=Spacing.lg),tint=Color.White)
                        Row(Modifier.fillMaxWidth().offset { IntOffset(dx.roundToInt(),0) }
                            .background(if(editing?.id==row.id)palette.secondaryContainer else palette.surface)
                            .pointerInput(row,busy){
                                if(!busy)detectHorizontalDragGestures(
                                    onDragCancel={dx=0f},
                                    onDragEnd={
                                        val erase=dx < -size.width*.26f
                                        dx=0f
                                        if(erase)scope.launch {
                                            try {
                                                if(db.erase(row.id)==1){
                                                    if(editing?.id==row.id)reset()
                                                    snackbar.currentSnackbarData?.dismiss()
                                                    if(snackbar.showSnackbar("Entry deleted","Undo",duration=SnackbarDuration.Short)==SnackbarResult.ActionPerformed)
                                                        db.record(row)
                                                }
                                            }catch(e:android.database.sqlite.SQLiteException){message("Unable to update.")}
                                        }
                                    }){event,delta->event.consume();dx=(dx+delta).coerceIn(-size.width.toFloat(),0f)}
                            }.clickable(enabled=!busy){
                                editing=row;input=abs(row.cents).toBigDecimal().movePointLeft(2).toPlainString()
                                replace=true;keyboard=true
                            }.padding(horizontal=Spacing.sm).heightIn(min=TrackerSize.row),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(Spacing.rowGap)){
                            Text(if(income) LocalDate.ofEpochDay(row.day).format(DateTimeFormatter.ofPattern("MMM d",Locale.US)) else "Expense "+(rows.size-i),Modifier.weight(1f))
                            Text(money(abs(row.cents)),fontWeight=FontWeight.Medium)
                            Icon(Icons.Outlined.Edit,"Edit "+label,Modifier.size(TrackerSize.hintIcon))
                        }
                    }
                    HorizontalDivider()
                }
            }
            SnackbarHost(snackbar,Modifier.align(Alignment.BottomCenter))
        }
        Row(Modifier.heightIn(min=TrackerSize.touch),verticalAlignment=Alignment.CenterVertically){
            Text((if(editing==null)"Add " else "Edit ")+label,Modifier.weight(1f))
            if(editing!=null)TextButton({reset()}){Text("Cancel")}
            else Text(date.format(DateTimeFormatter.ofPattern("MMM d",Locale.US)),style=TrackerType.secondary)
        }
        Row(Modifier.fillMaxWidth().border(TrackerSize.stroke,palette.primary,shape).clickable{keyboard=true}.heightIn(min=TrackerSize.row).padding(horizontal=Spacing.md),verticalAlignment=Alignment.CenterVertically){
            Text(currency.symbol+"  "+input.ifEmpty{"0.00"},Modifier.weight(1f),style=TrackerType.field,
                color=if(input.isEmpty())palette.outline else palette.onSurface)
            IconButton({input="";replace=false}){Icon(Icons.Outlined.Clear,"Clear amount")}
        }
        if(keyboard)Row(Modifier.padding(vertical=Spacing.sm),horizontalArrangement=Arrangement.spacedBy(Spacing.keyGap)){
            val h=TrackerSize.touch
            Column(Modifier.weight(3f),verticalArrangement=Arrangement.spacedBy(Spacing.keyGap)){
                listOf("1","2","3","4","5","6","7","8","9",".","0","00").chunked(3).forEach { keys ->
                    Row(horizontalArrangement=Arrangement.spacedBy(Spacing.keyGap)){
                        keys.forEach { k ->
                            Box(Modifier.weight(1f).height(h).clip(TrackerShapes.key).background(palette.surfaceContainer).clickable(enabled=!busy){
                                val s=(if(replace)"" else input)+k
                                val normalized=if(s.startsWith("."))"0"+s else s.replace(Regex("^0+(?=[0-9])"),"")
                                if(normalized.matches(Regex("[0-9]{1,10}([.][0-9]{0,2})?")))input=normalized
                                replace=false
                            },contentAlignment=Alignment.Center){Text(k,style=TrackerType.number)}
                        }
                    }
                }
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(Spacing.keyGap)){
                IconButton({input=input.dropLast(1);replace=false},Modifier.fillMaxWidth().height(h)){Icon(Icons.AutoMirrored.Outlined.Backspace,"Backspace")}
                IconButton({keyboard=false},Modifier.fillMaxWidth().height(h)){Icon(Icons.Outlined.KeyboardHide,"Hide keyboard")}
                Button({save()},Modifier.fillMaxWidth().height(h*2+Spacing.keyGap),enabled=!busy&&(amount(input)?:0)>0,
                    shape=TrackerShapes.badge,contentPadding=PaddingValues(0.dp)){
                    Column(horizontalAlignment=Alignment.CenterHorizontally){Icon(Icons.Outlined.Check,null);Text("Save")}
                }
            }
        }
    }
    if(deleting&&category!=null){
        val affected=summary.history(category.id)
        val count=affected.size
        val total=affected.sumOf { -it.cents }
        var failed by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest={if(!busy)deleting=false},
            title={Text("Delete for "+date.label+"?")},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(Spacing.sm)){
                    Text(category.name,fontWeight=FontWeight.Bold)
                    Text(if(count==0)"No expenses this month." else
                        count.toString()+(if(count==1)" expense" else " expenses")+" · "+money(total))
                    Text("This removes the category and all its expenses for this month only. Other existing months stay unchanged.")
                    if(count>0)Text("Balance will increase by "+money(total)+". This cannot be undone.")
                    if(failed)Text("Could not delete. Review the entries and try again.",color=palette.error)
                }
            },
            dismissButton={TextButton({deleting=false},enabled=!busy){Text("Cancel")}},
            confirmButton={
                TextButton(enabled=!busy,onClick={
                    busy=true
                    scope.launch {
                        try{
                            if(db.removeMonth(date.monthStart,category.id,affected))close()
                            else failed=true
                        }catch(e:android.database.sqlite.SQLiteException){failed=true}
                        finally{busy=false}
                    }
                }){Text("Delete for month",color=palette.error)}
            }
        )
    }
}

