package org.videolan.mobile.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.vlc.StartActivity
import org.videolan.vlc.media.MediaUtils

/**
 * Lightweight entry screen for LanVlcPlayer.
 * It keeps the full VLC Android engine, but gives quick access to LAN SMB,
 * network streams and local files.
 */
class LanVlcPlayerActivity : Activity() {

    private enum class ItemType { SHARE, DIR, FILE }
    private data class BrowserItem(val label: String, val type: ItemType, val path: String)

    private val scope = CoroutineScope(Dispatchers.Main)
    private val items = mutableListOf<BrowserItem>()
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var statusText: TextView

    private lateinit var hostEdit: EditText
    private lateinit var shareEdit: EditText
    private lateinit var pathEdit: EditText
    private lateinit var userEdit: EditText
    private lateinit var passwordEdit: EditText
    private lateinit var anonymousCheck: CheckBox
    private lateinit var urlEdit: EditText

    private val mediaExtensions = setOf(
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts", "m2ts",
        "mp3", "flac", "aac", "wav", "ogg", "m4a", "opus", "aiff"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_name)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        scroll.addView(root, ViewGroup.LayoutParams(MATCH, WRAP))

        val title = TextView(this).apply {
            text = "LanVlcPlayer"
            textSize = 22f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16))
        }
        root.addView(title, layoutParams(WRAP))

        statusText = TextView(this).apply {
            text = "选择媒体来源，或打开完整 VLC 媒体库"
            textSize = 14f
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(statusText, layoutParams(WRAP))

        root.addView(section("局域网 SMB"))
        hostEdit = labeledEdit(root, "主机（默认 192.168.3.122）", "192.168.3.122")
        shareEdit = labeledEdit(root, "共享名（留空列出所有共享）", "影音资源")
        pathEdit = labeledEdit(root, "目录（留空为共享根目录）", "")
        userEdit = labeledEdit(root, "用户名（匿名可留空）", "")
        passwordEdit = labeledEdit(root, "密码（匿名可留空）", "")
        anonymousCheck = CheckBox(this).apply {
            text = "匿名 /来宾登录"
            isChecked = true
        }
        root.addView(anonymousCheck, layoutParams(WRAP))

        val smbButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        smbButtons.addView(button("浏览 SMB") { browseSmb() }, layoutParams(0, WRAP, 1f))
        smbButtons.addView(button("播放当前路径") { playCurrentSmbPath() }, layoutParams(0, WRAP, 1f))
        root.addView(smbButtons, layoutParams(WRAP))

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf<String>())
        val list = ListView(this).apply {
            adapter = this@LanVlcPlayerActivity.adapter
            dividerHeight = 1
            onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
                onItemClicked(position)
            }
        }
        root.addView(list, layoutParams(WRAP, dp(190)))

        root.addView(section("网络流"))
        urlEdit = labeledEdit(root, "http / https / rtsp / hls 地址", "")
        root.addView(button("播放网络流") { playNetworkUrl() }, layoutParams(WRAP))

        root.addView(section("本地文件"))
        root.addView(button("选择本地视频或音频") { openLocalPicker() }, layoutParams(WRAP))

        root.addView(button("打开完整 VLC 媒体库") {
            startActivity(Intent(this@LanVlcPlayerActivity, StartActivity::class.java))
        }, layoutParams(WRAP))

        setContentView(scroll)
    }

    private fun section(text: String) = TextView(this).apply {
        this.text = text
        textSize = 17f
        setPadding(0, dp(14), 0, dp(6))
    }

    private fun labeledEdit(parent: LinearLayout, label: String, value: String): EditText {
        parent.addView(TextView(this).apply {
            text = label
            textSize = 13f
            setPadding(0, dp(4), 0, dp(2))
        }, layoutParams(WRAP))
        val edit = EditText(this).apply {
            setText(value)
            isSingleLine = true
            textSize = 14f
        }
        parent.addView(edit, layoutParams(WRAP))
        return edit
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun layoutParams(width: Int, height: Int = WRAP, weight: Float = 0f) =
        LinearLayout.LayoutParams(width, height, weight)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun status(message: String) {
        statusText.text = message
    }

    private fun onItemClicked(position: Int) {
        val item = items.getOrNull(position) ?: return
        when (item.type) {
            ItemType.SHARE -> {
                shareEdit.setText(item.label)
                pathEdit.setText("")
                browseSmb()
            }
            ItemType.DIR -> {
                pathEdit.setText(item.path)
                browseSmb()
            }
            ItemType.FILE -> playMrl(smbMrl(item.path))
        }
    }

    private fun playCurrentSmbPath() {
        val path = pathEdit.text.toString().trim().trim('/')
        if (path.isEmpty()) {
            status("请先浏览 SMB，选择一个文件后再播放")
            return
        }
        playMrl(smbMrl(path))
    }

    private fun playNetworkUrl() {
        val url = urlEdit.text.toString().trim()
        if (url.isEmpty()) {
            status("请输入网络流地址")
            return
        }
        playMrl(url)
    }

    private fun playMrl(mrl: String) {
        try {
            val media = MLServiceLocator.getAbstractMediaWrapper(Uri.parse(mrl))
            MediaUtils.openMedia(this, media)
            status("正在播放：$mrl")
        } catch (e: Exception) {
            status("播放失败：${e.message}")
            Toast.makeText(this, "播放失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openLocalPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        }
        startActivityForResult(intent, REQUEST_LOCAL_FILE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_LOCAL_FILE || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            // Some providers do not allow persistable permissions; playback still works.
        }
        MediaUtils.openMediaNoUi(this, uri)
        status("正在播放本地文件：${uri.lastPathSegment ?: uri}")
    }

    private fun smbMrl(path: String): String {
        val host = hostEdit.text.toString().trim().ifEmpty { "192.168.3.122" }
        val share = shareEdit.text.toString().trim().trim('/')
        val segments = mutableListOf<String>()
        if (share.isNotEmpty()) segments += Uri.encode(share)
        path.split('/').filter { it.isNotEmpty() }.forEach { segments += Uri.encode(it) }
        return "smb://$host/${segments.joinToString("/")}"
    }

    private fun joinPath(base: String, child: String): String =
        listOf(base.trim('/'), child.trim('/')).filter { it.isNotEmpty() }.joinToString("/")

    private fun browseSmb() {
        val host = hostEdit.text.toString().trim().ifEmpty { "192.168.3.122" }
        val share = shareEdit.text.toString().trim().trim('/')
        val path = pathEdit.text.toString().trim().trim('/')
        status("正在连接 $host ...")

        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val client = SMBClient()
                try {
                    val auths = if (anonymousCheck.isChecked) {
                        listOf(AuthenticationContext.anonymous(), AuthenticationContext.guest())
                    } else {
                        listOf(
                            AuthenticationContext(
                                userEdit.text.toString(),
                                passwordEdit.text.toString().toCharArray(),
                                null
                            )
                        )
                    }
                    if (share.isEmpty()) {
                        return@withContext Result.failure(
                            IllegalStateException("请先填写共享名，例如：影音资源")
                        )
                    }
                    var lastError: Exception? = null
                    for (auth in auths) {
                        try {
                            val connection = client.connect(host)
                            val session = connection.authenticate(auth)
                            val diskShare = session.connectShare(share) as DiskShare
                            val found = diskShare.list(path)
                                .filter { it.fileName != "." && it.fileName != ".." }
                                .map { info ->
                                    val isDir = (info.fileAttributes and DIRECTORY_FLAG) != 0L
                                    val type = if (isDir) ItemType.DIR else ItemType.FILE
                                    BrowserItem(info.fileName, type, joinPath(path, info.fileName))
                                }
                                .filter {
                                    it.type == ItemType.DIR ||
                                        mediaExtensions.contains(it.label.substringAfterLast('.').lowercase())
                                }
                                .sortedWith(compareBy({ it.type != ItemType.DIR }, { it.label.lowercase() }))
                            return@withContext Result.success(found)
                        } catch (e: Exception) {
                            lastError = e
                        }
                    }
                    Result.failure(lastError ?: IllegalStateException("认证失败"))
                } finally {
                    try {
                        client.close()
                    } catch (_: Exception) {
                        // Ignore close errors.
                    }
                }
            }

            result.onSuccess { found ->
                items.clear()
                items.addAll(found)
                adapter.clear()
                adapter.addAll(found.map {
                    when (it.type) {
                        ItemType.SHARE -> "[共享] ${it.label}"
                        ItemType.DIR -> "[目录] ${it.label}"
                        ItemType.FILE -> "[文件] ${it.label}"
                    }
                })
                adapter.notifyDataSetChanged()
                status(if (found.isEmpty()) "没有找到内容" else "找到 ${found.size} 项")
            }.onFailure { error ->
                items.clear()
                adapter.clear()
                adapter.notifyDataSetChanged()
                status("连接失败：${error.message}")
                Toast.makeText(this@LanVlcPlayerActivity, "连接失败：${error.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        private const val REQUEST_LOCAL_FILE = 1001
        private const val DIRECTORY_FLAG = 0x10L
        private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
