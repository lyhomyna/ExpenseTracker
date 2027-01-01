package dev.local.expenses

import android.os.Build
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.content.Context
import android.net.nsd.*
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.*
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.LocalDate
import java.util.Base64
import javax.net.ssl.*

data class Destination(val address:String,val port:Int,val pin:String,val token:String,val importing:Boolean)

fun destination(code:String):Destination {
    val fields=code.split('|')
    require(fields.size==5 && fields[0] in setOf("tracker1","trackerI"))
    val ip=fields[1]
    require(ip.split('.').let { it.size==4 && it.all { part ->
        part.toIntOrNull()?.let { it in 0..255 && it.toString()==part }==true
    } })
    require(InetAddress.getByName(ip).isSiteLocalAddress)
    val port=fields[2].toInt()
    require(port in 1024..65535 && fields.drop(3).all { it.matches(Regex("[A-Za-z0-9_-]{43}")) })
    return Destination(ip,port,fields[3],fields[4],fields[0]=="trackerI")
}

data class Snapshot(val categories:List<Category>,val months:List<MonthLink>,val entries:List<Entry>) {
    fun json(currency:LedgerCurrency):ByteArray {
        val links=months.groupBy { it.start }
        return JSONObject().apply {
            put("version",2)
            put("currency",currency.name)
            put("categories",JSONArray(categories.map { JSONObject().put("id",it.id).put("name",it.name) }))
            put("baseline",JSONArray(links[BASELINE].orEmpty().mapNotNull { it.category }))
            put("months",JSONArray(links.filterKeys { it!=BASELINE }.map { (start,rows) ->
                JSONObject().put("date",LocalDate.ofEpochDay(start).toString().take(7))
                    .put("categories",JSONArray(rows.mapNotNull { it.category }))
            }))
            put("entries",JSONArray(entries.map {
                JSONObject().put("id",it.id).put("date",LocalDate.ofEpochDay(it.day).toString())
                    .put("cents",it.cents).put("kind",it.kind).put("category",it.category?:JSONObject.NULL)
            }))
        }.toString().toByteArray()
    }
}

private suspend fun transfer(db:Ledger,to:Destination,currency:LedgerCurrency):ImportPreview?=withContext(Dispatchers.IO) {
    // The QR identifies this one ephemeral certificate, independent of public CAs.
    val trust=object:X509TrustManager {
        override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain:Array<X509Certificate>,authType:String):Unit =
            throw CertificateException()
        override fun checkServerTrusted(chain:Array<X509Certificate>,authType:String) {
            val hash=MessageDigest.getInstance("SHA-256").digest(chain.first().encoded)
            if(!MessageDigest.isEqual(hash,Base64.getUrlDecoder().decode(to.pin))) throw CertificateException()
        }
    }
    val tls=SSLContext.getInstance("TLS").apply { init(null,arrayOf(trust),null) }
    val path=if(to.importing) "import" else "sync"
    val connection=URL("https://${to.address}:${to.port}/$path").openConnection(Proxy.NO_PROXY) as HttpsURLConnection
    try {
        connection.sslSocketFactory=tls.socketFactory
        connection.instanceFollowRedirects=false
        connection.connectTimeout=8000
        connection.readTimeout=30000
        connection.setRequestProperty("Authorization","Bearer ${to.token}")
        connection.useCaches=false
        if(to.importing) {
            connection.requestMethod="GET"
            connection.setRequestProperty("Accept-Encoding","identity")
            check(connection.responseCode==200)
            val size=connection.contentLength
            require(size in 1..(8*1024*1024))
            val data=ByteArray(size)
            java.io.DataInputStream(connection.inputStream).use { it.readFully(data) }
            return@withContext preview(db.snapshot(),parseImport(data,currency))
        }
        val bytes=db.snapshot().json(currency)
        connection.requestMethod="POST"
        connection.doOutput=true
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.setRequestProperty("Content-Type","application/json")
        connection.outputStream.use { it.write(bytes) }
        check(connection.responseCode==204)
        null
    } finally { connection.disconnect() }
}

@android.annotation.TargetApi(37)
private suspend fun transferWithPicker(context:Context,db:Ledger,pc:Destination,currency:LedgerCurrency):ImportPreview? {
    val manager=context.getSystemService(NsdManager::class.java)
    val selection=CompletableDeferred<Boolean>()
    val request=DiscoveryRequest.Builder("_tracker._tcp")
        .setFlags(DiscoveryRequest.FLAG_SHOW_PICKER)
        .setServiceNameFilter(android.os.PatternMatcher("Tracker-"+pc.port,android.os.PatternMatcher.PATTERN_LITERAL))
        .build()
    val callback=object:NsdManager.ServiceInfoCallback {
        override fun onServiceUpdated(info:NsdServiceInfo) {
            selection.complete(info.port==pc.port && info.hostAddresses.any { it.hostAddress==pc.address })
        }
        override fun onServiceInfoCallbackRegistrationFailed(errorCode:Int) { selection.complete(false) }
        override fun onServiceInfoCallbackUnregistered() { selection.complete(false) }
        override fun onServiceLost() { selection.complete(false) }
    }
    manager.registerServiceInfoCallback(request,context.mainExecutor,callback)
    try {
        check(withTimeoutOrNull(120_000) { selection.await() }==true)
        return transfer(db,pc,currency)
    } finally {
        runCatching { manager.unregisterServiceInfoCallback(callback) }
    }
}

@Composable
fun DataMenu(db:Ledger,dark:Boolean,theme:()->Unit,switch:(LedgerCurrency)->Unit) {
    val currency=LocalCurrency.current
    val money=currency::money
    var choosing by remember { mutableStateOf(false) }
    val context=LocalContext.current
    var target by remember { mutableStateOf<Destination?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    val scan=rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let {
            target=runCatching { destination(it) }.getOrNull()
            if(target==null) message="Invalid code. Scan the QR shown by tracker sync."
        }
    }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(granted) {
            scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setOrientationLocked(false) // Use the portrait orientation declared in the manifest.
                .setPrompt("Scan the QR shown by tracker sync").setBeepEnabled(false))
        } else message="Allow camera access in Settings to sync."
    }
    var menu by remember { mutableStateOf(false) }
    var erase by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.size(TrackerSize.touch).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .combinedClickable(
                    role=Role.Button,
                    onClickLabel="Show currency, theme and QR scanner",
                    onClick={menu=true},
                    onLongClickLabel="Confirm erasing all Tracker data",
                    onLongClick={menu=false;erase=true}
                ),
            contentAlignment=Alignment.Center
        ) {
            Icon(Icons.Outlined.MoreVert,"More options",Modifier.size(TrackerSize.icon))
        }
        if(menu) {
            val offset=with(LocalDensity.current) { IntOffset(Spacing.sm.roundToPx(),TrackerSize.touch.roundToPx()) }
            Popup(
                alignment=Alignment.TopEnd,
                offset=offset,
                properties=PopupProperties(focusable=true),
                onDismissRequest={menu=false}
            ) {
                Row(Modifier.padding(Spacing.sm),horizontalArrangement=Arrangement.spacedBy(Spacing.xs)) {
                    Box(Modifier.shadow(Spacing.xs,CircleShape)) {
                        IconButton(onClick={menu=false;choosing=true},modifier=Modifier.background(MaterialTheme.colorScheme.surfaceContainer,CircleShape)) {
                            Text(currency.name,style=TrackerType.secondary)
                        }
                    }
                    Box(Modifier.shadow(Spacing.xs,CircleShape)) {
                        Action(if(dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                            if(dark) "Light theme" else "Dark theme") { menu=false;theme() }
                    }
                    Box(Modifier.shadow(Spacing.xs,CircleShape)) {
                        Action(Icons.Outlined.QrCodeScanner,"Scan QR") {
                            menu=false
                            permissions.launch(android.Manifest.permission.CAMERA)
                        }
                    }
                }
            }
        }
    }
    if(choosing) AlertDialog(
        onDismissRequest={choosing=false},
        title={Text("Currency")},
        text={
            androidx.compose.foundation.layout.Column {
                Text("Each currency has its own balance, categories and history. Switching returns to Expenses. No amounts are converted.")
                for(option in LedgerCurrency.entries) {
                    TextButton(onClick={choosing=false;if(option!=currency)switch(option)}) {
                        RadioButton(selected=option==currency,onClick=null)
                        Text("  ${option.name}   ${option.symbol}")
                    }
                }
            }
        },
        confirmButton={TextButton(onClick={choosing=false}){Text("Cancel")}}
    )
    if(erase) AlertDialog(
        onDismissRequest={erase=false},
        title={Text("Erase all Tracker data?")},
        text={Text("This permanently deletes all UAH and EUR transactions, categories and settings on this phone. Tracker will close. Files on your computer are unaffected. This cannot be undone.")},
        dismissButton={TextButton(onClick={erase=false}){Text("Cancel")}},
        confirmButton={
            Button(colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error,
                contentColor=MaterialTheme.colorScheme.onError),onClick={
                erase=false
                val requested=runCatching {
                    context.getSystemService(android.app.ActivityManager::class.java).clearApplicationUserData()
                }.getOrDefault(false)
                if(!requested) android.widget.Toast.makeText(context,"Could not clear data. Use Android app settings.",android.widget.Toast.LENGTH_LONG).show()
            }) { Text("Erase all data") }
        }
    )
    var review by remember { mutableStateOf<ImportPreview?>(null) }
    var importing by remember { mutableStateOf(false) }
    val pc=target
    val plan=review
    fun dismiss(){ if(!busy){ target=null; message=null; review=null; importing=false } }
    if(pc!=null || message!=null || plan!=null) AlertDialog(
        onDismissRequest={ dismiss() },
        title={ Text(when {
            plan!=null -> "Review changes"
            pc?.importing==true || importing -> "Import from computer"
            else -> "Sync to computer"
        }) },
        text={
            if(plan!=null) {
                LazyColumn(Modifier.heightIn(max=380.dp)) {
                    item {
                        Text("${plan.file}\n${plan.removed} transactions will be removed and ${plan.inserted} added.\n\nNew balance  ${money(plan.balance)}\n")
                    }
                    items(plan.additions) { item -> Text("${java.time.YearMonth.from(item.month)} · Add ${item.name}") }
                    items(plan.changes) { change ->
                        val v=change.value
                        val label=v.name.ifEmpty { if(v.kind=="income") "Income" else "Adjustment" }
                        val split=if(v.parts.isEmpty()) "" else "\n"+v.parts.joinToString(" + ",limit=12){ money(-it) }
                        Text("${v.date} · $label\n${money(change.before)} → ${money(v.cents)}$split\n")
                    }
                }
            } else Text(message ?: if(pc?.importing==true)
                "Download ${currency.name} daily totals from ${pc.address} for review? Nothing will change until you confirm."
                else "Send your ${currency.name} transaction history and categories to ${pc?.address}? Only continue if you scanned your own computer.")
        },
        dismissButton={ if(pc!=null || plan!=null) TextButton(onClick={dismiss()}) { Text("Cancel") } },
        confirmButton={
            if(plan!=null) Button(onClick={
                review=null
                busy=true
                message="Importing…"
                scope.launch {
                    try {
                        db.applyImport(plan)
                        message="Imported ${plan.changes.size} daily totals and added ${plan.additions.size} monthly categories."
                    } catch(e:CancellationException) { throw e }
                    catch(e:Exception) { message="Import cancelled. No changes saved. Scan a new code to retry." }
                    finally { busy=false }
                }
            }) { Text("Apply changes") }
            else if(pc!=null) TextButton(onClick={
                target=null
                busy=true
                importing=pc.importing
                message=if(importing) "Downloading…" else "Sending…"
                scope.launch {
                    try {
                        val result=if(Build.VERSION.SDK_INT>=37) transferWithPicker(context,db,pc,currency)
                            else transfer(db,pc,currency)
                        when {
                            result==null -> message="Sync complete. Reports saved on your computer."
                            result.changes.isEmpty() && result.additions.isEmpty() -> message="No changes in ${result.file}."
                            else -> { review=result;message=null }
                        }
                    } catch(e:CancellationException) { throw e }
                    catch(e:CurrencyMismatch) { message="This file is in ${e.required.name}. Switch to ${e.required.name} and scan a new code. Nothing was changed." }
                    catch(e:Exception) { message=if(importing) "Could not load the file. Nothing was changed. Check Wi-Fi and scan a new code." else "Sync failed. Check the computer and Wi-Fi, then scan a new code." }
                    finally { busy=false }
                }
            }) { Text(if(pc.importing) "Review" else "Send") }
            else if(!busy) TextButton(onClick={dismiss()}) { Text("OK") }
        }
    )
}


