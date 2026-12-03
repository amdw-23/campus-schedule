package com.example.campusschedule.importing

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXNotRecognizedException
import org.xml.sax.SAXNotSupportedException
import org.xml.sax.helpers.DefaultHandler

private const val MAX_EXPANDED_BYTES = 16 * 1024 * 1024
private const val MAX_ARCHIVE_ENTRIES = 256
private val cellAddress = Regex("""([A-Z]{1,3})(\d{1,6})""")

internal fun readXlsx(file: ByteArray): List<ExcelGrid> {
    val entries = mutableMapOf<String, ByteArray>()
    var expanded = 0
    var count = 0
    ZipInputStream(file.inputStream()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (++count > MAX_ARCHIVE_ENTRIES) throw WorkbookImportException("工作簿包含过多内部文件。")
            val content = zip.readAtMost(MAX_EXPANDED_BYTES - expanded, "工作簿解压后过大。")
            expanded += content.size
            if (!entry.isDirectory && entry.name.startsWith("xl/") &&
                (entry.name.endsWith(".xml") || entry.name.endsWith(".rels"))
            ) {
                if (entries.put(entry.name, content) != null) throw WorkbookImportException("工作簿包含重复的内部文件。")
            }
        }
    }
    val book = entries["xl/workbook.xml"] ?: throw WorkbookImportException("压缩文件缺少 Excel 工作簿结构。")
    val relationships = entries["xl/_rels/workbook.xml.rels"]
        ?: throw WorkbookImportException("工作簿缺少工作表索引。")
    val sheetRefs = mutableListOf<Pair<String, String>>()
    parseXml(book, object : DefaultHandler() {
        override fun startElement(uri: String?, local: String, qName: String?, attrs: Attributes) {
            if (local != "sheet") return
            if (sheetRefs.size >= MAX_SHEETS) throw WorkbookImportException("工作表数量超过 $MAX_SHEETS 张。")
            val id = (0 until attrs.length).firstOrNull { attrs.getLocalName(it) == "id" }
                ?.let(attrs::getValue) ?: throw WorkbookImportException("工作表索引不完整。")
            sheetRefs.add((attrs.getValue("name") ?: "工作表") to id)
        }
    })
    val sheetTargets = mutableMapOf<String, String>()
    var stringsPath: String? = null
    parseXml(relationships, object : DefaultHandler() {
        override fun startElement(uri: String?, local: String, qName: String?, attrs: Attributes) {
            if (local != "Relationship" || attrs.getValue("TargetMode") == "External") return
            val target = attrs.getValue("Target") ?: return
            val path = if (target.startsWith('/')) target.removePrefix("/") else "xl/$target"
            when (attrs.getValue("Type")?.substringAfterLast('/')) {
                "worksheet" -> sheetTargets[attrs.getValue("Id") ?: return] = path
                "sharedStrings" -> stringsPath = path
            }
        }
    })
    val strings = stringsPath?.let { path ->
        sharedStrings(entries[path] ?: throw WorkbookImportException("工作簿缺少共享文本。"))
    } ?: emptyList()
    return sheetRefs.mapNotNull { (name, id) ->
        val path = sheetTargets[id] ?: return@mapNotNull null
        val sheet = entries[path] ?: throw WorkbookImportException("找不到工作表「$name」的内容。")
        ExcelGrid(name, sheetCells(sheet, strings))
    }
}

private fun sharedStrings(xml: ByteArray): List<String> {
    val result = mutableListOf<String>()
    parseXml(xml, object : DefaultHandler() {
        private var item: StringBuilder? = null
        private var phonetic = false
        private var text = false

        override fun startElement(uri: String?, local: String, qName: String?, attrs: Attributes) {
            when (local) {
                "si" -> item = StringBuilder()
                "rPh" -> phonetic = true
                "t" -> text = !phonetic
            }
        }

        override fun characters(chars: CharArray, start: Int, length: Int) {
            if (text) item?.append(chars, start, length)
        }

        override fun endElement(uri: String?, local: String, qName: String?) {
            when (local) {
                "t" -> text = false
                "rPh" -> phonetic = false
                "si" -> {
                    val value = item?.toString().orEmpty()
                    if (value.length > MAX_CELL_LENGTH) throw WorkbookImportException("单个单元格文本过长。")
                    result.add(value)
                    item = null
                }
            }
        }
    })
    return result
}

private fun sheetCells(xml: ByteArray, strings: List<String>): List<GridCell> {
    val result = mutableListOf<GridCell>()
    parseXml(xml, object : DefaultHandler() {
        private var row = -1
        private var column = -1
        private var type: String? = null
        private var cell = false
        private var phonetic = false
        private var capture = false
        private var value = StringBuilder()

        override fun startElement(uri: String?, local: String, qName: String?, attrs: Attributes) {
            when (local) {
                "row" -> {
                    row = attrs.getValue("r")?.toIntOrNull()?.minus(1) ?: row + 1
                    column = -1
                }
                "c" -> {
                    column++
                    attrs.getValue("r")?.let { reference ->
                        val match = cellAddress.matchEntire(reference)
                            ?: throw WorkbookImportException("工作表包含无效的单元格地址。")
                        row = match.groupValues[2].toInt() - 1
                        column = match.groupValues[1].fold(0) { sum, letter -> sum * 26 + (letter - 'A') + 1 } - 1
                    }
                    type = attrs.getValue("t")
                    cell = true
                    value = StringBuilder()
                }
                "rPh" -> phonetic = true
                "t" -> capture = cell && type == "inlineStr" && !phonetic
                "v" -> capture = cell && (type == "s" || type == "str")
            }
        }

        override fun characters(chars: CharArray, start: Int, length: Int) {
            if (capture) {
                if (value.length + length > MAX_CELL_LENGTH) throw WorkbookImportException("单个单元格文本过长。")
                value.append(chars, start, length)
            }
        }

        override fun endElement(uri: String?, local: String, qName: String?) {
            when (local) {
                "t", "v" -> capture = false
                "rPh" -> phonetic = false
                "c" -> {
                    val raw = value.toString()
                    val text = when {
                        type == "s" && raw.isNotBlank() -> raw.trim().toIntOrNull()?.let(strings::getOrNull)
                            ?: throw WorkbookImportException("工作表文本索引无效。")
                        else -> raw
                    }
                    result.addCell(row, column, text)
                    cell = false
                }
            }
        }
    })
    return result
}

private fun parseXml(bytes: ByteArray, handler: DefaultHandler) {
    // Reject a DTD before parsing, including in UTF-16 Excel XML. External references are also refused by SAX.
    val markup = bytes.toString(Charsets.UTF_8).replace("\u0000", "")
    if (markup.contains("<!DOCTYPE", ignoreCase = true) || markup.contains("<!ENTITY", ignoreCase = true)) {
        throw WorkbookImportException("工作簿包含无法处理的 XML 文档声明。")
    }
    val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().xmlReader
    for (feature in listOf(
        "http://xml.org/sax/features/external-general-entities",
        "http://xml.org/sax/features/external-parameter-entities",
    )) {
        try {
            parser.setFeature(feature, false)
        } catch (_: SAXNotRecognizedException) {
            // The input check and rejecting resolver also cover SAX implementations without the feature.
        } catch (_: SAXNotSupportedException) {
            // The input check and rejecting resolver also cover SAX implementations without the feature.
        }
    }
    parser.setEntityResolver { _, _ -> throw SAXException("External XML references are not supported") }
    parser.contentHandler = handler
    parser.errorHandler = handler
    parser.parse(InputSource(ByteArrayInputStream(bytes)))
}
