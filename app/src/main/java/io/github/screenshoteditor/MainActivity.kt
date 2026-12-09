package io.github.screenshoteditor

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    val state = EditorState()
    var busy = false
        private set

    fun open(uri: Uri) {
        viewModelScope.launch {
            state.loading = true
            try {
                val loaded = withContext(Dispatchers.IO) { ImageIO.load(getApplication(), uri) }
                state.open(loaded)
            } catch (e: Exception) {
                state.message = "Couldn't open that image"
            } finally {
                state.loading = false
            }
        }
    }

    /** Flattens the current edit off the main thread and hands the result to [block]. */
    private fun export(fail: String, block: suspend (android.graphics.Bitmap) -> Unit) {
        val doc = state.doc ?: return
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                val flat = withContext(Dispatchers.Default) { Render.flatten(doc) }
                block(flat)
            } catch (e: Exception) {
                state.message = fail
            } finally {
                busy = false
            }
        }
    }

    fun save() = export("Couldn't save the image") { bmp ->
        withContext(Dispatchers.IO) { ImageIO.saveToGallery(getApplication(), bmp, state.format) }
        state.dirty = false
        state.message = "Saved to Pictures/${ImageIO.ALBUM}"
    }

    fun share(start: (Intent) -> Unit) = export("Couldn't share the image") { bmp ->
        val uri = withContext(Dispatchers.IO) { ImageIO.cacheForSharing(getApplication(), bmp, state.format) }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = state.format.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        start(Intent.createChooser(send, null))
    }

    fun copy() = export("Couldn't copy the image") { bmp ->
        val app = getApplication<Application>()
        val uri = withContext(Dispatchers.IO) { ImageIO.cacheForSharing(app, bmp, state.format) }
        val cm = app.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newUri(app.contentResolver, "Edited image", uri))
        // Android 13+ shows its own confirmation for clipboard copies.
        if (Build.VERSION.SDK_INT < 33) state.message = "Copied"
    }
}

class MainActivity : ComponentActivity() {
    private val vm: EditorViewModel by viewModels()

    private val picker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.open(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ImageIO.cleanCache(applicationContext)
        if (savedInstanceState == null) handle(intent)
        setContent {
            AppTheme {
                EditorScreen(
                    state = vm.state,
                    onPick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onSave = vm::save,
                    onShare = { vm.share { startActivity(it) } },
                    onCopy = vm::copy,
                    onClose = { finish() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        val uri: Uri? = when (i?.action) {
            Intent.ACTION_SEND ->
                i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: i.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            Intent.ACTION_EDIT, Intent.ACTION_VIEW -> i.data
            else -> null
        }
        if (uri != null) vm.open(uri)
        else if (i?.action == Intent.ACTION_SEND) Toast.makeText(this, "No image was shared", Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    MaterialTheme(colorScheme = scheme, content = content)
}
