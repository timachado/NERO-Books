package com.timachado.nerobooks

import android.content.Context
import android.net.Uri
import android.text.Html
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

object EpubReader {
    private const val LIMIT = 32 * 1024 * 1024
    private fun entries(context: Context, uri: Uri): Map<String, ByteArray> {
        val entries = mutableMapOf<String, ByteArray>()
        var total = 0
        val stream = context.contentResolver.openInputStream(uri) ?: error("Arquivo indisponível")
        ZipInputStream(stream).use { zip ->
            var count = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++count <= 4096)
                if (!entry.isDirectory) {
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= LIMIT)
                        out.write(buffer, 0, n)
                    }
                    entries[entry.name] = out.toByteArray()
                }
                zip.closeEntry()
            }
        }
        require(entries["mimetype"]?.decodeToString()?.trim() == "application/epub+zip")
        require(!entries.containsKey("META-INF/encryption.xml")) { "EPUB protegido ou criptografado" }
        return entries
    }
    fun cover(context: Context, uri: Uri): android.graphics.Bitmap? = runCatching {
        val entries = entries(context, uri)
        val root = xml(entries.getValue("META-INF/container.xml")).getElementsByTagNameNS("*", "rootfile").item(0) as Element
        val opf = root.getAttribute("full-path")
        val doc = xml(entries.getValue(opf))
        val manifest = doc.getElementsByTagNameNS("*", "item")
        val meta = doc.getElementsByTagNameNS("*", "meta")
        val coverId = (0 until meta.length).map { meta.item(it) as Element }.firstOrNull { it.getAttribute("name") == "cover" }?.getAttribute("content")
        val items = (0 until manifest.length).map { manifest.item(it) as Element }
        val cover = items.firstOrNull { it.getAttribute("properties").split(Regex("\\s+")).contains("cover-image") }
            ?: items.firstOrNull { coverId != null && it.getAttribute("id") == coverId }
            ?: return null
        val path = java.net.URI(opf).resolve(cover.getAttribute("href")).normalize().path
        val bytes = entries[path] ?: return null
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > 640) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }.getOrNull()
    fun read(context: Context, uri: Uri): List<String> {
        val entries = entries(context, uri)
        val container = xml(entries.getValue("META-INF/container.xml"))
        val root = container.getElementsByTagNameNS("*", "rootfile").item(0) as Element
        val opf = root.getAttribute("full-path")
        val doc = xml(entries.getValue(opf))
        val manifest = doc.getElementsByTagNameNS("*", "item")
        val paths = (0 until manifest.length).associate {
            val e = manifest.item(it) as Element
            e.getAttribute("id") to e.getAttribute("href")
        }
        val spine = doc.getElementsByTagNameNS("*", "itemref")
        val chapters = (0 until spine.length).mapNotNull {
            val id = (spine.item(it) as Element).getAttribute("idref")
            val href = paths[id] ?: return@mapNotNull null
            val path = java.net.URI(opf).resolve(href).normalize().path
            val html = entries[path]?.decodeToString() ?: return@mapNotNull null
            val clean = html.replace(Regex("(?is)<(script|style|head)\\b[^>]*>.*?</\\1\\s*>"), "")
            Html.fromHtml(clean, Html.FROM_HTML_MODE_LEGACY).toString().trim().takeIf { it.isNotBlank() }
        }
        require(chapters.isNotEmpty())
        return chapters
    }
    private fun xml(bytes: ByteArray) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        isExpandEntityReferences = false
    }.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
}
