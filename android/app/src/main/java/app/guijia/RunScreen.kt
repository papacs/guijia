package app.guijia

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*

private data class LogView(
    val checks:Checkup, val lastAuto:Long?, val rows:List<RunGroup>, val readError:Boolean
)

@Composable
internal fun RunScreen(active:Boolean,back:()->Unit) {
    val c=LocalContext.current
    val scope=rememberCoroutineScope()
    val colors=MaterialTheme.colorScheme
    val date=remember { SimpleDateFormat("MM/dd HH:mm:ss",Locale.CHINA) }
    val card=Modifier.fillMaxWidth().background(Color.White,RoundedCornerShape(18.dp)).padding(16.dp)
    var page by remember { mutableStateOf<LogView?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var filter by remember { mutableIntStateOf(0) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Outcome?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    BackHandler { back() }
    DisposableEffect(c) {
        val life=(c as? ComponentActivity)?.lifecycle
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_RESUME) revision++ }
        life?.addObserver(observer)
        onDispose { life?.removeObserver(observer) }
    }
    LaunchedEffect(revision,active,filter) {
        page=withContext(Dispatchers.IO) {
            val checks=runCatching { checkup(c) }.getOrElse { Checkup("系统状态暂不可读",emptyList()) }
            val result=runCatching { Diagnostics.store(c).read(System.currentTimeMillis()) }
            val rows=result.getOrDefault(emptyList()).map {
                if (it.result==Outcome.START && it.at!=Engine.activeSince) it.copy(result=Outcome.UNFINISHED) else it
            }
            val visible=when(filter) {
                1 -> rows.filter { it.kind==Trigger.AUTO || it.kind==Trigger.SYSTEM }
                2 -> rows.filter { it.result.attention || it.detail?.attention==true }
                else -> rows
            }
            LogView(checks,rows.firstOrNull { it.kind==Trigger.AUTO }?.at,groupRuns(visible),result.isFailure)
        }
    }
    LazyColumn(
        Modifier.fillMaxSize().background(colors.background).safeDrawingPadding(),
        contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick=back) { Text("‹ 返回") }
                Text("运行记录与排查",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=19.sp)
                TextButton(onClick={ revision++ }) { Text("刷新") }
            }
        }
        val view=page
        if(view==null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if(view!=null) {
            item {
                Column(card,verticalArrangement=Arrangement.spacedBy(7.dp)) {
                    Text("当前调度状态",color=colors.primary,fontSize=13.sp)
                    Text(view.checks.title,fontWeight=FontWeight.Bold,fontSize=18.sp)
                    Text(view.lastAuto?.let { "最近自动任务  "+date.format(Date(it)) } ?: "暂无自动任务记录",
                        fontSize=13.sp,color=colors.onSurfaceVariant)
                    for(tip in view.checks.tips) Text(tip,fontSize=14.sp,lineHeight=21.sp)
                    if(view.checks.repair) Button(onClick={
                        val ok=runCatching { schedule(c) }.getOrDefault(false)
                        if(!ok) Diagnostics.note(c,Trigger.SYSTEM,Outcome.REJECTED)
                        error=if(ok) "" else "系统未允许登记，请检查应用后台权限。"
                        revision++
                    },enabled=!active) { Text("恢复自动调度") }
                    Text("这里只显示当前条件。系统没有唤起归家时，不会产生历史记录。长期没有自动任务，可检查后台运行与启动管理。",
                        color=colors.onSurfaceVariant,fontSize=12.sp,lineHeight=18.sp)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        FilledTonalButton(onClick={
                            testing=true
                            testResult=null
                            scope.launch {
                                try {
                                    testResult=withContext(Dispatchers.IO) {
                                        val outcome=try {
                                            val peer=c.store.peer()
                                            if(peer==null) Outcome.UNPAIRED else {
                                                Link(wifi(c),peer).use { it.connect() }
                                                Outcome.CONNECTED
                                            }
                                        } catch(e:Exception) { failure(e,Stage.CONNECT) }
                                        runCatching { Diagnostics.store(c).record(RunRow(System.currentTimeMillis(),Trigger.TEST,outcome)) }
                                        outcome
                                    }
                                    revision++
                                } finally { testing=false }
                            }
                        },enabled=!testing&&!active) { Text(if(testing) "检测中…" else "检测电脑连接") }
                        TextButton(onClick={
                            runCatching { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+c.packageName))) }
                                .onFailure { error="请在手机设置中打开归家应用详情。" }
                        }) { Text("系统设置") }
                    }
                    testResult?.let { Text(it.label,color=colors.primary,fontSize=14.sp) }
                    if (error.isNotEmpty()) Text(error,color=colors.error)
                }
            }
            item {
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp), verticalAlignment=Alignment.CenterVertically) {
                    listOf("全部","自动","异常").forEachIndexed { i,title ->
                        FilterChip(filter==i,{filter=i},label={Text(title)})
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick={confirm=true},enabled=!active&&!testing) { Text("清空") }
                }
                Text("近 62 天 · 仅保存在本机 · 相同空闲结果合并显示",fontSize=12.sp,color=colors.onSurfaceVariant)
            }
            if(view.rows.isEmpty()) item {
                Text(if(view.readError) "读取日志失败，请检查可用空间。" else "暂无符合条件的记录",card)
            }
            items(view.rows) { group ->
                val row=group.row
                Column(card,verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Text(row.kind.label+"  ·  "+date.format(Date(row.at))+
                        if(group.times>1) "  ·  共 "+group.times+" 次" else "",
                        color=colors.onSurfaceVariant,fontSize=13.sp)
                    Text(if(row.result==Outcome.START) "正在执行" else row.result.label,
                        color=if(row.result.attention) Color(0xff924b15) else colors.primary,fontWeight=FontWeight.SemiBold)
                    row.detail?.let { Text(it.label,fontSize=13.sp,color=Color(0xff924b15)) }
                    if(group.times>1) Text("首次 "+date.format(Date(group.first)),fontSize=12.sp)
                    if(row.checked>0 || row.skipped>0)
                        Text("核验 "+row.checked+" 项 · 移除 "+row.moved+" 项（"+row.freed.human()+"） · 跳过 "+row.skipped+" 处",fontSize=13.sp)
                    if(row.days>=0 && group.times==1)
                        Text("保留 "+row.days+" 天 · 耗时 "+(if(row.seconds==0L) "不足 1 秒" else row.seconds.toString()+" 秒"),
                            fontSize=12.sp,color=colors.onSurfaceVariant)
                }
            }
        }
    }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("清空本机运行日志？")},
        text={Text("相册、配对、归档记录和电脑文件都会保留。")},
        confirmButton={TextButton(onClick={
            confirm=false
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { Diagnostics.store(c).clear() } }.onFailure { error="清空失败，请重试。" }
                revision++
            }
        },enabled=!active&&!testing){ Text("清空日志") }},
        dismissButton={TextButton(onClick={confirm=false}){Text("取消")}})
}
