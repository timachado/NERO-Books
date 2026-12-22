package com.timachado.nerobooks

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import android.text.StaticLayout
import android.text.TextPaint
import android.text.Layout
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import android.os.Bundle
import android.net.Uri
import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.sp
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.runtime.saveable.rememberSaveable

class MainActivity : ComponentActivity() {
    private val coverCache = object : android.util.LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private fun detectFormat(uri: Uri): String {
        contentResolver.openInputStream(uri)?.use { stream ->
            val header = ByteArray(1024)
            var size = 0
            while (size < header.size) {
                val n = stream.read(header, size, header.size - size)
                if (n <= 0) break
                size += n
            }
            if (String(header, 0, size, Charsets.ISO_8859_1).contains("%PDF-")) return "PDF"
            if (size >= 4 && header[0] == 80.toByte() && header[1] == 75.toByte() && header[2] == 3.toByte() && header[3] == 4.toByte()) return "EPUB"
        }
        return "UNKNOWN"
    }
    private fun loadCover(book: String): Bitmap? {
        coverCache.get(book)?.let { return it }
        val uri = Uri.parse(book)
        val bitmap = when (detectFormat(uri)) { "PDF" -> pdfCover(uri); "EPUB" -> EpubReader.cover(this, uri); else -> null }
        bitmap?.let { coverCache.put(book, it) }
        return bitmap
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("library", MODE_PRIVATE)
        setContent {
            var books by remember { mutableStateOf(prefs.getStringSet("books", emptySet())!!.toList().sorted()) }
            var selected by remember { mutableStateOf<String?>(null) }
            var immersive by remember { mutableStateOf(false) }
            LaunchedEffect(selected) { if (selected == null) immersive = false }
            DisposableEffect(immersive) {
                val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                if (immersive) {
                    controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                } else controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                onDispose { controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
            }
            var search by remember { mutableStateOf("") }
            var favorites by remember { mutableStateOf(prefs.getStringSet("favorites", emptySet())!!.toSet()) }
            var metadata by remember { mutableStateOf<Map<String, LibraryBook>>(emptyMap()) }
            LaunchedEffect(books, favorites) {
                try {
                    metadata = withContext(Dispatchers.IO) {
                        val dao = LibraryDatabase.get(this@MainActivity).library()
                        val existing = dao.all().associateBy { it.uri }
                        val entries = books.map { book ->
                            val uri = Uri.parse(book)
                            val old = existing[book]
                            val name = displayName(uri)
                            val format = runCatching { detectFormat(uri) }.getOrDefault("UNKNOWN")
                            LibraryBook(book, name.substringBeforeLast("."), format, old?.author, book in favorites)
                        }
                        dao.upsert(entries)
                        entries.associateBy { it.uri }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { android.util.Log.w("NeroLibrary", "Metadata index unavailable", e) }
            }
            var onlyFavorites by rememberSaveable { mutableStateOf(false) }
            var splash by rememberSaveable { mutableStateOf(true) }
            var splashVisible by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { splashVisible = true; delay(850); splash = false }
            val splashAlpha by animateFloatAsState(if (splashVisible) 1f else 0f, tween(450), label = "splashAlpha")
            val splashScale by animateFloatAsState(if (splashVisible) 1f else 0.85f, tween(450), label = "splashScale")
            var lastRead by remember { mutableStateOf(prefs.getString("last_read", null)) }
            LaunchedEffect(selected) { selected?.let { lastRead = it; prefs.edit().putString("last_read", it).apply() } }
            BackHandler(enabled = selected != null) { if (immersive) immersive = false else selected = null }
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
                    if (splash) {
                        Surface(Modifier.fillMaxSize(), color = Color(0xFF0D0D0F)) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.alpha(splashAlpha).scale(splashScale)) {
                                    Image(painterResource(R.drawable.nero_mark), "NERO Books", Modifier.size(132.dp))
                                    Row { Text("NERO ", color = Color(0xFFC0C0C0), fontSize = 30.sp, fontWeight = FontWeight.Bold); Text("BOOKS", color = Color(0xFFD4AF37), fontSize = 30.sp, fontWeight = FontWeight.Bold) }
                                    Text("Sua biblioteca, seu universo.", color = Color(0xFFF2E9D6))
                                }
                            }
                        }
                    } else Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
                        if (!immersive) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(painterResource(R.drawable.nero_mark), contentDescription = null, modifier = Modifier.size(52.dp))
                            Column(Modifier.weight(1f)) {
                                Text("NERO BOOKS", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                Text("Sua biblioteca, seu universo.", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { menu = true }) { Text("Tema: $theme") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                listOf("Claro", "Escuro", "AMOLED", "Sépia").forEach { option ->
                                    DropdownMenuItem(text = { Text(option) }, onClick = { theme = option; prefs.edit().putString("theme", option).apply(); menu = false })
                                }
                            }
                        }
                        }
                        if (selected == null) {
                            Spacer(Modifier.height(12.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(if (onlyFavorites) "Meus favoritos" else "Minha biblioteca", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                    Text("${if (onlyFavorites) favorites.count { it in books } else books.size} livros", style = MaterialTheme.typography.bodySmall)
                                }
                                Button(onClick = { picker.launch(arrayOf("application/pdf", "application/epub+zip")) }) { Text("+ Importar") }
                            }
                            Spacer(Modifier.height(16.dp))
                            OutlinedTextField(value = search, onValueChange = { search = it }, placeholder = { Text("Buscar na biblioteca") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                            Spacer(Modifier.height(16.dp))
                            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                            if (books.isEmpty()) {
                                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                                        Image(painterResource(R.drawable.nero_mark), null, Modifier.size(112.dp))
                                        Text("Sua próxima história começa aqui", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                                        Spacer(Modifier.height(8.dp))
                                        Text("Adicione seus livros PDF e EPUB para ler mesmo sem internet.", textAlign = TextAlign.Center)
                                        Spacer(Modifier.height(20.dp))
                                        OutlinedButton(onClick = { picker.launch(arrayOf("application/pdf", "application/epub+zip")) }) { Text("Adicionar primeiro livro") }
                                    }
                                }
                            } else {
                                lastRead?.takeIf { it in books }?.let { recent ->
                                    OutlinedButton(onClick = { selected = recent }, modifier = Modifier.fillMaxWidth()) { Text("Continue lendo: " + displayName(Uri.parse(recent)), maxLines = 1) }
                                }
                                val visible = books.filter { (!onlyFavorites || it in favorites) && (metadata[it]?.title ?: displayName(Uri.parse(it))).contains(search, ignoreCase = true) }
                                if (visible.isEmpty()) Text(if (onlyFavorites && search.isBlank()) "Nenhum favorito ainda." else "Nenhum livro encontrado.")
                                LazyVerticalGrid(columns = GridCells.Adaptive(144.dp), modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    items(visible, key = { it }) { book ->
                                        val name = displayName(Uri.parse(book))
                                        Card(onClick = { selected = book }, shape = RoundedCornerShape(16.dp)) {
                                            Column(Modifier.padding(12.dp)) {
                                                Surface(Modifier.fillMaxWidth().aspectRatio(0.78f), color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(8.dp)) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        var cover by remember(book) { mutableStateOf<Bitmap?>(null) }
                                                        LaunchedEffect(book) {
                                                            val loaded = withContext(Dispatchers.IO) { runCatching { loadCover(book) }.getOrNull() }
                                                            cover = loaded
                                                        }
                                                        val image = cover
                                                        if (image != null) Image(image.asImageBitmap(), "Capa do livro", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                                                        else Image(painterResource(R.drawable.nero_mark), null, Modifier.size(76.dp))
                                                    }
                                                }
                                                Spacer(Modifier.height(8.dp))
                                                Text(metadata[book]?.title ?: name.substringBeforeLast("."), maxLines = 2, fontWeight = FontWeight.Medium)
                                                Text(metadata[book]?.format ?: if (name.endsWith(".pdf", true)) "PDF" else "EPUB", style = MaterialTheme.typography.labelSmall)
                                                TextButton(onClick = {
                                                    favorites = if (book in favorites) favorites - book else favorites + book
                                                    prefs.edit().putStringSet("favorites", favorites).apply()
                                                }) { Text(if (book in favorites) "★ Favorito" else "☆ Favoritar") }
                                            }
                                        }
                                    }
                                }
                            }
                            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                                NavigationBarItem(selected = !onlyFavorites, onClick = { onlyFavorites = false }, icon = { Text("▤", fontSize = 24.sp) }, label = { Text("Biblioteca") })
                                NavigationBarItem(selected = onlyFavorites, onClick = { onlyFavorites = true }, icon = { Text("★", fontSize = 24.sp) }, label = { Text("Favoritos") })
                                NavigationBarItem(selected = false, onClick = { picker.launch(arrayOf("application/pdf", "application/epub+zip")) }, icon = { Text("+", fontSize = 26.sp) }, label = { Text("Importar") })
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { selected = null }) { Text("Voltar") }
                                TextButton(onClick = { immersive = !immersive }) { Text(if (immersive) "Sair da tela cheia" else "Tela cheia") }
                            }
                            val uri = Uri.parse(selected)
                            var format by remember(uri) { mutableStateOf<String?>(null) }
                            LaunchedEffect(uri) {
                                format = withContext(Dispatchers.IO) {
                                    try { detectFormat(uri) }
                                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                    catch (e: SecurityException) { "PERMISSION" }
                                    catch (e: Exception) { "UNREADABLE" }
                                }
                            }
                            when (format) {
                                "PDF" -> Column(Modifier.weight(1f)) { PdfView(uri) }
                                "EPUB" -> Column(Modifier.weight(1f)) { EpubView(uri) }
                                "PERMISSION" -> Text("Sem permissão para ler o arquivo. Importe novamente.")
                                "UNREADABLE" -> Text("Não foi possível acessar o arquivo.")
                                "UNKNOWN" -> Text("Formato não reconhecido. Selecione um PDF ou EPUB válido.")
                                else -> CircularProgressIndicator()
                            }
                        }
                    }
                }
            }
        }
    }
    private fun pdfCover(uri: Uri): Bitmap? = runCatching {
        if (detectFormat(uri) != "PDF") return null
        val fd = contentResolver.openFileDescriptor(uri, "r") ?: return null
        val renderer = try { PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
        renderer.use { r ->
            if (r.pageCount == 0) return null
            r.openPage(0).use { p ->
                val scale = minOf(320f / p.width, 420f / p.height)
                Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(android.graphics.Color.WHITE)
                    p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }.getOrNull()
    private fun displayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "Livro"
    }.getOrDefault("Livro")

    @Composable private fun BookmarkControls(uri: Uri, index: Int, count: Int, onJump: (Int) -> Unit) {
        val prefs = getSharedPreferences("bookmarks", MODE_PRIVATE)
        var marks by remember(uri) { mutableStateOf(prefs.getStringSet(uri.toString(), emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()) }
        var expanded by remember(uri) { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = count > 0, onClick = {
                marks = if (index in marks) marks - index else marks + index
                prefs.edit().putStringSet(uri.toString(), marks.map { it.toString() }.toSet()).apply()
            }) { Text(if (index in marks) "Remover marcador" else "Marcar leitura") }
            Box {
                TextButton(enabled = marks.any { it in 0 until count }, onClick = { expanded = true }) { Text("Marcadores (${marks.size})") }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    marks.filter { it in 0 until count }.sorted().forEach { mark ->
                        DropdownMenuItem(text = { Text("Posição ${mark + 1}") }, onClick = { expanded = false; onJump(mark) })
                    }
                }
            }
        }
    }

    @Composable private fun PositionPicker(index: Int, count: Int, label: String, onJump: (Int) -> Unit) {
        var open by remember { mutableStateOf(false) }
        var input by remember { mutableStateOf("") }
        TextButton(enabled = count > 0, onClick = { input = (index + 1).toString(); open = true }) {
            Text("${index + 1} / $count")
        }
        if (open) AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Ir para $label") },
            text = {
                Column {
                    OutlinedTextField(value = input, onValueChange = { input = it.filter(Char::isDigit).take(9) },
                        label = { Text("$label (1–$count)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    if (label == "capítulo") LazyColumn(Modifier.heightIn(max = 220.dp)) {
                        items(count) { i -> TextButton(onClick = { onJump(i); open = false }) { Text("Capítulo ${i + 1}") } }
                    }
                }
            },
            confirmButton = { TextButton(enabled = input.toIntOrNull()?.let { it in 1..count } == true,
                onClick = { onJump(input.toInt() - 1); open = false }) { Text("Ir") } },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancelar") } }
        )
    }

    @Composable private fun TurningPage(index: Int, count: Int, onJump: (Int) -> Unit, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
        var drag by remember(index) { mutableFloatStateOf(0f) }
        val settle = remember(index) { Animatable(0f) }
        val scope = rememberCoroutineScope()
        var busy by remember(index) { mutableStateOf(false) }
        val jump by rememberUpdatedState(onJump)
        val background = MaterialTheme.colorScheme.surface
        Box(modifier.background(background).pointerInput(index, count) {
            detectHorizontalDragGestures(
                onDragStart = { if (!busy) drag = 0f },
                onHorizontalDrag = { change, amount ->
                    if (!busy) {
                        change.consume()
                        val next = drag + amount / size.width.coerceAtLeast(1)
                        drag = next.coerceIn(if (index + 1 < count) -1f else 0f, if (index > 0) 1f else 0f)
                    }
                },
                onDragCancel = { if (!busy) drag = 0f },
                onDragEnd = {
                    if (!busy) {
                        val target = if (drag < -0.18f) index + 1 else if (drag > 0.18f) index - 1 else index
                        busy = true
                        scope.launch {
                            settle.snapTo(drag)
                            settle.animateTo(if (target == index) 0f else if (target > index) -1f else 1f, tween(220)) { drag = value }
                            if (target != index) jump(target)
                            drag = 0f
                            busy = false
                        }
                    }
                }
            )
        }) {
            val adjacent = if (drag < 0f) index + 1 else index - 1
            if (drag != 0f && adjacent in 0 until count) {
                Box(Modifier.fillMaxSize().background(background)) { content(adjacent) }
            }
            Box(Modifier.fillMaxSize().background(background).drawWithContent {
                val amount = kotlin.math.abs(drag).coerceIn(0f, 1f)
                if (amount < 0.001f) drawContent()
                else {
                    val w = size.width
                    val h = size.height
                    val forward = drag < 0f
                    val edge = if (forward) w * (1f - amount) else w * amount
                    val bend = minOf(w * 0.16f, w * amount, w * (1f - amount))
                    val sign = if (forward) 1f else -1f
                    val outer = if (forward) 0f else w
                    val front = Path().apply {
                        moveTo(outer, 0f); lineTo(edge, 0f)
                        quadraticBezierTo(edge + sign * bend, h * 0.5f, edge, h)
                        lineTo(outer, h); close()
                    }
                    clipPath(front) { this@drawWithContent.drawContent() }
                    val fold = Path().apply {
                        moveTo(edge, 0f)
                        quadraticBezierTo(edge + sign * bend, h * 0.5f, edge, h)
                        quadraticBezierTo(edge - sign * bend * 2f, h * 0.5f, edge, 0f)
                        close()
                    }
                    drawPath(fold, Brush.horizontalGradient(
                        listOf(background, Color.Gray.copy(alpha = 0.85f), background),
                        startX = edge - bend.coerceAtLeast(1f) * 2f,
                        endX = edge + bend.coerceAtLeast(1f) * 2f))
                }
            }) { content(index) }
        }
    }

    @Composable private fun ColumnScope.PdfView(uri: Uri) {
        val prefs = getSharedPreferences("progress", MODE_PRIVATE)
        var page by remember(uri) { mutableIntStateOf(prefs.getInt(uri.toString(), 0)) }
        var count by remember(uri) { mutableIntStateOf(0) }
        var bitmaps by remember(uri) { mutableStateOf<Map<Int, Bitmap>>(emptyMap()) }
        var error by remember(uri) { mutableStateOf("") }
        LaunchedEffect(uri, page) {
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
                bitmaps = bitmaps.filterKeys { kotlin.math.abs(it - result.third) <= 1 } + (result.third to result.first)
                count = result.second
                prefs.edit().putInt(uri.toString(), result.third).apply()
                if (page != result.third) page = result.third
                error = ""
                val neighbors = withContext(Dispatchers.IO) {
                    val fd = contentResolver.openFileDescriptor(uri, "r") ?: error("Arquivo indisponível")
                    val renderer = try { PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
                    renderer.use { r ->
                        listOf(result.third - 1, result.third + 1).filter { it in 0 until r.pageCount }.associateWith { i ->
                            r.openPage(i).use { p ->
                                val scale = minOf(1200f / p.width, 1600f / p.height, 2f)
                                Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
                                    it.eraseColor(android.graphics.Color.WHITE)
                                    p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                }
                            }
                        }
                    }
                }
                bitmaps = neighbors + (result.third to result.first)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { if (bitmaps[page] == null) error = "Não foi possível abrir este PDF." }
        }
        if (error.isNotEmpty()) Text(error)
        BookmarkControls(uri, page, count) { page = it }
        TurningPage(page, count, { page = it }, Modifier.fillMaxWidth().weight(1f)) { target ->
            val image = bitmaps[target]
            if (image != null) Image(image.asImageBitmap(), "Página do PDF", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            else if (error.isEmpty()) CircularProgressIndicator()
        }
        Row {
            Button(enabled = page > 0, onClick = { page-- }) { Text("Anterior") }
            PositionPicker(page, count, "página") { page = it }
            Button(enabled = page + 1 < count, onClick = { page++ }) { Text("Próxima") }
        }
    }
    private data class ReadingPage(val chapter: Int, val start: Int, val end: Int)

    private fun paginate(chapters: List<String>, width: Int, height: Int, textSize: Float): List<ReadingPage> {
        val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.textSize = textSize }
        val pages = ArrayList<ReadingPage>()
        chapters.forEachIndexed { chapter, text ->
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false)
                .setLineSpacing(0f, 1.5f).build()
            var line = 0
            while (line < layout.lineCount) {
                var end = line + 1
                while (end < layout.lineCount && layout.getLineBottom(end) - layout.getLineTop(line) <= height) end++
                pages.add(ReadingPage(chapter, layout.getLineStart(line), layout.getLineEnd(end - 1)))
                line = end
            }
        }
        return pages
    }

    @Composable private fun ColumnScope.EpubView(uri: Uri) {
        val prefs = getSharedPreferences("epub_progress", MODE_PRIVATE)
        var chapters by remember(uri) { mutableStateOf<List<String>>(emptyList()) }
        var chapter by remember(uri) { mutableIntStateOf(prefs.getInt(uri.toString(), 0)) }
        var failure by remember(uri) { mutableStateOf("") }
        var fontSize by remember { mutableIntStateOf(prefs.getInt("font_size", 18).coerceIn(12, 32)) }
        LaunchedEffect(uri) {
            try {
                chapters = withContext(Dispatchers.IO) { EpubReader.read(this@MainActivity, uri) }
                chapter = chapter.coerceIn(0, chapters.lastIndex)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: EpubReader.FormatException) { failure = e.message ?: "Formato EPUB não suportado." }
            catch (e: SecurityException) { failure = "Sem permissão para abrir o arquivo. Importe-o novamente." }
            catch (e: java.io.IOException) { failure = "Não foi possível ler o arquivo EPUB." }
            catch (e: Exception) { android.util.Log.w("NeroEpub", "EPUB parsing failed", e); failure = "Falha na estrutura interna do EPUB." }
        }
        if (failure.isNotEmpty()) Text(failure)
        else if (chapters.isEmpty()) CircularProgressIndicator()
        else {

            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { fontSize = (fontSize - 2).coerceAtLeast(12); prefs.edit().putInt("font_size", fontSize).apply() }) { Text("A−") }
                Text("$fontSize sp")
                TextButton(onClick = { fontSize = (fontSize + 2).coerceAtMost(32); prefs.edit().putInt("font_size", fontSize).apply() }) { Text("A+") }
            }
            var offset by remember(uri) { mutableIntStateOf(prefs.getInt(uri.toString() + ":offset", 0)) }
            var pages by remember(uri) { mutableStateOf<List<ReadingPage>>(emptyList()) }
            var pageIndex by remember(uri) { mutableIntStateOf(0) }
            fun goTo(index: Int) {
                val p = pages.getOrNull(index) ?: return
                pageIndex = index
                chapter = p.chapter
                offset = p.start
                prefs.edit().putInt(uri.toString(), chapter).putInt(uri.toString() + ":offset", offset).apply()
            }
            BookmarkControls(uri, chapter, chapters.size) { target ->
                val i = pages.indexOfFirst { it.chapter == target }
                if (i >= 0) goTo(i)
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val density = LocalDensity.current
                val width = with(density) { (maxWidth - 24.dp).roundToPx() }.coerceAtLeast(1)
                val height = with(density) { (maxHeight - 24.dp).roundToPx() }.coerceAtLeast(1)
                val size = with(density) { fontSize.sp.toPx() }
                LaunchedEffect(chapters, width, height, size) {
                    val result = withContext(Dispatchers.Default) { paginate(chapters, width, height, size) }
                    val index = result.indexOfLast { it.chapter == chapter && it.start <= offset }.coerceAtLeast(0)
                    pages = result
                    pageIndex = index
                }
                val p = pages.getOrNull(pageIndex)
                if (p == null) CircularProgressIndicator()
                else TurningPage(pageIndex, pages.size, { goTo(it) }, Modifier.fillMaxSize()) { target ->
                    val shown = pages[target]
                    Text(chapters[shown.chapter].substring(shown.start, shown.end), modifier = Modifier.fillMaxSize().padding(12.dp),
                        fontSize = fontSize.sp, lineHeight = (fontSize * 1.5f).sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Default)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = pageIndex > 0, onClick = { goTo(pageIndex - 1) }) { Text("Anterior") }
                PositionPicker(pageIndex, pages.size, "página") { goTo(it) }
                TextButton(enabled = pageIndex + 1 < pages.size, onClick = { goTo(pageIndex + 1) }) { Text("Próxima") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Capítulo")
                PositionPicker(chapter, chapters.size, "capítulo") { target ->
                    val i = pages.indexOfFirst { it.chapter == target }
                    if (i >= 0) goTo(i)
                }
            }
        }
    }
}
