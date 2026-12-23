package app.guijia

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.*

private val pine = Color(0xff11665a)
private val ink = Color(0xff173d37)
private val muted = Color(0xff60776f)
private val paper = Color(0xfff5f7f3)
private val honey = Color(0xffffd9a0)
private val card = RoundedCornerShape(22.dp)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme =
                    lightColorScheme(
                        primary = pine,
                        background = paper,
                        onBackground = ink,
                        surface = Color.White,
                        onSurface = ink,
                        secondary = pine,
                        primaryContainer = Color(0xffd9eee3),
                    )
            ) {
                Home()
            }
        }
    }
}

@Composable
private fun Hills() {
    Canvas(Modifier.fillMaxWidth().height(104.dp)) {
        val w = size.width
        val h = size.height
        drawCircle(honey, h * .22f, Offset(.79f * w, .28f * h))
        drawPath(
            Path().apply {
                moveTo(0f, h)
                lineTo(0f, h * .52f)
                quadraticTo(w * .22f, h * .25f, w * .58f, h * .64f)
                lineTo(.74f * w, .34f * h)
                lineTo(w, .62f * h)
                lineTo(w, h)
                close()
            },
            Color(0xff418576),
        )
        drawPath(
            Path().apply {
                moveTo(.62f * w, h * .57f)
                lineTo(.70f * w, h * .34f)
                lineTo(.78f * w, h * .57f)
                lineTo(.78f * w, h * .83f)
                lineTo(.62f * w, h * .83f)
                close()
            },
            Color(0xfffff3d9),
        )
        drawRect(
            Color(0xffe8a955),
            Offset(.688f * w, h * .62f),
            androidx.compose.ui.geometry.Size(w * .026f, h * .18f),
        )
        drawPath(
            Path().apply {
                moveTo(0f, h * .65f)
                quadraticTo(w * .32f, h * .4f, w * .65f, h * .76f)
                quadraticTo(w * .83f, h * .90f, w, h * .55f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            },
            Color(0xff246459),
        )
    }
}

@Composable
private fun Line(
    name: String,
    desc: String = "",
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    end: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (onClick != null) Modifier.clickable(enabled = enabled) { onClick() }
                else Modifier
            )
            .padding(horizontal = 17.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                name,
                color = ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (desc.isNotEmpty())
                Text(
                    desc,
                    color = muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
        }
        end()
    }
}

@Composable
private fun Home() {
    val c = LocalContext.current
    val prefs = c.store
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val peer = remember(revision) { prefs.peer() }
    val trees = remember(revision) { prefs.trees() }
    val report by Engine.report.collectAsState()
    var pairing by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("相机") }
    val scope = rememberCoroutineScope()
    val busy = report.active || pairing
    var updates by remember { mutableStateOf(false) }
    val ready = peer != null && trees.isNotEmpty()
    val auto = prefs.getBoolean("auto", true)
    val move = prefs.getBoolean("move", false)
    val mode = prefs.getString("mode", "按时间")!!
    val days = prefs.getInt("days", 30)
    val time = prefs.getLong("time", 0)
    val copied = prefs.getLong("copied", 0)
    val freed = prefs.getLong("freed", 0)
    var free by remember { mutableStateOf("") }
    LaunchedEffect(report.active) {
        free = withContext(Dispatchers.IO) { Environment.getDataDirectory().usableSpace.human() }
    }
    fun say(text: String) {
        Toast.makeText(c, text, Toast.LENGTH_LONG).show()
    }
    fun update(edit: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(edit).apply()
        if (!runCatching { schedule(c) }.getOrDefault(false)) {
            Diagnostics.note(c,Trigger.SYSTEM,Outcome.REJECTED)
            prefs.edit().putBoolean("auto", false).apply()
            say("系统未允许后台任务，已切换到手动归档")
        }
    }
    fun replacePairing(fresh: Peer?) {
        Engine.stop()
        val previous = prefs.trees()
        update { changePairing(fresh?.encode()) }
        previous.forEach { raw ->
            runCatching {
                c.contentResolver.releasePersistableUriPermission(
                    Uri.parse(raw),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
    }
    val scan =
        rememberLauncherForActivityResult(ScanContract()) { r ->
            val contents = r.contents ?: return@rememberLauncherForActivityResult
            pairing = true
            scope.launch {
                try {
                    val fresh = withContext(Dispatchers.IO) { pair(c, contents) }
                    replacePairing(fresh)
                    say("已配对 " + fresh.name)
                } catch (e: Exception) {
                    say(Engine.describe(e))
                } finally {
                    pairing = false
                }
            }
        }
    val choose =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            if (albumFor(uri) == null) {
                say("请选择内部存储的 DCIM/Camera、Pictures、Movies 或下载子目录")
                return@rememberLauncherForActivityResult
            }
            if (uri.toString() in trees) {
                say("已添加该文件夹")
                return@rememberLauncherForActivityResult
            }
            try {
                val flags =
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                c.contentResolver.takePersistableUriPermission(uri, flags)
                update { putStringSet("trees", trees + uri.toString()).putBoolean("move", false) }
                say("已添加文件夹，当前保留手机原件")
            } catch (e: SecurityException) {
                say("请允许文件夹的读写权限")
            }
        }
    fun scanNow() {
        scan.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setBeepEnabled(false)
                .setPrompt("扫描归家电脑端的配对码")
                .setOrientationLocked(false)
        )
    }
    fun add() {
        val path =
            when (group) {
                "相机" -> "DCIM/Camera"
                "截屏" -> "Pictures/Screenshots"
                "微信图片" -> "Pictures/WeiXin"
                "视频" -> "Movies"
                "其他图片" -> "Pictures"
                else -> "Download"
            }
        choose.launch(
            DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:" + path,
            )
        )
    }
    fun manual(audit: Boolean = false) {
        runCatching {
                c.startForegroundService(Intent(c, ManualRun::class.java).putExtra("audit", audit))
            }
            .onFailure {
                Diagnostics.note(c,if(audit) Trigger.AUDIT else Trigger.MANUAL,Outcome.SERVICE)
                say("启动失败，请稍后再试")
            }
    }
    val notification =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { manual() }
    fun doAction() {
        when {
            report.active -> {
                Engine.stop()
                c.stopService(Intent(c, ManualRun::class.java))
            }
            peer == null -> scanNow()
            trees.isEmpty() -> {
                group = "相机"
                add()
            }
            Build.VERSION.SDK_INT >= 33 &&
                c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED &&
                !prefs.getBoolean("asked", false) -> {
                prefs.edit().putBoolean("asked", true).apply()
                notification.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> manual()
        }
    }
    if (dialog=="运行记录") {
        RunScreen(report.active) { dialog="" }
        return
    }
    Column(
        Modifier.fillMaxSize()
            .background(paper)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 19.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.home), null, Modifier.size(36.dp))
            Text(
                "归家",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = ink,
                modifier = Modifier.padding(start = 10.dp).weight(1f),
            )
            TextButton(onClick = { dialog = "给家人安装" }) { Text("给家人安装") }
            TextButton(onClick = { dialog = "使用说明" }) { Text("帮助") }
        }
        Box(Modifier.fillMaxWidth().clip(card).background(Color(0xff134e45))) {
            Box(Modifier.align(Alignment.BottomCenter)) { Hills() }
            Column(Modifier.padding(21.dp).padding(bottom = 53.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(8.dp)
                            .background(
                                if (ready && auto) Color(0xff8ae0b9) else honey,
                                CircleShape,
                            )
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            pairing -> "正在配对"
                            report.active -> "归档中"
                            peer == null -> "首次使用"
                            !ready -> "还差一步"
                            auto -> "自动归档已开启"
                            else -> "手动归档"
                        },
                        color = Color(0xffdfefe5),
                        fontSize = 13.sp,
                    )
                }
                Spacer(Modifier.height(9.dp))
                Text(
                    when {
                        peer == null -> "给照片安个家"
                        !ready -> "选择要归档的相册"
                        else -> if (move) "已移除 " + freed.human() else "已核验 " + copied + " 项"
                    },
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        report.active -> report.message
                        peer == null -> "连接家里的 Wi-Fi，扫描电脑端二维码。"
                        !ready -> "仅访问你授权的文件夹。"
                        else -> "手机剩余 " + free + "   ·   " + if (move) "校验后移除" else "保留原件"
                    },
                    color = Color(0xffd0e6de),
                    fontSize = 13.sp,
                )
                if (report.active) {
                    Spacer(Modifier.height(12.dp))
                    val value = report.progress
                    if (value == null) LinearProgressIndicator(color = honey)
                    else LinearProgressIndicator(progress = { value }, color = honey)
                }
                Spacer(Modifier.height(15.dp))
                Button(
                    onClick = { doAction() },
                    enabled = !pairing,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = honey,
                            contentColor = Color(0xff433615),
                        ),
                    shape = RoundedCornerShape(13.dp),
                ) {
                    Text(
                        when {
                            report.active -> "停止归档"
                            peer == null -> "扫码配对电脑"
                            trees.isEmpty() -> "选择相机相册"
                            else -> "立即归档"
                        },
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(Color.White, card)) {
            Line(
                peer?.name ?: "家庭电脑",
                if (peer == null) "电脑点「添加家人手机」，用这里的扫码功能配对"
                else "设备编号 " + peer.id.take(6) + " · " + peer.ip,
                !busy,
                { if (peer != null) dialog = "解除配对" else scanNow() },
            ) {
                Text(if (peer == null) "配对  ›" else "管理  ›", color = pine)
            }
            if (ready) {
                HorizontalDivider(color = paper)
                Line(
                    if (time == 0L) "等待首次归档" else prefs.getString("last", "")!!,
                    if (time > 0)
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(time)) + " · 上次任务"
                    else "仅在家庭电脑可用时传输",
                ) {
                    TextButton(onClick = { dialog = "复查到期文件？" }, enabled = !busy) { Text("复查") }
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(Color.White,card)) {
            Line("运行记录与排查","查看自动任务、连接异常和跳过原因", !pairing,{dialog="运行记录"}) {
                Text("查看  ›",color=pine)
            }
            HorizontalDivider(color=paper)
            Line("手机端更新","从已配对的电脑获取新版", !busy,{updates=true}) {
                Text(BuildConfig.VERSION_NAME.substringBefore("-")+"  ›",color=pine)
            }
        }
        if (peer != null) {
            if (trees.isEmpty()) {
                Column(Modifier.fillMaxWidth().background(Color.White, card)) {
                    Line("仅授权想归档的相册", "先选 DCIM/Camera。电脑上能访问归档目录的人可查看原件。默认保留手机原件。")
                    TextButton(onClick = { dialog = "添加文件夹" }, enabled = !busy) {
                        Text("选微信图片、截屏或其他文件夹")
                    }
                }
            }
            Text("归档偏好", color = ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Column(Modifier.fillMaxWidth().background(Color.White, card)) {
                Line("自动归档", "Wi-Fi 下定期检查，电量过低时暂停") {
                    Switch(auto, { update { putBoolean("auto", it) } }, enabled = !busy)
                }
                if (auto)
                    Line("仅充电时自动运行","只限制后台任务，手动归档不受影响") {
                        Switch(
                            prefs.getBoolean("power", false),
                            { update { putBoolean("power", it) } },
                            enabled = !busy,
                        )
                    }
                Line(
                    "归档规则",
                    when (mode) {
                        "智能" -> "空间低于 20% 时改为保留 7 天"
                        "低空间" -> "仅剩余空间低于 20% 时归档"
                        else -> "按修改日期保留最近的文件"
                    },
                    !busy,
                    { dialog = "归档规则" },
                ) {
                    Text(mode + "  ›", color = pine)
                }
                if (mode != "低空间")
                    Line("手机保留时长", "今天的文件始终保留", !busy, { dialog = "保留时长" }) {
                        Text(days.toString() + " 天  ›", color = pine)
                    }
                Line("校验后自动移除", if (move) "开启中 · 可能无法从回收站恢复" else "关闭时只归档，不删除") {
                    Switch(
                        move,
                        {
                            if (it) dialog = "自动移除手机原件？"
                            else prefs.edit().putBoolean("move", false).apply()
                        },
                        enabled = !busy && ready,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已选文件夹",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { dialog = "添加文件夹" }, enabled = !busy) { Text("＋ 添加") }
            }
            Column(Modifier.fillMaxWidth().background(Color.White, card)) {
                if (trees.isEmpty()) Line("尚未添加", "推荐先选 DCIM/Camera")
                trees.forEach { raw ->
                    Line(
                        label(raw),
                        "只处理本层照片和视频",
                        !busy,
                        {
                            selected = raw
                            dialog = "停止归档此文件夹？"
                        },
                    ) {
                        Text("移除", color = muted)
                    }
                }
            }
        }
        Text(
            "归家 "+BuildConfig.VERSION_NAME+"   ·   仅限局域网",
            color = muted,
            fontSize = 12.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
    }
    if (updates) Updates(peer,busy) { updates=false }
    if (dialog != "") {
        val list =
            when (dialog) {
                "添加文件夹" -> albums.keys.toList()
                "归档规则" -> listOf("按时间", "智能", "低空间")
                "保留时长" -> listOf("7", "15", "30", "90")
                else -> emptyList()
            }
        AlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text(dialog) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (list.isNotEmpty()) {
                        if (dialog == "添加文件夹") Text("选择后请在系统中授权目标文件夹。不会递归读取子文件夹。", color = muted)
                        for (value in list) TextButton(
                            onClick = {
                                when (dialog) {
                                    "添加文件夹" -> {
                                        group = value
                                        add()
                                    }
                                    "归档规则" ->
                                        update {
                                            putString("mode", value).putBoolean("move", false)
                                        }
                                    else ->
                                        update {
                                            putInt("days", value.toInt()).putBoolean("move", false)
                                        }
                                }
                                dialog = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(value + if (dialog == "保留时长") " 天" else "")
                        }
                    } else
                        Text(
                            when (dialog) {
                                "给家人安装" ->
                                    "只分享当前版本的安卓安装包，不含相册和配对信息。用附近分享或蓝牙传给家人。\n\n已安装的家人可点开新版安装包确认更新，不要先卸载。新手机安装后，请在电脑点「添加家人手机」单独扫码配对。"
                                "复查到期文件？" ->
                                    "逐个重新核对手机上仍有的到期文件，电脑缺失或损坏的会重新上传。此次不移除原件。会多用一些电量，建议充电时进行。"
                                "自动移除手机原件？" ->
                                    "归家会自动删除已选目录中到期且电脑校验通过的原件，可能绕过回收站，其他同步服务也可能同步删除。微信旧图按修改日期判断，收藏不会自动排除。请先试传并核对电脑文件，重要资料另存一份。"
                                "解除配对" -> "停止归档并清除本次相册授权和统计。重新配对需再选相册。电脑文件、手机原件和本机运行日志保留。请同时在电脑端解除旧配对。"
                                "停止归档此文件夹？" -> "删除该目录的授权，电脑和手机已有文件都会保留。"
                                else ->
                                    "电脑选择保存目录，允许专用网络上的归家连接，再点击添加手机扫码。两端连接同一局域网，电脑需保持唤醒。\n\n自动任务约每 15 分钟获得一次调度机会，可能被系统延迟。华为可在应用启动管理中允许归家后台运行。手动归档仍遵守日期和低空间策略。\n\n按本地修改时间判断，最近 7 天表示今天及此前 7 个自然日。首次建议先归档几份测试文件。电脑保存普通原件，请保护其系统账户。"
                            }
                        )
                }
            },
            confirmButton = {
                if (list.isEmpty())
                    TextButton(
                        onClick = {
                            when (dialog) {
                                "给家人安装" -> runCatching { shareInstaller(c) }
                                    .onFailure { say("此设备无法直接分享，请使用电脑上的 APK 文件") }
                                "复查到期文件？" -> manual(true)
                                "自动移除手机原件？" -> update { putBoolean("move", true) }
                                "解除配对" ->
                                    replacePairing(null)
                                "停止归档此文件夹？" -> {
                                    update {
                                        putStringSet("trees", trees - selected)
                                            .putBoolean("move", false)
                                    }
                                    runCatching {
                                        c.contentResolver.releasePersistableUriPermission(
                                            Uri.parse(selected),
                                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                        )
                                    }
                                }
                            }
                            dialog = ""
                        }
                    ) {
                        Text(when (dialog) {
                            "自动移除手机原件？" -> "确认开启"
                            "给家人安装" -> "分享安装包"
                            else -> "确定"
                        })
                    }
            },
            dismissButton = {
                if (dialog != "使用说明") TextButton(onClick = { dialog = "" }) { Text("取消") }
            },
        )
    }
}
