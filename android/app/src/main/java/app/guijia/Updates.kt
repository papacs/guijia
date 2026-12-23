package app.guijia

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.*

internal data class UpdateInfo(val code:Int,val version:String,val size:Long,val hash:String) {
    fun validate() {
        if(code<=0 || !version.matches(Regex("""[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}-preview""")) ||
            size !in 1..(80L shl 20) || !hash.matches(Regex("[0-9a-f]{64}")))
            throw Notice("电脑提供的版本信息无效")
    }
    val fileName get()="GuiJia-$version.apk"
}

internal fun verifiedCopy(info:UpdateInfo,source:InputStream,out:OutputStream) {
    info.validate()
    val digest=MessageDigest.getInstance("SHA-256")
    val buffer=ByteArray(64*1024)
    var received=0L
    while(true) {
        val n=source.read(buffer)
        if(n<0) break
        received+=n
        if(received>info.size) throw Notice("安装包长度不符，已停止")
        digest.update(buffer,0,n)
        out.write(buffer,0,n)
    }
    if(received!=info.size || digest.digest().hex()!=info.hash) throw Notice("安装包校验未通过，请重新下载")
}

internal fun validUpgrade(info:UpdateInfo, expectedId:String, installedCode:Long, apkId:String,
    apkCode:Long,apkVersion:String?,installedKeys:Set<String>,apkKeys:Set<String>):Boolean =
    apkId==expectedId && apkCode==info.code.toLong() && apkCode>installedCode &&
    apkVersion==info.version && installedKeys.isNotEmpty() && installedKeys==apkKeys

private fun PackageInfo.keys():Set<String> = signingInfo?.apkContentsSigners
    ?.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }?.toSet().orEmpty()

@Suppress("DEPRECATION")
private suspend fun fetch(c:Context,peer:Peer,info:UpdateInfo) {
    if(Engine.isRunning()) throw Notice("请在归档结束后更新")
    val file=File(c.cacheDir,"mobile-update.apk")
    try {
        Link(wifi(c),peer).use { link ->
            if(link.availableUpdate()!=info) throw Notice("电脑上的版本有变化，请重新检查")
            link.downloadApk(info,file)
        }
        currentCoroutineContext().ensureActive()
        val pm=c.packageManager
        val installed=pm.getPackageInfo(c.packageName,PackageManager.GET_SIGNING_CERTIFICATES)
        val apk=pm.getPackageArchiveInfo(file.absolutePath,PackageManager.GET_SIGNING_CERTIFICATES)
            ?:throw Notice("无法读取安装包签名")
        if(!validUpgrade(info,c.packageName,installed.longVersionCode,apk.packageName,
                apk.longVersionCode,apk.versionName,installed.keys(),apk.keys()))
            throw Notice("版本或签名不匹配，已取消。请保留原应用。")
        if(c.store.peer()!=peer || Engine.isRunning()) throw Notice("配对或任务状态变化，请稍后重试")
        val resolver=c.contentResolver
        val uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,info.fileName)
            put(MediaStore.MediaColumns.MIME_TYPE,"application/vnd.android.package-archive")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }) ?: throw Notice("无法写入下载目录")
        try {
            val out=resolver.openOutputStream(uri) ?: throw Notice("无法保存安装包")
            out.use { output -> file.inputStream().use { verifiedCopy(info,it,output) } }
            currentCoroutineContext().ensureActive()
            check(resolver.update(uri,ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING,0)
            },null,null)==1)
        } catch(e:Exception) {
            runCatching { resolver.delete(uri,null,null) }
            throw e
        }
    } finally { file.delete() }
}

@Composable
internal fun Updates(peer: Peer?,busy:Boolean,close:()->Unit) {
    val c=LocalContext.current
    val scope=rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    var status by remember { mutableStateOf(if(peer==null) "请先配对电脑，或用家人分享的新版安装包覆盖安装。" else "从已配对的电脑检查版本。不会自动下载或安装。") }
    fun checkOrGet() {
        val source=peer ?: return
        val pending=update
        working=true
        status=if(pending==null) "正在检查电脑上的版本…" else "正在下载并核对安装包与签名…"
        scope.launch {
            try {
                if(pending==null) {
                    val info=withContext(Dispatchers.IO) { Link(wifi(c),source).use { it.availableUpdate() } }
                    if(info.code>BuildConfig.VERSION_CODE) {
                        update=info
                        status="发现新版 "+info.version+"，共 "+info.size.human()+"。安装时请选择更新，保留原应用。"
                    } else status="电脑上没有更新的版本。"
                } else {
                    withContext(Dispatchers.IO) { fetch(c,source,pending) }
                    saved=true
                    status="校验通过。请在系统下载目录中点开 "+pending.fileName+"，确认更新。不要卸载旧版。"
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception) {
                update=null
                status=if(e is Notice) e.message ?: "电脑暂时没有安装包" else
                    if(pending==null) "无法读取更新，请确认电脑端已更新并开启接收。" else "下载未完成，请检查 Wi-Fi 和手机可用空间。"
            } finally { working=false }
        }
    }
    AlertDialog(onDismissRequest={if(!working) close()},
        title={Text("手机端更新")},
        text={ Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("当前版本  "+BuildConfig.VERSION_NAME,color=MaterialTheme.colorScheme.primary)
            Text(status)
            if(working) LinearProgressIndicator(Modifier.fillMaxWidth())
            if(busy) Text("请在归档结束后再安装。")
        } },
        confirmButton={
            if(peer!=null) TextButton(onClick={
                if(saved) {
                    runCatching { c.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }
                        .onFailure { status="请手动打开文件管理中的下载目录，选择刚下载的归家安装包。" }
                } else checkOrGet()
            },enabled=!working&&!busy) {
                Text(if(saved) "打开下载目录" else if(update!=null) "下载新版" else "检查更新")
            }
        },
        dismissButton={TextButton(onClick=close,enabled=!working){Text("关闭")}})
}
