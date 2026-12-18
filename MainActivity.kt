package com.salinfolder.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private val reqSrcFolder = 1
    private val reqSrcFile = 2
    private val reqDest = 3
    private val reqPerm = 100

    private lateinit var prefs: SharedPreferences
    private lateinit var tvSources: TextView
    private lateinit var tvDest: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnPerm: Button
    private lateinit var btnCopy: Button
    private lateinit var progress: ProgressBar

    private val sources = mutableListOf<String>()
    private var dest: String? = null

    // penghitung selama proses salin
    @Volatile private var okCount = 0
    @Volatile private var failCount = 0
    private val errors = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        tvSources = findViewById(R.id.tvSources)
        tvDest = findViewById(R.id.tvDest)
        tvStatus = findViewById(R.id.tvStatus)
        btnPerm = findViewById(R.id.btnPerm)
        btnCopy = findViewById(R.id.btnCopy)
        progress = findViewById(R.id.progress)

        loadConfig()

        btnPerm.setOnClickListener { requestAllFilesAccess() }

        findViewById<Button>(R.id.btnAddFolder).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), reqSrcFolder)
        }
        findViewById<Button>(R.id.btnAddFile).setOnClickListener {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            startActivityForResult(i, reqSrcFile)
        }
        findViewById<Button>(R.id.btnRemove).setOnClickListener { showRemoveDialog() }
        findViewById<Button>(R.id.btnDest).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), reqDest)
        }
        btnCopy.setOnClickListener { startCopy() }

        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        btnPerm.visibility = if (hasAllFilesAccess()) View.GONE else View.VISIBLE
    }

    // ---------- Izin ----------

    private fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                reqPerm
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        btnPerm.visibility = if (hasAllFilesAccess()) View.GONE else View.VISIBLE
    }

    // ---------- Memilih folder / file ----------

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return

        when (requestCode) {
            reqSrcFolder -> {
                val uri = data.data ?: return
                val path = uriToPath(uri, true)
                if (path == null) toastLong("Folder ini tidak didukung. Pilih dari penyimpanan internal / kartu SD.")
                else addSource(path)
            }
            reqSrcFile -> {
                val uris = mutableListOf<Uri>()
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
                } else data.data?.let { uris.add(it) }

                var gagal = 0
                for (u in uris) {
                    val path = uriToPath(u, false)
                    if (path == null) gagal++ else addSource(path)
                }
                if (gagal > 0) toastLong(
                    "$gagal file tidak bisa dibaca path-nya. Saat memilih file, buka menu di kiri lalu pilih penyimpanan internal (bukan 'Terbaru' / 'Gambar')."
                )
            }
            reqDest -> {
                val uri = data.data ?: return
                val path = uriToPath(uri, true)
                if (path == null) toastLong("Folder tujuan tidak didukung. Pilih dari penyimpanan internal / kartu SD.")
                else {
                    dest = path
                    saveConfig()
                    refreshUi()
                }
            }
        }
    }

    private fun uriToPath(uri: Uri, tree: Boolean): String? {
        return try {
            val authority = uri.authority
            val docId = if (tree) DocumentsContract.getTreeDocumentId(uri)
            else DocumentsContract.getDocumentId(uri)

            if (authority == "com.android.externalstorage.documents") {
                val parts = docId.split(":", limit = 2)
                val vol = parts[0]
                val rel = if (parts.size > 1) parts[1] else ""
                val base = if (vol == "primary") Environment.getExternalStorageDirectory()
                else File("/storage/$vol")
                File(base, rel).absolutePath
            } else if (authority == "com.android.providers.downloads.documents" &&
                docId.startsWith("raw:")
            ) {
                docId.substring(4)
            } else null
        } catch (e: Exception) {
            null
        }
    }

    private fun addSource(path: String) {
        if (!sources.contains(path)) {
            sources.add(path)
            saveConfig()
            refreshUi()
        }
    }

    private fun showRemoveDialog() {
        if (sources.isEmpty()) {
            Toast.makeText(this, "Daftar masih kosong", Toast.LENGTH_SHORT).show()
            return
        }
        val checked = BooleanArray(sources.size)
        AlertDialog.Builder(this)
            .setTitle("Hapus dari daftar (file asli tidak dihapus)")
            .setMultiChoiceItems(sources.toTypedArray(), checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Hapus") { _, _ ->
                for (i in sources.indices.reversed()) if (checked[i]) sources.removeAt(i)
                saveConfig()
                refreshUi()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------- Penyalinan ----------

    private fun startCopy() {
        val d = dest
        if (sources.isEmpty()) {
            toastLong("Tambahkan minimal satu folder/file sumber dulu."); return
        }
        if (d == null) {
            toastLong("Pilih folder tujuan dulu."); return
        }
        if (!hasAllFilesAccess()) {
            toastLong("Berikan izin akses semua file dulu (tombol di bagian atas).")
            requestAllFilesAccess()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Konfirmasi")
            .setMessage(
                "${sources.size} item akan disalin ke:\n$d\n\n" +
                    "File dengan nama yang sama akan DITIMPA. Lanjutkan?"
            )
            .setPositiveButton("Salin") { _, _ -> runCopy(d) }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun runCopy(destPath: String) {
        setBusy(true)
        okCount = 0
        failCount = 0
        errors.setLength(0)
        val snapshot = sources.toList()

        thread {
            val destDir = File(destPath)
            try {
                destDir.mkdirs()
                val destCanon = destDir.canonicalPath
                for (s in snapshot) {
                    val src = File(s)
                    if (!src.exists()) {
                        failCount++
                        errors.append("Tidak ditemukan: $s\n")
                        continue
                    }
                    val target = File(destDir, src.name)
                    val srcCanon = src.canonicalPath
                    if (target.canonicalPath == srcCanon) {
                        failCount++
                        errors.append("Dilewati (sumber sama dengan tujuan): $s\n")
                        continue
                    }
                    if (src.isDirectory &&
                        (destCanon == srcCanon || destCanon.startsWith(srcCanon + File.separator))
                    ) {
                        failCount++
                        errors.append("Dilewati (tujuan berada di dalam sumber): $s\n")
                        continue
                    }
                    copyRecursive(src, target)
                }
            } catch (e: Exception) {
                failCount++
                errors.append("Error: ${e.message}\n")
            }
            runOnUiThread { finishCopy() }
        }
    }

    private fun copyRecursive(src: File, dst: File) {
        if (src.isDirectory) {
            if (!dst.exists()) dst.mkdirs()
            val children = src.listFiles()
            if (children == null) {
                failCount++
                errors.append("Tidak bisa dibaca: ${src.path}\n")
                return
            }
            for (c in children) copyRecursive(c, File(dst, c.name))
        } else {
            try {
                dst.parentFile?.mkdirs()
                Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
                okCount++
                if (okCount % 10 == 0) {
                    val n = okCount
                    runOnUiThread { tvStatus.text = "Menyalin... $n file selesai" }
                }
            } catch (e: Exception) {
                failCount++
                errors.append("Gagal: ${src.path} (${e.message})\n")
            }
        }
    }

    private fun finishCopy() {
        setBusy(false)
        val ringkasan = "Selesai.\nBerhasil: $okCount file\nGagal: $failCount"
        tvStatus.text = if (errors.isEmpty()) ringkasan else ringkasan + "\n\n" + errors.toString()
        AlertDialog.Builder(this)
            .setTitle(if (failCount == 0) "Berhasil" else "Selesai dengan kesalahan")
            .setMessage(ringkasan)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun setBusy(busy: Boolean) {
        btnCopy.isEnabled = !busy
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        if (busy) {
            tvStatus.text = "Menyalin..."
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ---------- Simpan / muat ----------

    private fun saveConfig() {
        prefs.edit()
            .putString("sources", JSONArray(sources).toString())
            .putString("dest", dest)
            .apply()
    }

    private fun loadConfig() {
        val json = prefs.getString("sources", null)
        if (json != null) {
            try {
                val arr = JSONArray(json)
                for (i in 0 until arr.length()) sources.add(arr.getString(i))
            } catch (e: Exception) {
            }
        }
        dest = prefs.getString("dest", null)
    }

    private fun refreshUi() {
        tvSources.text = if (sources.isEmpty()) "(belum ada)"
        else sources.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")
        tvDest.text = dest ?: "(belum dipilih)"
    }

    private fun toastLong(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
