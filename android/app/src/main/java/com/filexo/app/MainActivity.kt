package com.filexo.app

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityTokenRequest
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.UUID

/** غلاف خفيف يفتح موقعنا فقط. أي رابط آخر يفتح في المتصفح. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var frame: FrameLayout
    private var picking: ValueCallback<Array<Uri>>? = null
    private var photo: Uri? = null
    private var waiting: Triple<String, String, String>? = null
    private val saving = mutableSetOf<Long>()
    private val home = "https://${BuildConfig.HOST}/"

    /** ملفات جاءت من «مشاركة» أو «فتح بواسطة». لا تُقرأ إلا بهذا الرمز العشوائي من صفحتنا. */
    @Volatile private var given: Pair<String, List<Uri>>? = null

    private fun ours(u: Uri) = u.scheme == "https" && u.host == BuildConfig.HOST && (u.port == -1 || u.port == 443)

    /** نعيد المحاولة وحدنا أول ما يرجع النت */
    private var cut = false
    private val net = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
            if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) runOnUiThread { if (cut && !isDestroyed) { cut = false; web.loadUrl(home) } }
        }
    }

    private val done = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val id = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
            if (id == update) install(id) else if (saving.remove(id)) finished(id)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        keeping = state?.getString("keeping")
        volumeControlStream = AudioManager.STREAM_MUSIC // أزرار الصوت تتحكم بصوت القراءة لا الرنين
        File(cacheDir, "camera").deleteRecursively()
        frame = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#F7F9FD")) }
        setContentView(frame)
        if (Build.VERSION.SDK_INT >= 30) frame.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsets.CONSUMED
        }
        ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
            override fun shouldInterceptRequest(r: WebResourceRequest) = handOver(r)
        })
        ContextCompat.registerReceiver(this, done, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(net)
        if (Build.VERSION.SDK_INT >= 26) makeChannel()
        make()
        if (!genuine()) return fake()
        if (state == null || web.restoreState(state) == null) web.loadUrl(page(intent)?.let { home + "app" + it } ?: home)
        if (state == null) take(intent)
        // الموقع يحتاج محرك عرض حديثاً، وبعض الجوالات توقف تحديثه
        val engine = Regex("Chrome/(\\d+)").find(web.settings.userAgentString)?.groupValues?.get(1)?.toIntOrNull()
        if (engine != null && engine < 92) AlertDialog.Builder(this).setMessage(R.string.old_engine).setPositiveButton(R.string.close, null).show()
    }

    private var stop = false

    /** هل وقّعنا هذه النسخة نحن؟ النسخة المعدّلة لا تستطيع حمل توقيعنا. أي خطأ في الفحص لا يوقف أحداً، وما جاء من المتجر توقّعه Google */
    @Suppress("DEPRECATION")
    private fun genuine(): Boolean = BuildConfig.DEBUG || try {
        val signers = if (Build.VERSION.SDK_INT >= 28) packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        else packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures!!
        val from = if (Build.VERSION.SDK_INT >= 30) packageManager.getInstallSourceInfo(packageName).installingPackageName else packageManager.getInstallerPackageName(packageName)
        from == "com.android.vending" || signers.isEmpty() || signers.any { s -> java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(Locale.ROOT, it) } == OURS }
    } catch (e: Exception) {
        true
    }

    private fun fake() {
        stop = true
        Log.w("FILEXO", "not our signature")
        AlertDialog.Builder(this).setTitle(R.string.fake).setMessage(R.string.fake_why).setCancelable(false)
            .setPositiveButton(R.string.fake_get) { _, _ ->
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(home + "download"))) } catch (e: ActivityNotFoundException) { toast(R.string.no_app) }
                finish()
            }.setNegativeButton(R.string.close) { _, _ -> finish() }.show()
    }

    private fun make() {
        web = WebView(this)
        frame.addView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
        }
        if (keys) WebSettingsCompat.setWebAuthenticationSupport(web.settings, WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        // لا تفتح هذه النافذة إلا موقعنا، فلا يصل هذا الجسر لغيره
        web.addJavascriptInterface(voice, "FilexoVoice")
        web.addJavascriptInterface(updater, "FilexoApp")
        web.webViewClient = client()
        web.webChromeClient = chrome()
        web.setDownloadListener { url, _, disposition, mime, _ ->
            if (!ours(Uri.parse(url))) return@setDownloadListener
            waiting = Triple(url, disposition ?: "", mime ?: "")
            if (Build.VERSION.SDK_INT <= 28 && checkSelfPermission(STORAGE) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(STORAGE), SAVE)
            else download()
        }
    }

    // --- تحديث التطبيق نفسه ---
    private var update = -1L
    private val updateFile get() = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "FILEXO-update.apk")
    private val updater = object {
        @JavascriptInterface
        fun version() = BuildConfig.VERSION_CODE

        /** الرابط ثابت هنا ولا يأتي من الصفحة */
        @JavascriptInterface
        fun update() = runOnUiThread { if (!isDestroyed && update == -1L) getUpdate() }

        /** قائمة حسابات Google في الجوال. nonce رقم لمرة واحدة من سيرفرنا */
        @JavascriptInterface
        fun google(nonce: String, client: String) = runOnUiThread { if (!isDestroyed) pickAccount(nonce, client) }

        /** هل يعمل الدخول بالبصمة في هذا الجوال؟ يحتاج محرك عرض حديثاً */
        @JavascriptInterface
        fun passkey() = keys

        /** ختم Google Play على نسختنا. الموقع لا يطلبه حتى ننزل في المتجر */
        @JavascriptInterface
        fun seal(nonce: String, project: String) = runOnUiThread { if (!isDestroyed) askSeal(nonce, project.toLongOrNull() ?: 0) }

        @JavascriptInterface
        fun pushOn() = notesOn()

        /** ask: المستخدم أمام طلب الإذن. بدونها نجدد العنوان فقط */
        @JavascriptInterface
        fun push(ask: Boolean) = runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (ask && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(NOTIFY) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(NOTIFY), PUSH)
            else address()
        }

        @JavascriptInterface
        fun pushSettings() = runOnUiThread {
            val i = if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            try { startActivity(i) } catch (e: ActivityNotFoundException) { toast(R.string.no_app) }
        }

        /** صور إلى الاستوديو، وغيرها إلى التنزيلات. path نتيجة أداة من موقعنا فقط */
        @JavascriptInterface
        fun saveAll(path: String, name: String) {
            if (!Regex("/api/out/[A-Za-z0-9_-]{75}/file").matches(path)) return
            runOnUiThread {
                if (isDestroyed || unpacking != null) return@runOnUiThread
                unpacking = path to name
                if (Build.VERSION.SDK_INT <= 28 && checkSelfPermission(STORAGE) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(STORAGE), ALBUM) else unpack()
            }
        }

        @JavascriptInterface
        fun shareText(text: String) = runOnUiThread {
            if (!isDestroyed) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.take(2000)), null))
        }

        /** قُرئت الرسالة داخل التطبيق: يختفي إشعارها من شريط الجوال */
        @JavascriptInterface
        fun seen(what: String) { if (Regex("[a-z]{2,12}").matches(what)) notes.cancel(what, 0) }

        /** حفظ في أي تخزين يختاره من قائمة الجوال: Drive أو OneDrive أو مجلد. لا نطلب إذناً على ملفاته هناك */
        @JavascriptInterface
        fun saveTo(path: String, name: String) {
            if (!Regex("/api/(out/[A-Za-z0-9_-]{75}/file|files/[0-9a-f]{32}/content)").matches(path)) return
            runOnUiThread {
                if (isDestroyed || sharing) return@runOnUiThread
                keeping = path
                val safe = name.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_").takeLast(120).trimStart('.').ifEmpty { "file" }
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(safe.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
                try {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, safe), KEEP)
                } catch (e: ActivityNotFoundException) {
                    toast(R.string.no_app)
                }
            }
        }

        /** مشاركة ملف من ملفات المستخدم في موقعنا مباشرة، بدون تنزيله إلى مجلد التنزيلات */
        @JavascriptInterface
        fun share(path: String, name: String) {
            if (!Regex("/api/(out/[A-Za-z0-9_-]{75}/file|files/[0-9a-f]{32}/content)").matches(path)) return
            runOnUiThread { if (!isDestroyed && !sharing) { sharing = true; toast(R.string.sharing); val c = CookieManager.getInstance().getCookie(home) ?: ""; Thread { fetchAndShare(path, name, c) }.start() } }
        }
    }

    private val keys by lazy { try { Build.VERSION.SDK_INT >= 28 && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION) } catch (e: Exception) { false } }

    private fun askSeal(nonce: String, project: Long) {
        fun give(token: String) = runOnUiThread { if (!isDestroyed && ours(Uri.parse(web.url ?: ""))) web.evaluateJavascript("window.filexoSeal&&filexoSeal(${JSONObject.quote(token)})", null) }
        try {
            IntegrityManagerFactory.create(applicationContext).requestIntegrityToken(IntegrityTokenRequest.builder().setNonce(nonce).setCloudProjectNumber(project).build())
                .addOnCompleteListener { give(if (it.isSuccessful) it.result?.token() ?: "" else "") }
        } catch (e: Exception) {
            Log.w("FILEXO", "seal: ${e.javaClass.simpleName}")
            give("")
        }
    }

    // --- الدخول بحساب Google ---
    private fun pickAccount(nonce: String, client: String) = try {
        val ask = GetCredentialRequest.Builder().addCredentialOption(GetSignInWithGoogleOption.Builder(client).setNonce(nonce).build()).build()
        CredentialManager.create(this).getCredentialAsync(this, ask, null, ContextCompat.getMainExecutor(this), object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
            override fun onResult(result: GetCredentialResponse) = picked(try {
                GoogleIdTokenCredential.createFrom(result.credential.data).idToken
            } catch (e: Exception) {
                "fail"
            })

            override fun onError(e: GetCredentialException) {
                Log.w("FILEXO", "google: ${e.type} ${e.message}")
                picked(if (e is GetCredentialCancellationException) "" else "fail")
            }
        })
    } catch (e: Exception) {
        Log.w("FILEXO", "google: ${e.javaClass.simpleName}")
        picked("fail")
    }

    /** الرمز لصفحتنا. فارغ: أغلق المستخدم القائمة */
    private fun picked(token: String) {
        if (!isDestroyed && ours(Uri.parse(web.url ?: return))) web.evaluateJavascript("window.filexoGoogle&&filexoGoogle(${JSONObject.quote(token)})", null)
    }

    // --- إشعار «ملفك جاهز» ---
    private val notes get() = getSystemService(NotificationManager::class.java)
    private fun notesOn() = notes.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 26 || notes.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE)

    /** النظام لا يسمح بتعديل قناة موجودة، فالهزاز في قناة جديدة. ومن أوقف القديمة تبقى موقوفة عنده */
    @android.annotation.TargetApi(26)
    private fun makeChannel() {
        val old = notes.getNotificationChannel("ready")
        val c = NotificationChannel(CHANNEL, getString(R.string.ready_files), if (old?.importance == NotificationManager.IMPORTANCE_NONE) NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_HIGH)
        c.enableVibration(true)
        c.vibrationPattern = longArrayOf(0, 250, 150, 250)
        notes.createNotificationChannel(c)
        if (old != null) notes.deleteNotificationChannel("ready")
    }

    /** عنوان هذا الجوال للإشعارات. فارغ إذا لم يُسمح بها أو لا توجد خدمات Google */
    private fun address() {
        if (!notesOn()) return pushed("")
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { pushed(if (it.isSuccessful) it.result ?: "" else "") }
        } catch (e: Exception) {
            Log.w("FILEXO", "no push here: ${e.javaClass.simpleName}")
            pushed("")
        }
    }

    private fun pushed(token: String) = runOnUiThread {
        if (!isDestroyed) web.evaluateJavascript("dispatchEvent(new CustomEvent('fet-push',{detail:${JSONObject.quote(token)}}))", null)
    }

    // --- حفظ كل ما في النتيجة بضغطة: كل صورة وملف وحده، بدون ملف مضغوط ---
    private var unpacking: Pair<String, String>? = null

    private fun unpack() {
        val (path, name) = unpacking ?: return
        val cookie = CookieManager.getInstance().getCookie(home) ?: ""
        Thread {
            var n = 0
            var ok = true
            try {
                val c = java.net.URL(home.dropLast(1) + path).openConnection() as java.net.HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = 20000
                c.readTimeout = 60000
                c.setRequestProperty("cookie", cookie)
                try {
                    if (c.responseCode != 200) throw java.io.IOException("status ${c.responseCode}")
                    c.inputStream.use { take(it, name) { n++ } }
                } finally {
                    c.disconnect()
                }
            } catch (e: Exception) { // انقطع النت، أو امتلأ الجوال
                Log.w("FILEXO", "save all: ${e.javaClass.simpleName} after $n")
                ok = false
            }
            Log.i("FILEXO", "saved $n")
            runOnUiThread {
                unpacking = null
                if (!isDestroyed) web.evaluateJavascript("dispatchEvent(new CustomEvent('fet-saved',{detail:${if (ok) n else 0}}))", null)
            }
        }.start()
    }

    private fun take(from: java.io.InputStream, name: String, one: () -> Unit) {
        if (!name.lowercase().endsWith(".zip")) { keep(name, "", from); return one() }
        val z = java.util.zip.ZipInputStream(from.buffered())
        val folder = clean(name.dropLast(4))
        while (true) {
            val e = z.nextEntry ?: break
            if (!e.isDirectory) { keep(e.name.substringAfterLast('/'), folder, z); one() }
        }
    }

    private fun clean(s: String) = s.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_").trim().trimStart('.').take(80).ifEmpty { "file" }

    private fun keep(name: String, folder: String, from: java.io.InputStream) {
        val pic = name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp")
        // الصور باسم ملفها، حتى تعرف من أين جاءت وتبقى بترتيبها
        val file = if (pic && folder.isNotEmpty()) "$folder - ${clean(name)}" else clean(name)
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
        if (Build.VERSION.SDK_INT >= 29) {
            val v = android.content.ContentValues()
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, file)
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime)
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, if (pic) "${Environment.DIRECTORY_PICTURES}/FILEXO" else "${Environment.DIRECTORY_DOWNLOADS}/FILEXO" + if (folder.isEmpty()) "" else "/$folder")
            v.put(MediaStore.MediaColumns.IS_PENDING, 1)
            val u = contentResolver.insert(if (pic) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw java.io.IOException("no place")
            try {
                (contentResolver.openOutputStream(u) ?: throw java.io.IOException("no place")).use { from.copyTo(it) }
            } catch (e: Exception) {
                contentResolver.delete(u, null, null) // لا نترك ملفاً ناقصاً
                throw e
            }
            v.clear()
            v.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(u, v, null, null)
            return
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(if (pic) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS), if (pic || folder.isEmpty()) "FILEXO" else "FILEXO/$folder").apply { mkdirs() }
        var to = File(dir, file)
        var k = 1
        while (to.exists()) to = File(dir, "${file.substringBeforeLast('.')} (${k++}).${file.substringAfterLast('.')}")
        to.outputStream().use { from.copyTo(it) }
        android.media.MediaScannerConnection.scanFile(this, arrayOf(to.path), arrayOf(mime), null)
    }

    private var sharing = false
    private var keeping: String? = null

    private fun fetchAndShare(path: String, name: String, cookie: String) {
        val dir = File(cacheDir, "share")
        val got = try {
            dir.deleteRecursively()
            dir.mkdirs()
            val to = File(dir, name.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_").takeLast(120).trimStart('.').ifEmpty { "file" })
            val c = java.net.URL(home.dropLast(1) + path).openConnection() as java.net.HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20000
            c.readTimeout = 60000
            c.setRequestProperty("cookie", cookie)
            try {
                if (c.responseCode != 200) null else { c.inputStream.use { i -> to.outputStream().use { i.copyTo(it) } }; to }
            } finally {
                c.disconnect()
            }
        } catch (e: java.io.IOException) {
            null
        }
        runOnUiThread {
            sharing = false
            if (isDestroyed) return@runOnUiThread
            if (got == null) return@runOnUiThread toast(R.string.save_failed)
            val uri = FileProvider.getUriForFile(this, "$packageName.camera", got)
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(got.extension.lowercase()) ?: "application/octet-stream"
            val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = android.content.ClipData.newRawUri(got.name, uri)
            startActivity(Intent.createChooser(i, null))
        }
    }

    /** ينقل الملف إلى المكان الذي اختاره. إذا انقطع النقل نحذف الملف الناقص */
    private fun keepAt(path: String, to: Uri, cookie: String) {
        val ok = try {
            val c = java.net.URL(home.dropLast(1) + path).openConnection() as java.net.HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20000
            c.readTimeout = 60000
            c.setRequestProperty("cookie", cookie)
            try {
                c.responseCode == 200 && contentResolver.openOutputStream(to, "w")?.use { o -> c.inputStream.use { it.copyTo(o) } } != null
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            false
        }
        if (!ok) try { android.provider.DocumentsContract.deleteDocument(contentResolver, to) } catch (e: Exception) { Log.w("FILEXO", "keep: ${e.javaClass.simpleName}") }
        runOnUiThread { sharing = false; if (!isDestroyed) toast(if (ok) R.string.kept else R.string.save_failed) }
    }

    private fun getUpdate() = try {
        updateFile.delete()
        val req = DownloadManager.Request(Uri.parse(home + "apk")).setTitle("FILEXO")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE).setDestinationUri(Uri.fromFile(updateFile))
        update = getSystemService(DownloadManager::class.java).enqueue(req)
        toast(R.string.updating)
    } catch (e: Exception) {
        updateState("fail")
    }

    private fun updateState(s: String) {
        update = -1L
        if (!isDestroyed) web.evaluateJavascript("dispatchEvent(new CustomEvent('fet-app',{detail:'$s'}))", null)
    }

    /** النظام نفسه يرفض أي ملف ليس بتوقيعنا، ونحن نتأكد قبله أنه تطبيقنا وأحدث من الموجود */
    @Suppress("DEPRECATION")
    private fun install(id: Long) {
        val uri = getSystemService(DownloadManager::class.java).getUriForDownloadedFile(id)
        val got = packageManager.getPackageArchiveInfo(updateFile.path, 0)
        if (uri == null || got == null || got.packageName != packageName || got.versionCode <= BuildConfig.VERSION_CODE) {
            toast(R.string.save_failed)
            return updateState("fail")
        }
        updateState("ready")
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            toast(R.string.no_app)
        }
    }

    /** صوت الجوال للقراءة: المتصفح داخل التطبيقات لا يملك صوتاً. الجمل تُصف في محرك الصوت مسبقاً، فلا ينقطع الكلام بينها */
    private val voice = object {
        private var tts: TextToSpeech? = null
        @Volatile private var ready: Boolean? = null
        private val next = mutableListOf<() -> Unit>()
        private var last = ""
        private val sound get() = getSystemService(AudioManager::class.java)
        private var focus = false
        private val onFocus = AudioManager.OnAudioFocusChangeListener { if (it < 0) { quiet(); tell("0", "pause") } } // مكالمة أو مقطع ثانٍ

        private fun tell(id: String, state: String) = runOnUiThread {
            if (!isDestroyed && Regex("[0-9.eE-]{1,40}").matches(id)) web.evaluateJavascript("dispatchEvent(new CustomEvent('fet-voice',{detail:{id:'$id',state:'$state'}}))", null)
        }

        private fun whenReady(go: () -> Unit) {
            if (tts != null && ready != null) return go()
            next += go
            if (tts == null) tts = TextToSpeech(this@MainActivity) { status ->
                runOnUiThread {
                    ready = status == TextToSpeech.SUCCESS
                    tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String) { tell(id, "start") }
                        override fun onDone(id: String) { tell(id, "done"); if (id == last) runOnUiThread { release() } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String) { tell(id, "error") }
                    })
                    next.toList().also { next.clear() }.forEach { it() }
                }
            }
        }

        private fun fits(v: Voice, lang: String) = v.locale.isO3Language == Locale.forLanguageTag(lang).isO3Language
        private fun here(v: Voice) = v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
        private fun all(lang: String): List<Voice> = try {
            (tts?.voices ?: emptySet()).filter { fits(it, lang) && here(it) }
                .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.locale.country != Locale.forLanguageTag(lang).country }, { -it.quality }, { it.name }))
        } catch (e: Exception) { emptyList() } // بعض محركات الصوت لا تعطي قائمة

        private fun choose(lang: String, name: String): Boolean {
            val t = tts ?: return false
            if (ready != true) return false
            val list = all(lang)
            val v = list.find { it.name == name } ?: if (name.isEmpty()) list.firstOrNull { !it.isNetworkConnectionRequired } else null
            if (v != null && t.setVoice(v) == TextToSpeech.SUCCESS) return true
            return t.setLanguage(Locale.forLanguageTag(lang)) >= TextToSpeech.LANG_AVAILABLE
        }

        @Suppress("DEPRECATION")
        private fun hold() { if (!focus) focus = sound.requestAudioFocus(onFocus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }

        @Suppress("DEPRECATION")
        private fun release() { if (focus) { focus = false; sound.abandonAudioFocus(onFocus) } }

        private fun quiet() { next.clear(); last = ""; tts?.stop(); release() }

        /** يضيف جملة بعد التي قبلها، وgap سكوت قصير قبلها بالملي ثانية */
        @JavascriptInterface
        fun queue(id: String, text: String, lang: String, rate: Float, name: String, gap: Int) = runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            whenReady {
                val t = tts
                if (t == null || !choose(lang, name)) return@whenReady tell(id, "none")
                hold()
                last = id
                t.setSpeechRate(rate.coerceIn(0.5f, 2f))
                if (gap > 0) t.playSilentUtterance(gap.coerceAtMost(3000).toLong(), TextToSpeech.QUEUE_ADD, "gap")
                if (t.speak(text.take(3000), TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) tell(id, "error")
            }
        }

        /** نسخة الموقع القديمة: جملة واحدة في كل مرة */
        @JavascriptInterface
        fun speak(id: String, text: String, lang: String, rate: Float) = queue(id, text, lang, rate, "", 0)

        /** أصوات اللغة الموجودة في الجوال. فارغ: المحرك لم يجهز بعد، ويصل حدث voices عندما يجهز */
        @JavascriptInterface
        fun voices(lang: String): String {
            if (ready == null) { runOnUiThread { if (!isDestroyed) whenReady { tell("0", "voices") } }; return "" }
            return JSONArray(all(lang).take(40).map { JSONObject().put("name", it.name).put("net", it.isNetworkConnectionRequired).put("land", it.locale.country) }).toString()
        }

        /** صفحة النظام لتنزيل أصوات أكثر */
        @JavascriptInterface
        fun more() = runOnUiThread {
            try { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) } catch (e: Exception) { toast(R.string.no_app) }
        }

        @JavascriptInterface
        fun volume() = sound.run { getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

        /** بطلب المستخدم فقط: يرفع الصوت إلى أكثر من النصف */
        @JavascriptInterface
        fun louder() = runOnUiThread { sound.setStreamVolume(AudioManager.STREAM_MUSIC, sound.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * 2 / 3, AudioManager.FLAG_SHOW_UI) }

        @JavascriptInterface
        fun stop() = runOnUiThread { quiet() }

        fun close() { quiet(); tts?.shutdown(); tts = null; ready = null }
    }

    private fun client() = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
            if (ours(r.url)) return false
            if (r.url.scheme in setOf("https", "otpauth", "mailto")) try {
                startActivity(Intent(Intent.ACTION_VIEW, r.url))
            } catch (e: ActivityNotFoundException) {
                toast(R.string.no_app)
            }
            return true
        }

        override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = handOver(r)

        override fun onPageStarted(v: WebView, url: String, icon: android.graphics.Bitmap?) {
            if (ours(Uri.parse(url))) cut = false
        }

        override fun onPageFinished(v: WebView, url: String) {
            tell()
        }

        override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
            if (!r.isForMainFrame) return
            cut = true
            Log.w("FILEXO", "page did not load: ${e.errorCode} ${e.description}")
            v.loadDataWithBaseURL(null, offline(), "text/html", "utf-8", null)
        }

        /** إذا أوقف النظام محرك العرض لقلة الذاكرة نفتح صفحة جديدة بدل إغلاق التطبيق */
        @android.annotation.TargetApi(26)
        override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
            val url = v.url?.takeIf { ours(Uri.parse(it)) } ?: home
            frame.removeView(v)
            v.destroy()
            make()
            web.loadUrl(url)
            return true
        }
    }

    private fun chrome() = object : WebChromeClient() {
        override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
            picking?.onReceiveValue(null)
            picking = cb
            photo = null
            if (p.isCaptureEnabled && camera()) return true
            val many = p.mode == FileChooserParams.MODE_OPEN_MULTIPLE
            if ("image/*" in p.acceptTypes && album(many)) return true
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many)
            if (p.acceptTypes.isNotEmpty() && p.acceptTypes.all { it.startsWith("image/") || it in PICS }) i.setType("image/*")
            return start(i)
        }
    }

    /** ألبوم الصور في الجوال: منتقي أندرويد الجديد إن وُجد، وإلا تطبيق المعرض. لا يحتاج أي صلاحية */
    private fun album(many: Boolean): Boolean {
        val old = Intent(Intent.ACTION_PICK).setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many)
        val new = if (Build.VERSION.SDK_INT < 33) null else Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*").apply { if (many) putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, minOf(30, MediaStore.getPickImagesMaxLimit())) }
        for (i in listOfNotNull(new, old)) try {
            startActivityForResult(i, PICK)
            return true
        } catch (e: ActivityNotFoundException) { // نجرب الطريقة التالية
        }
        return false
    }

    private fun start(i: Intent) = try {
        startActivityForResult(i, PICK)
        true
    } catch (e: ActivityNotFoundException) {
        picking = null
        false
    }

    /** صورة من الكاميرا إلى ملف مؤقت داخل التطبيق، فلا تبقى في معرض الصور */
    private fun camera(): Boolean {
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        val to = FileProvider.getUriForFile(this, "$packageName.camera", File(dir, "${UUID.randomUUID()}.jpg"))
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, to)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return try {
            startActivityForResult(i, SHOOT)
            photo = to
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    // --- ملفات من تطبيقات أخرى ---
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (stop) return
        page(i)?.let { web.evaluateJavascript("location.hash='$it'", null) }
        take(i)
        tell()
    }

    /** ضغطة على الإشعار تفتح شاشته: رد الدعم مثلاً */
    private fun page(i: Intent?): String? = i?.getStringExtra("to")?.takeIf { Regex("[a-z]{2,12}(/[a-z]{2,12})?").matches(it) }?.let { "#/$it" }

    @Suppress("DEPRECATION")
    private fun take(i: Intent?) {
        val got: List<Uri?> = when (i?.action) {
            Intent.ACTION_VIEW -> listOf(i.data)
            Intent.ACTION_SEND -> listOf(i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
            else -> return
        }
        // محتوى النظام فقط، ولا نقبل روابط إلى ملفات تطبيقنا نفسه
        val ok = got.filterNotNull().filter { it.scheme == "content" && it.authority?.substringAfter('@')?.startsWith(packageName) == false }.take(30)
        if (ok.isNotEmpty()) given = UUID.randomUUID().toString() to ok
    }

    private fun tell() {
        val (key, list) = given ?: return
        if (!ours(Uri.parse(web.url ?: return))) return
        web.evaluateJavascript("(window.fetNative=['$key',${list.size}],dispatchEvent(new Event('fet-native')))", null)
    }

    private fun handOver(r: WebResourceRequest): WebResourceResponse? {
        if (!ours(r.url) || r.url.pathSegments.firstOrNull() != "native-file") return null
        val part = r.url.pathSegments
        val now = given
        val u = if (r.method == "GET" && now != null && part.size == 3 && part[1] == now.first) now.second.getOrNull(part[2].toIntOrNull() ?: -1) else null
        if (u == null) return missing()
        return try {
            val data = contentResolver.openInputStream(u) ?: return missing()
            val head = mapOf("x-name" to Uri.encode(nameOf(u)), "cache-control" to "no-store", "x-content-type-options" to "nosniff")
            Log.i("FILEXO", "shared file handed to the page")
            WebResourceResponse("application/octet-stream", null, 200, "OK", head, data)
        } catch (e: Exception) { // ملف حُذف أو انتهى الإذن
            Log.w("FILEXO", "shared file not readable: ${e.javaClass.simpleName}")
            missing()
        }
    }

    private fun missing() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun nameOf(u: Uri): String {
        val name = try {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) {
            null
        } ?: "file"
        if (name.substringAfterLast('.', "").length in 2..4) return name
        val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(contentResolver.getType(u)) ?: return name
        return "$name.$ext"
    }

    // --- التنزيل ---
    private fun download() {
        val (url, disposition, mime) = waiting ?: return
        waiting = null
        val name = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(disposition)?.let { Uri.decode(it.groupValues[1]) } ?: URLUtil.guessFileName(url, disposition, mime)
        try {
            val req = DownloadManager.Request(Uri.parse(url)).setMimeType(mime).setTitle(name)
                .addRequestHeader("cookie", CookieManager.getInstance().getCookie(url) ?: "")
                .addRequestHeader("user-agent", web.settings.userAgentString)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name.replace(Regex("[/\\\\:*?\"<>|]"), "_"))
            saving += getSystemService(DownloadManager::class.java).enqueue(req)
            toast(R.string.saving)
        } catch (e: Exception) { // مدير التنزيل موقوف في الجوال
            toast(R.string.save_failed)
        }
    }

    private fun finished(id: Long) {
        val dm = getSystemService(DownloadManager::class.java)
        val uri = dm.getUriForDownloadedFile(id) ?: return toast(R.string.save_failed)
        if (isFinishing || isDestroyed) return
        val mime = dm.getMimeTypeForDownloadedFile(id) ?: "*/*"
        fun go(i: Intent) = try {
            startActivity(Intent.createChooser(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        } catch (e: ActivityNotFoundException) {
            toast(R.string.no_app)
        }
        AlertDialog.Builder(this).setTitle(R.string.saved).setMessage(nameOf(uri))
            .setPositiveButton(R.string.open) { _, _ -> go(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)) }
            .setNeutralButton(R.string.share) { _, _ -> go(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)) }
            .setNegativeButton(R.string.close, null).show()
    }

    private fun toast(s: Int) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun offline() = "<title>FILEXO</title><meta name=viewport content='width=device-width'><body dir=auto style='font:18px sans-serif;text-align:center;padding:35% 20px;background:#F7F9FD;color:#17213D'>" +
        "<p>${getString(R.string.offline)}</p><p><a style='display:inline-block;background:#7A3CF0;color:#fff;padding:14px 30px;border-radius:14px;text-decoration:none' href='$home'>${getString(R.string.retry)}</a></p>"

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, g: IntArray) {
        if (code == PUSH) return address()
        if (code == ALBUM) {
            if (g.firstOrNull() == PackageManager.PERMISSION_GRANTED) return unpack()
            unpacking = null
            toast(R.string.need_storage)
            return web.evaluateJavascript("dispatchEvent(new CustomEvent('fet-saved',{detail:0}))", null)
        }
        if (code != SAVE) return
        if (g.firstOrNull() == PackageManager.PERMISSION_GRANTED) return download()
        waiting = null
        toast(R.string.need_storage)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == KEEP) {
            val path = keeping
            val to = data?.data
            keeping = null
            if (result != RESULT_OK || path == null || to?.scheme != "content") return
            sharing = true
            val c = CookieManager.getInstance().getCookie(home) ?: ""
            Thread { keepAt(path, to, c) }.start()
            return
        }
        if (code != PICK && code != SHOOT) return
        val clip = data?.clipData
        val got = when {
            result != RESULT_OK -> null
            code == SHOOT -> photo?.let { arrayOf(it) }
            clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
            else -> data?.data?.let { arrayOf(it) }
        }
        // لا نقبل إلا ملفات اختارها المستخدم عبر النظام
        picking?.onReceiveValue(got?.filter { it.scheme == "content" }?.toTypedArray())
        picking = null
        photo = null
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        web.saveState(out)
        out.putString("keeping", keeping)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        unregisterReceiver(done)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(net)
        voice.close()
        web.destroy()
        super.onDestroy()
    }

    private companion object {
        /** بصمة شهادة توقيعنا العامة، وليست سراً */
        const val OURS = "bcc9927ec165b4bde15bd0bd9f80111b7acc3e2f14b286cb913f188e92442cc5"
        const val PICK = 1
        const val SAVE = 2
        const val SHOOT = 3
        const val PUSH = 4
        const val ALBUM = 5
        const val KEEP = 6
        val PICS = setOf(".png", ".jpg", ".jpeg", ".webp")
        const val CHANNEL = "done"
        const val NOTIFY = "android.permission.POST_NOTIFICATIONS"
        const val STORAGE = "android.permission.WRITE_EXTERNAL_STORAGE"
    }
}
