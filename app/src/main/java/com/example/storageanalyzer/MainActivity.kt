package com.example.storageanalyzer

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.*
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.File
import java.nio.file.Files
import android.app.AlertDialog
import android.graphics.Typeface
import java.util.Locale

class Node(val name: String, val path: String, val isDir: Boolean, var size: Long = 0) {
    val children = ArrayList<Node>()
}

class MainActivity : Activity() {
    private lateinit var scroll: ScrollView
    private lateinit var box: LinearLayout
    private val handler = Handler(Looper.getMainLooper())

    private var tree: Node? = null
    private val stack = ArrayDeque<Node>()
    private val cats = LinkedHashMap<String, Long>()
    private val bigFiles = ArrayList<Node>()
    private var apps: List<Pair<String, Long>> = emptyList()
    private var cacheTotal = 0L
    private var scanning = false
    private var total = 0L
    private var free = 0L
    private lateinit var shz: ShizukuManager

    private val catExt = mapOf(
        "Images" to setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "raw", "dng"),
        "Videos" to setOf("mp4", "mkv", "avi", "mov", "3gp", "webm", "flv"),
        "Audio" to setOf("mp3", "m4a", "wav", "aac", "flac", "ogg", "opus", "amr"),
        "Documents" to setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub"),
        "APK / Archives" to setOf("apk", "xapk", "zip", "rar", "7z", "tar", "gz", "obb")
    )

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        scroll = ScrollView(this).apply { setBackgroundColor(Color.WHITE) }
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(24), dp(16), dp(24)) }
        scroll.addView(box)
        setContentView(scroll)
        shz = ShizukuManager(this) { handler.post { render() } }
        shz.start()
    }

    override fun onDestroy() { shz.stop(); super.onDestroy() }

    override fun onResume() {
        super.onResume()
        if (!hasStorageAccess()) { render(); return }
        if (tree == null && !scanning) startScan() else render()
    }

    override fun onBackPressed() {
        if (stack.size > 1) { stack.removeLast(); render() } else super.onBackPressed()
    }

    // ---------- permissions ----------
    private fun hasStorageAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun askStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 1)
    }

    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) { onResume() }

    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(APP_OPS_SERVICE) as AppOpsManager
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
    }

    // ---------- scanning ----------
    private fun startScan() {
        scanning = true; render()
        Thread {
            val base = Environment.getExternalStorageDirectory()
            cats.clear(); bigFiles.clear()
            val t = walk(base, "Internal storage")
            bigFiles.sortByDescending { it.size }
            val sizes = loadApps()
            handler.post {
                total = base.totalSpace; free = base.freeSpace
                tree = t; stack.clear(); stack.addLast(t)
                apps = sizes; scanning = false; render()
            }
        }.start()
    }

    private fun walk(f: File, label: String? = null): Node {
        val n = Node(label ?: f.name, f.absolutePath, true)
        val list = f.listFiles() ?: return n
        for (c in list) {
            try {
                if (Files.isSymbolicLink(c.toPath())) continue
                if (c.isDirectory) {
                    val ch = walk(c); n.size += ch.size; n.children.add(ch)
                } else {
                    val s = c.length()
                    val ch = Node(c.name, c.absolutePath, false, s)
                    n.size += s; n.children.add(ch)
                    val cat = category(c.name)
                    cats[cat] = (cats[cat] ?: 0L) + s
                    if (s > 20L * 1024 * 1024) bigFiles.add(ch)
                }
            } catch (e: Exception) { }
        }
        return n
    }

    private fun category(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return catExt.entries.firstOrNull { ext in it.value }?.key ?: "Other files"
    }

    private fun loadApps(): List<Pair<String, Long>> {
        cacheTotal = 0
        if (!hasUsageAccess()) return emptyList()
        val ssm = getSystemService(StorageStatsManager::class.java)
        val out = ArrayList<Pair<String, Long>>()
        for (ai in packageManager.getInstalledApplications(0)) {
            try {
                val s = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, Process.myUserHandle())
                out.add(packageManager.getApplicationLabel(ai).toString() to (s.appBytes + s.dataBytes))
                cacheTotal += s.cacheBytes
            } catch (e: Exception) { }
        }
        return out.sortedByDescending { it.second }
    }

    // ---------- UI ----------
    private fun render() {
        box.removeAllViews()
        title("Storage Analyzer")
        if (!hasStorageAccess()) {
            text("Allow access to all files so the app can measure every folder.")
            button("Grant file access") { askStorageAccess() }
            return
        }
        if (scanning) { text("Scanning storage… this can take a minute."); box.addView(ProgressBar(this)); return }
        val t = tree ?: return

        val used = total - free
        val hidden = (used - t.size).coerceAtLeast(0)
        text("Total ${fmt(total)}  •  Used ${fmt(used)}  •  Free ${fmt(free)}", bold = true)

        // chart: categories + apps/system + free
        val slices = ArrayList<Pair<String, Long>>()
        cats.entries.sortedByDescending { it.value }.forEach { slices.add(it.key to it.value) }
        slices.add("Apps & system (not scannable)" to hidden)
        slices.add("Free" to free)
        val chart = ChartView(this).apply {
            data = slices
            centerText = "${if (total > 0) used * 100 / total else 0}%\nused"
        }
        box.addView(chart)
        slices.forEachIndexed { i, s ->
            text("●  ${s.first}: ${fmt(s.second)} (${pct(s.second, total)})", color = ChartView.colorFor(i))
        }

        // why low
        section("Why is my storage low?")
        text(insights(used, hidden, slices).joinToString("\n\n"))

        // apps
        section("Biggest apps (app + data)")
        if (apps.isEmpty()) {
            text("Grant usage access to see per-app sizes and cache.")
            button("Grant usage access") { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        } else {
            text("Total cache: ${fmt(cacheTotal)} (clearable in Settings > Apps)")
            apps.take(15).forEach { row(it.first, fmt(it.second), it.second.toFloat() / apps[0].second) }
        }

        shizukuSection()

        // folders
        val cur = stack.last()
        section("Folders: ${cur.path}")
        if (stack.size > 1) button("⬆ Up") { stack.removeLast(); render() }
        val kids = cur.children.sortedByDescending { it.size }.take(40)
        val max = kids.firstOrNull()?.size?.coerceAtLeast(1) ?: 1
        kids.forEach { k ->
            val label = (if (k.isDir) "📁 " else "📄 ") + k.name
            row(label, "${fmt(k.size)}  (${pct(k.size, cur.size)})", k.size.toFloat() / max) {
                if (k.isDir) { stack.addLast(k); render(); scroll.post { scroll.scrollTo(0, 0) } }
            }
        }

        // big files
        section("Largest files")
        bigFiles.take(25).forEach { f ->
            row(f.name, "${fmt(f.size)}  ${f.path.removePrefix(t.path)}", f.size.toFloat() / bigFiles[0].size)
        }
        button("Rescan") { tree = null; startScan() }
    }

    private fun insights(used: Long, hidden: Long, slices: List<Pair<String, Long>>): List<String> {
        val out = ArrayList<String>()
        val freePct = if (total > 0) free * 100 / total else 0
        if (freePct < 10) out.add("⚠ Only $freePct% free. Phones slow down and can't update apps below ~10%.")
        else out.add("Free space is $freePct%.")
        val topCat = cats.entries.maxByOrNull { it.value }
        if (topCat != null) out.add("Biggest file type: ${topCat.key} (${fmt(topCat.value)}, ${pct(topCat.value, used)} of used space).")
        if (hidden > used / 4) out.add("Apps, app data and system take ${fmt(hidden)} (${pct(hidden, used)} of used). Check the app list; games and social apps are usual culprits.")
        if (cacheTotal > 500L * 1024 * 1024) out.add("Apps hold ${fmt(cacheTotal)} of cache. Clearing it is safe.")
        val big = bigFiles.take(5).sumOf { it.size }
        if (big > 0) out.add("Your 5 largest files use ${fmt(big)}. Delete or move them first.")
        val dl = tree?.children?.firstOrNull { it.name == "Download" }
        if (dl != null && dl.size > 500L * 1024 * 1024) out.add("Download folder is ${fmt(dl.size)}. Old APKs and zips pile up here.")
        val wa = tree?.children?.firstOrNull { it.name.contains("WhatsApp", true) || it.name == "Android" }
        if (wa != null && wa.name != "Android" && wa.size > 1L shl 30) out.add("WhatsApp media is ${fmt(wa.size)}. Clean it from WhatsApp > Storage.")
        val installed = packageManager.getInstalledApplications(0).map { it.packageName }.toSet()
        val orphan = deep.filter { it.first.substringAfterLast('/') !in installed }.sumOf { it.second }
        if (orphan > 100L * 1024 * 1024) out.add("Leftover data from uninstalled apps: ${fmt(orphan)}. Delete it from the Shizuku section.")
        if (deep.isNotEmpty() && deep[0].second > 1L shl 30) out.add("Hidden Android/data folders are large; biggest is ${appLabel(deep[0].first.substringAfterLast('/'))} at ${fmt(deep[0].second)}.")
        return out
    }

    // ---------- Shizuku ----------
    private var deep: List<Pair<String, Long>> = emptyList()
    private var deepRoot: List<Pair<String, Long>> = emptyList()
    private var diskText = ""
    private var deepBusy = false
    private val termView by lazy { TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true); setTextColor(Color.BLACK) } }
    private val termInput by lazy { EditText(this).apply { hint = "shell command, e.g. df -h"; setSingleLine(); textSize = 13f; typeface = Typeface.MONOSPACE } }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun confirm(msg: String, go: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("Yes") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { "$pkg (uninstalled)" }

    private fun shizukuSection() {
        section("Shizuku (ADB-level tools)")
        when (shz.state) {
            ShizukuManager.State.NOT_RUNNING -> {
                text("Shizuku isn't running. Start it (Wireless debugging or root), then return here.")
                button("Open Shizuku") {
                    val i = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (i != null) startActivity(i) else toast("Shizuku app not installed")
                }
                button("Retry") { shz.refresh() }
            }
            ShizukuManager.State.NO_PERMISSION -> button("Grant Shizuku permission") { shz.requestPermission() }
            ShizukuManager.State.CONNECTING -> text("Connecting to Shizuku…")
            ShizukuManager.State.READY -> {
                text("Connected as ${if (shz.uid == 0) "root" else "shell (adb)"}", color = 0xFF2E7D32.toInt())
                button(if (deepBusy) "Scanning…" else "Deep scan hidden folders") { if (!deepBusy) deepScan() }
                button("Trim all app caches") {
                    confirm("Clear cache of every app?") { runShell("pm trim-caches 999999999999") }
                }
                if (diskText.isNotEmpty()) { text("System breakdown (dumpsys diskstats)", bold = true); text(diskText) }
                if (deep.isNotEmpty()) {
                    text("Android/data, obb & media. Tap an entry for actions.", bold = true)
                    deepRows(deep, true)
                }
                if (deepRoot.isNotEmpty()) {
                    text("System & app internals (root)", bold = true)
                    deepRows(deepRoot, false)
                }
                text("Terminal", bold = true)
                box.addView(termInput)
                button("Run") {
                    val c = termInput.text.toString().trim()
                    if (c.isNotEmpty()) {
                        termView.text = "\$ $c\n…"
                        shz.exec(c) { termView.text = "\$ $c\n$it" }
                    }
                }
                box.addView(termView)
            }
        }
    }

    private fun deepRows(list: List<Pair<String, Long>>, isApp: Boolean) {
        val max = list.firstOrNull()?.second?.coerceAtLeast(1) ?: 1
        list.take(30).forEach { (path, size) ->
            val pkg = path.substringAfterLast('/')
            val label = if (isApp) appLabel(pkg) else path
            row(label, "${fmt(size)}  ${path.removePrefix("/sdcard/")}", size.toFloat() / max) {
                if (isApp) entryActions(path, pkg, label) else toast(path)
            }
        }
    }

    private fun entryActions(path: String, pkg: String, label: String) {
        val q = "'" + path.replace("'", "'\\''") + "'"
        AlertDialog.Builder(this).setTitle(label).setItems(
            arrayOf("Clear cache only", "Erase all app data (pm clear)", "Delete this folder")
        ) { _, w ->
            when (w) {
                0 -> runShell("pm clear --cache-only $pkg")
                1 -> confirm("Erase ALL data of $label? This can't be undone.") { runShell("pm clear $pkg") }
                2 -> confirm("Permanently delete $path?") { runShell("rm -rf $q") }
            }
        }.show()
    }

    private fun runShell(cmd: String) {
        shz.exec(cmd) { out -> toast(out.trim().ifEmpty { "Done" }.take(200)); deepScan() }
    }

    private fun deepScan() {
        deepBusy = true; render()
        val q = "du -sk /sdcard/Android/data/* /sdcard/Android/obb/* /sdcard/Android/media/* 2>/dev/null | sort -rn | head -60"
        shz.exec(q) { out ->
            deep = parseDu(out)
            shz.exec("dumpsys diskstats | grep -E 'Free|Size'") { d ->
                diskText = parseDisk(d)
                if (shz.uid == 0) {
                    shz.exec("du -sk /data/data/* /data/app/*/* /data/dalvik-cache /data/system /data/misc 2>/dev/null | sort -rn | head -40") { r ->
                        deepRoot = parseDu(r); deepBusy = false; render()
                    }
                } else { deepBusy = false; render() }
            }
        }
    }

    private fun parseDu(out: String): List<Pair<String, Long>> = out.lines().mapNotNull { l ->
        val i = l.indexOfFirst { it == ' ' || it == '\t' }
        if (i <= 0) null else l.substring(0, i).toLongOrNull()?.let { kb -> l.substring(i).trim() to kb * 1024 }
    }

    private fun parseDisk(out: String): String {
        val re = Regex("^\\s*([A-Za-z -]*Size): (\\d+)\\s*$")
        return out.lines().mapNotNull { l ->
            val m = re.find(l)
            if (m != null) "${m.groupValues[1]}: ${fmt(m.groupValues[2].toLong())}"
            else if (l.contains("Free") && l.length < 120) l.trim() else null
        }.take(16).joinToString("\n")
    }

    // ---------- helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun fmt(b: Long): String = when {
        b >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", b / 1073741824.0)
        b >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
        b >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", b / 1024.0)
        else -> "$b B"
    }
    private fun pct(v: Long, of: Long) = if (of > 0) String.format(Locale.US, "%.1f%%", v * 100.0 / of) else "0%"

    private fun title(s: String) = box.addView(TextView(this).apply { text = s; textSize = 24f; setTextColor(Color.BLACK); isAllCaps = false; paint.isFakeBoldText = true })
    private fun section(s: String) = box.addView(TextView(this).apply { text = s; textSize = 18f; setTextColor(Color.BLACK); paint.isFakeBoldText = true; setPadding(0, dp(24), 0, dp(8)) })
    private fun text(s: String, bold: Boolean = false, color: Int = Color.DKGRAY) = box.addView(TextView(this).apply {
        text = s; textSize = 14f; setTextColor(color); setPadding(0, dp(3), 0, dp(3)); if (bold) paint.isFakeBoldText = true
    })
    private fun button(s: String, onClick: () -> Unit) = box.addView(Button(this).apply { text = s; setOnClickListener { onClick() } })

    private fun row(name: String, sub: String, frac: Float, onClick: (() -> Unit)? = null) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        r.addView(TextView(this).apply { text = name; textSize = 14f; setTextColor(Color.BLACK); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        r.addView(TextView(this).apply { text = sub; textSize = 12f; setTextColor(Color.GRAY); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START })
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; weightSum = 1f; setBackgroundColor(0xFFEEEEEE.toInt()) }
        bar.addView(View(this).apply { setBackgroundColor(0xFF1E88E5.toInt()) }, LinearLayout.LayoutParams(0, dp(6), frac.coerceIn(0.01f, 1f)))
        r.addView(bar, LinearLayout.LayoutParams(-1, dp(6)))
        if (onClick != null) r.setOnClickListener { onClick() }
        box.addView(r)
    }
}
