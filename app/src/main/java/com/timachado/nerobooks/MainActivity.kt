package com.timachado.nerobooks

import android.os.Bundle
import android.net.Uri
import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.widget.ImageView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("library", MODE_PRIVATE)
        setContent {
            var books by remember { mutableStateOf(prefs.getStringSet("books", emptySet())!!.toList().sorted()) }
            var selected by remember { mutableStateOf<String?>(null) }
            var error by remember { mutableStateOf("") }
            var theme by remember { mutableStateOf(prefs.getString("theme", "Escuro") ?: "Escuro") }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        books = (books + uri.toString()).distinct().sorted()
                        prefs.edit().putStringSet("books", books.toSet()).apply()
                        error = ""
                    } catch (e: Exception) { error = "Não foi possível importar o arquivo." }
                }
            }
            MaterialTheme(colorScheme = when(theme) {
                "Claro" -> lightColorScheme(primary = Color(0xFF795B00))
                "Sépia" -> lightColorScheme(primary = Color(0xFF795B00), background = Color(0xFFF2E9D6), surface = Color(0xFFF2E9D6), onSurface = Color(0xFF392D20))
                "AMOLED" -> darkColorScheme(primary = Color(0xFFD4AF37), background = Color.Black, surface = Color.Black)
                else -> darkColorScheme(primary = Color(0xFFD4AF37), background = Color(0xFF0D0D0F), surface = Color(0xFF171719))
            }) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
                        Text("NERO BOOKS", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { menu = true }) { Text("Tema: $theme") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                listOf("Claro", "Escuro", "AMOLED", "Sépia").forEach { option ->
                                    DropdownMenuItem(text = { Text(option) }, onClick = { theme = option; prefs.edit().putString("theme", option).apply(); menu = false })
                                }
                            }
                        }
                        if (selected == null) {
                            Text("Sua biblioteca, seu universo.")
                            Button(onClick = { picker.launch(arrayOf("application/pdf", "application/epub+zip")) }) { Text("Importar livro") }
                            if (error.isNotEmpty()) Text(error)
                            if (books.isEmpty()) Text("Sua biblioteca está vazia.")
                            LazyColumn { items(books) { book ->
                                TextButton(onClick = { selected = book }) { Text(displayName(Uri.parse(book))) }
                            } }
                        } else {
                            TextButton(onClick = { selected = null }) { Text("Voltar à biblioteca") }
                            val uri = Uri.parse(selected)
                            if (contentResolver.getType(uri) == "application/pdf" || displayName(uri).endsWith(".pdf", true)) {
                                PdfView(uri)
                            } else { EpubView(uri) }
                        }
                    }
                }
            }
        }
    }
    private fun displayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "Livro"
    }.getOrDefault("Livro")

    @Composable private fun PdfView(uri: Uri) {
        val prefs = getSharedPreferences("progress", MODE_PRIVATE)
        var page by remember(uri) { mutableIntStateOf(prefs.getInt(uri.toString(), 0)) }
        var count by remember(uri) { mutableIntStateOf(0) }
        var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
        var error by remember(uri) { mutableStateOf("") }
        LaunchedEffect(uri, page) {
            bitmap = null
            try {
                val result = withContext(Dispatchers.IO) {
                    val fd = contentResolver.openFileDescriptor(uri, "r") ?: error("Arquivo indisponível")
                    val renderer = try { PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
                    renderer.use { r ->
                        val index = page.coerceIn(0, r.pageCount - 1)
                        r.openPage(index).use { p ->
                            val scale = minOf(1600f / p.width, 2000f / p.height, 2f)
                            val b = Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                            b.eraseColor(android.graphics.Color.WHITE)
                            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            Triple(b, r.pageCount, index)
                        }
                    }
                }
                bitmap = result.first
                count = result.second
                prefs.edit().putInt(uri.toString(), result.third).apply()
                if (page != result.third) page = result.third
                error = ""
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = "Não foi possível abrir este PDF." }
        }
        if (error.isNotEmpty()) Text(error)
        AndroidView(factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } }, update = { it.setImageBitmap(bitmap) }, modifier = Modifier.fillMaxWidth().weightForReader())
        Row {
            Button(enabled = page > 0, onClick = { page-- }) { Text("Anterior") }
            Text(" ${page + 1} / $count ", modifier = Modifier.padding(8.dp))
            Button(enabled = page + 1 < count, onClick = { page++ }) { Text("Próxima") }
        }
    }
    @Composable private fun EpubView(uri: Uri) {
        val prefs = getSharedPreferences("epub_progress", MODE_PRIVATE)
        var chapters by remember(uri) { mutableStateOf<List<String>>(emptyList()) }
        var chapter by remember(uri) { mutableIntStateOf(prefs.getInt(uri.toString(), 0)) }
        var failure by remember(uri) { mutableStateOf(false) }
        LaunchedEffect(uri) {
            try {
                chapters = withContext(Dispatchers.IO) { EpubReader.read(this@MainActivity, uri) }
                chapter = chapter.coerceIn(0, chapters.lastIndex)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { failure = true }
        }
        if (failure) Text("EPUB inválido, protegido ou não suportado.")
        else if (chapters.isEmpty()) CircularProgressIndicator()
        else {
            LaunchedEffect(chapter) { prefs.edit().putInt(uri.toString(), chapter).apply() }
            key(chapter) {
                LazyColumn(Modifier.height(420.dp)) { item { Text(chapters[chapter], style = MaterialTheme.typography.bodyLarge) } }
            }
            Row {
                Button(enabled = chapter > 0, onClick = { chapter-- }) { Text("Anterior") }
                Text(" ${chapter + 1} / ${chapters.size} ", modifier = Modifier.padding(8.dp))
                Button(enabled = chapter < chapters.lastIndex, onClick = { chapter++ }) { Text("Próximo") }
            }
        }
    }
    private fun Modifier.weightForReader(): Modifier = this.height(420.dp)
}
