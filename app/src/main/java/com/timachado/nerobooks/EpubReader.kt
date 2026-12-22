package com.timachado.nerobooks

import android.content.Context
import android.net.Uri
import android.text.Html
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

object EpubReader {
    class FormatException(message: String) : Exception(message)
    private const val LIMIT = 32 * 1024 * 1024
    private fun entries(context: Context, uri: Uri): Map<String, ByteArray> {
        val entries = mutableMapOf<String, ByteArray>()
        var total = 0
        val stream = context.contentResolver.openInputStream(uri) ?: error("Arquivo indisponível")
        ZipInputStream(stream).use { zip ->
            var count = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                if (++count > 4096) throw FormatException("EPUB excede o limite de arquivos internos.")
                if (!entry.isDirectory) {
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > LIMIT) throw FormatException("EPUB excede o limite de 32 MB descompactados do leitor atual.")
                        out.write(buffer, 0, n)
                    }
                    entries[entry.name] = out.toByteArray()
                }
                zip.closeEntry()
            }
        }
        if (entries["mimetype"]?.decodeToString()?.trim() != "application/epub+zip" || !entries.containsKey("META-INF/container.xml")) throw FormatException("Estrutura EPUB inválida ou incompleta.")
        entries["META-INF/encryption.xml"]?.let { bytes ->
            val encrypted = xml(bytes).getElementsByTagNameNS("*", "EncryptedData")
            for (i in 0 until encrypted.length) {
                val node = encrypted.item(i) as Element
                val method = node.getElementsByTagNameNS("*", "EncryptionMethod").item(0) as? Element
                val ref = node.getElementsByTagNameNS("*", "CipherReference").item(0) as? Element
                val algorithm = method?.getAttribute("Algorithm")
                val target = ref?.getAttribute("URI")?.substringBefore("?")?.lowercase().orEmpty()
                if (algorithm !in setOf("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC") || !listOf(".otf", ".ttf", ".woff", ".woff2").any { target.endsWith(it) }) throw FormatException("EPUB contém conteúdo criptografado não suportado.")
            }
            if (encrypted.length == 0) throw FormatException("Proteção EPUB não reconhecida.")
        }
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
        val path = java.net.URI(null, null, opf, null).resolve(cover.getAttribute("href").replace(" ", "%20")).normalize().path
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
            val path = java.net.URI(null, null, opf, null).resolve(href.replace(" ", "%20")).normalize().path
            val html = entries[path]?.decodeToString() ?: return@mapNotNull null
            val clean = html.replace(Regex("(?is)<(script|style|head)\\b[^>]*>.*?</\\1\\s*>"), "")
            Html.fromHtml(clean, Html.FROM_HTML_MODE_LEGACY).toString().trim().takeIf { it.isNotBlank() }
        }
        if (chapters.isEmpty()) throw FormatException("Nenhum capítulo de texto compatível foi encontrado neste EPUB.")
        return chapters
    }
    // Android's DOM factory does not implement every Xerces security feature.
    // Parse with Android's native pull parser, never processing a DTD.
    private fun xml(bytes: ByteArray): org.w3c.dom.Document {
        val parser = android.util.Xml.newPullParser()
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(ByteArrayInputStream(bytes), null)
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        val stack = java.util.ArrayDeque<Element>()
        var nodes = 0
        while (true) {
            when (parser.nextToken()) {
                org.xmlpull.v1.XmlPullParser.END_DOCUMENT -> break
                org.xmlpull.v1.XmlPullParser.DOCDECL -> throw FormatException("Declaração DTD não permitida nos metadados EPUB.")
                org.xmlpull.v1.XmlPullParser.START_TAG -> {
                    if (++nodes > 100000 || stack.size >= 128) throw FormatException("Metadados EPUB excedem os limites de segurança.")
                    val element = document.createElementNS(parser.namespace.takeIf { it.isNotEmpty() }, parser.name)
                    for (i in 0 until parser.attributeCount) {
                        val ns = parser.getAttributeNamespace(i).takeIf { it.isNotEmpty() }
                        val prefix = parser.getAttributePrefix(i)
                        val name = if (prefix.isNullOrEmpty()) parser.getAttributeName(i) else prefix + ":" + parser.getAttributeName(i)
                        element.setAttributeNS(ns, name, parser.getAttributeValue(i))
                    }
                    if (stack.isEmpty()) document.appendChild(element) else stack.peekLast().appendChild(element)
                    stack.addLast(element)
                }
                org.xmlpull.v1.XmlPullParser.END_TAG -> stack.removeLast()
                org.xmlpull.v1.XmlPullParser.ENTITY_REF -> {
                    if (parser.text == null) throw FormatException("Entidade XML não suportada.")
                }
            }
        }
        return document
    }
}
