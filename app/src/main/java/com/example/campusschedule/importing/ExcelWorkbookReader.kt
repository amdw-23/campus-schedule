package com.example.campusschedule.importing

import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.apache.poi.EncryptedDocumentException
import org.apache.poi.hssf.OldExcelFormatException
import org.apache.poi.hssf.eventusermodel.HSSFEventFactory
import org.apache.poi.hssf.eventusermodel.HSSFRequest
import org.apache.poi.hssf.record.BOFRecord
import org.apache.poi.hssf.record.BoundSheetRecord
import org.apache.poi.hssf.record.EOFRecord
import org.apache.poi.hssf.record.LabelRecord
import org.apache.poi.hssf.record.LabelSSTRecord
import org.apache.poi.hssf.record.SSTRecord
import org.apache.poi.poifs.filesystem.POIFSFileSystem

internal const val MAX_SHEETS = 16
internal const val MAX_GRID_ROWS = 512
internal const val MAX_GRID_COLUMNS = 64
internal const val MAX_CELL_LENGTH = 12_000
private const val MAX_FILE_BYTES = 4 * 1024 * 1024

internal class WorkbookImportException(message: String) : Exception(message)

internal data class GridCell(val row: Int, val column: Int, val text: String) {
    val address: String get() {
        val first = if (column >= 26) ('A' + (column / 26 - 1)).toString() else ""
        return "$first${'A' + column % 26}${row + 1}"
    }
}

internal data class ExcelGrid(val name: String, val cells: List<GridCell>)

internal object ExcelWorkbookReader {
    private val oleSignature = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
    )
    private val zipSignature = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    fun read(input: InputStream): List<ExcelGrid> {
        val file = input.readAtMost(MAX_FILE_BYTES, "文件超过 4 MB。")
        return try {
            when {
                file.startsWith(oleSignature) -> readXls(file)
                file.startsWith(zipSignature) -> readXlsx(file)
                else -> throw WorkbookImportException("文件内容不是 Excel .xls 或 .xlsx 工作簿。")
            }
        } catch (error: WorkbookImportException) {
            throw error
        } catch (_: EncryptedDocumentException) {
            throw WorkbookImportException("文件已加密，请先在 Excel 中另存为未加密的副本。")
        } catch (_: OldExcelFormatException) {
            throw WorkbookImportException("这个 .xls 版本过旧，请另存为 Excel 97–2003 或 .xlsx 后重试。")
        } catch (_: Exception) {
            throw WorkbookImportException("无法读取工作簿，文件可能已损坏或使用了当前无法读取的格式。")
        }
    }

    private fun readXls(file: ByteArray): List<ExcelGrid> {
        val headers = mutableListOf<BoundSheetRecord>()
        val grids = mutableListOf<ExcelGrid>()
        var shared: SSTRecord? = null
        var index = 0
        var sheetName: String? = null
        var cells = mutableListOf<GridCell>()
        POIFSFileSystem(file.inputStream()).use { fs ->
            if (fs.root.hasEntry("EncryptedPackage")) {
                throw WorkbookImportException("文件已加密，请先另存为未加密的副本。")
            }
            val request = HSSFRequest()
            request.addListenerForAllRecords { record ->
                when (record) {
                    is BoundSheetRecord -> {
                        if (headers.size >= MAX_SHEETS) throw WorkbookImportException("工作表数量超过 $MAX_SHEETS 张。")
                        headers.add(record)
                    }
                    is SSTRecord -> shared = record
                    is BOFRecord -> if (sheetName == null && record.type == BOFRecord.TYPE_WORKSHEET) {
                        sheetName = BoundSheetRecord.orderByBofPosition(headers).getOrNull(index)?.sheetname
                            ?: "第 ${index + 1} 张工作表"
                        index += 1
                        if (index > MAX_SHEETS) throw WorkbookImportException("工作表数量超过 $MAX_SHEETS 张。")
                        cells = mutableListOf()
                    }
                    is EOFRecord -> sheetName?.let {
                        grids.add(ExcelGrid(it, cells))
                        sheetName = null
                    }
                    is LabelSSTRecord -> if (sheetName != null) {
                        val value = shared?.getString(record.sstIndex)?.string
                            ?: throw WorkbookImportException("工作簿文本索引不完整。")
                        cells.addCell(record.row, record.column.toInt(), value)
                    }
                    is LabelRecord -> if (sheetName != null) cells.addCell(record.row, record.column.toInt(), record.value)
                }
            }
            HSSFEventFactory().processWorkbookEvents(request, fs)
        }
        return grids
    }
}

internal fun MutableList<GridCell>.addCell(row: Int, column: Int, value: String) {
    if (value.length > MAX_CELL_LENGTH) throw WorkbookImportException("单个单元格文本过长。")
    if (value.isBlank()) return
    if (row !in 0 until MAX_GRID_ROWS || column !in 0 until MAX_GRID_COLUMNS) {
        throw WorkbookImportException("工作表超出可读取的大小（$MAX_GRID_ROWS 行、$MAX_GRID_COLUMNS 列）。")
    }
    add(GridCell(row, column, value))
}

private fun ByteArray.startsWith(prefix: ByteArray) =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

internal fun InputStream.readAtMost(maxBytes: Int, message: String): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (output.size() + count > maxBytes) throw WorkbookImportException(message)
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
