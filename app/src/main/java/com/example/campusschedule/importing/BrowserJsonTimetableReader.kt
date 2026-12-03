package com.example.campusschedule.importing

import com.example.campusschedule.data.MAX_PERIOD_COUNT
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.Strictness
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.DayOfWeek

internal enum class BrowserJsonWeekType {
    ALL, ODD, EVEN, UNKNOWN;

    fun includes(week: Int): Boolean = when (this) {
        ALL, UNKNOWN -> true
        ODD -> week % 2 == 1
        EVEN -> week % 2 == 0
    }
}

internal data class BrowserJsonWeekRange(
    val startWeek: Int?,
    val endWeek: Int?,
    val weekType: BrowserJsonWeekType?,
)

internal data class BrowserJsonCourse(
    val courseName: String?,
    val teacher: String?,
    val building: String?,
    val classroom: String?,
    val weekday: DayOfWeek?,
    val startPeriod: Int?,
    val endPeriod: Int?,
    val periods: List<Int>,
    val teachingWeeks: List<Int>,
    val weekType: BrowserJsonWeekType?,
    val weekRanges: List<BrowserJsonWeekRange>,
    val rawWeekText: String?,
    val rawText: String?,
    val warnings: List<String>,
)

internal data class BrowserJsonIssue(val field: String, val message: String)

internal data class BrowserJsonRow(
    val index: Int,
    val course: BrowserJsonCourse?,
    val issues: List<BrowserJsonIssue>,
) {
    val canImport: Boolean get() = course != null && issues.isEmpty()
}

internal data class BrowserJsonTimetable(
    val schemaVersion: Int,
    val semester: String?,
    val school: String?,
    val source: String?,
    val statistics: Map<String, Int>?,
    val rows: List<BrowserJsonRow>,
)

internal class BrowserJsonReadException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

internal object BrowserJsonTimetableReader {
    private const val SCHEMA_VERSION = 1
    private const val MAX_BROWSER_WEEK = 26
    internal const val MAX_FILE_BYTES = 2 * 1024 * 1024
    private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()

    /** The caller owns the input stream. Document errors throw; course errors stay in their rows. */
    fun read(input: InputStream): BrowserJsonTimetable {
        val root = try {
            gson.fromJson(readText(input), JsonElement::class.java)
        } catch (error: CharacterCodingException) {
            throw BrowserJsonReadException("文件编码不是有效的 UTF-8，请从浏览器重新导出 JSON。", error)
        } catch (error: IOException) {
            throw BrowserJsonReadException("读取 JSON 时中断，请确认文件已下载完整后重新选择。", error)
        } catch (error: JsonParseException) {
            throw BrowserJsonReadException("JSON 格式无效。请从浏览器重新导出，复制时请选中完整内容。", error)
        }
        if (root !is JsonObject) throw BrowserJsonReadException("JSON 顶层必须是对象。")
        val version = root.get("schemaVersion")?.integerOrNull()
            ?: throw BrowserJsonReadException("缺少有效的整数 schemaVersion。")
        if (version != SCHEMA_VERSION) {
            throw BrowserJsonReadException("不支持 schemaVersion $version，目前仅支持版本 $SCHEMA_VERSION。")
        }
        val courses = root.get("courses") as? JsonArray
            ?: throw BrowserJsonReadException("JSON 缺少 courses 数组。")
        if (courses.size() > MAX_IMPORT_ROWS) {
            throw BrowserJsonReadException("课程超过 $MAX_IMPORT_ROWS 条，请按学期分别导出。")
        }
        val statistics = readStatistics(root.get("statistics"))
        val recognized = statistics?.get("recognizedCourses")
        if (recognized != null && recognized != courses.size()) {
            throw BrowserJsonReadException("JSON 统计的课程数为 $recognized，实际有 ${courses.size()} 条。请重新导出完整课表。")
        }
        return BrowserJsonTimetable(
            schemaVersion = version,
            semester = root.optionalText("semester"),
            school = root.optionalText("school"),
            source = root.optionalText("source"),
            statistics = statistics,
            rows = courses.mapIndexed(::parseRow),
        )
    }

    private fun readText(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (bytes.size() + count > MAX_FILE_BYTES) {
                throw BrowserJsonReadException("JSON 文件超过 2 MiB，请选择浏览器导出的单学期课表。")
            }
            bytes.write(buffer, 0, count)
        }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray()))
            .toString().removePrefix("\uFEFF")
    }

    private fun readStatistics(value: JsonElement?): Map<String, Int>? {
        if (value == null || value.isJsonNull) return null
        if (value !is JsonObject) throw BrowserJsonReadException("statistics 必须是对象或空值。")
        return value.entrySet().associate { (key, count) ->
            val number = count.integerOrNull()?.takeIf { it >= 0 }
                ?: throw BrowserJsonReadException("statistics.$key 必须是非负整数。")
            key to number
        }
    }

    private fun JsonObject.optionalText(field: String): String? {
        val value = get(field) ?: return null
        if (value.isJsonNull) return null
        return value.textOrNull() ?: throw BrowserJsonReadException("$field 必须是字符串或空值。")
    }

    private fun parseRow(index: Int, value: JsonElement): BrowserJsonRow {
        if (value !is JsonObject) {
            return BrowserJsonRow(index, null, listOf(BrowserJsonIssue("course", "课程记录必须是对象。")))
        }

        val fields = CourseFields(value)
        val name = fields.text("courseName")
        if (name.isNullOrBlank()) fields.issue("courseName", "缺少有效课程名称。")
        val day = fields.integer("weekday", 1..7)?.let(DayOfWeek::of)
        val start = fields.integer("startPeriod", 1..MAX_PERIOD_COUNT)
        val end = fields.integer("endPeriod", 1..MAX_PERIOD_COUNT)
        val periods = fields.numbers("periods", 1..MAX_PERIOD_COUNT)
        if (start != null && end != null && (start > end || periods.firstOrNull() != start ||
                periods.lastOrNull() != end)
        ) {
            fields.issue("periods", "节次列表与起止节次不一致。")
        }
        if (periods.zipWithNext().any { (left, right) -> right - left != 1 }) {
            fields.issue("periods", "节次不连续或顺序异常，需要人工处理。")
        }

        val weeks = fields.numbers("teachingWeeks", 1..MAX_BROWSER_WEEK).distinct().sorted()
        val weekType = fields.weekType("weekType")
        val weekRanges = fields.weekRanges()
        val expandedWeeks = mutableSetOf<Int>()
        for ((indexInRanges, range) in weekRanges.withIndex()) {
            val first = range.startWeek ?: continue
            val last = range.endWeek ?: continue
            val type = range.weekType ?: continue
            val selectedWeeks = (first..last).filter(type::includes)
            if (selectedWeeks.isEmpty()) {
                fields.issue("weekRanges[$indexInRanges]", "周段起止顺序错误或单双周规则未匹配到教学周。")
            }
            expandedWeeks.addAll(selectedWeeks)
        }
        if (expandedWeeks.sorted() != weeks) {
            fields.issue("teachingWeeks", "周段展开后的教学周与文件的周次集合不一致。")
        }
        if (weekType != null && weekRanges.isNotEmpty() && weekRanges.all { it.weekType != null }) {
            val expectedType = weekRanges.map { it.weekType }.distinct().singleOrNull() ?: BrowserJsonWeekType.UNKNOWN
            if (weekType != expectedType) fields.issue("weekType", "单双周标记与各周段的规则不一致。")
        }

        val course = BrowserJsonCourse(
            courseName = name,
            teacher = fields.text("teacher"),
            building = fields.text("building"),
            classroom = fields.text("classroom"),
            weekday = day,
            startPeriod = start,
            endPeriod = end,
            periods = periods,
            teachingWeeks = weeks,
            weekType = weekType,
            weekRanges = weekRanges,
            rawWeekText = fields.text("rawWeekText"),
            rawText = fields.text("rawText"),
            warnings = fields.warnings(),
        )
        return BrowserJsonRow(index, course, fields.issues.toList())
    }

    private class CourseFields(private val value: JsonObject) {
        val issues = mutableListOf<BrowserJsonIssue>()

        fun issue(field: String, message: String) {
            issues.add(BrowserJsonIssue(field, message))
        }

        fun text(field: String): String? {
            val element = value.get(field) ?: return null
            if (element.isJsonNull) return null
            return element.textOrNull() ?: run {
                issue(field, "必须是字符串或空值。")
                null
            }
        }

        fun integer(field: String, bounds: IntRange): Int? =
            integer(field, value.get(field), bounds)

        private fun integer(field: String, element: JsonElement?, bounds: IntRange): Int? {
            val number = element?.integerOrNull()
            if (number == null || number !in bounds) {
                issue(field, "须为 " + bounds.first + "–" + bounds.last + " 之间的整数。")
                return null
            }
            return number
        }

        private fun requiredArray(field: String): JsonArray? {
            val array = value.get(field) as? JsonArray
            if (array == null || array.isEmpty) issue(field, "需要非空数组。")
            return array
        }

        fun numbers(field: String, bounds: IntRange): List<Int> =
            requiredArray(field)?.mapIndexedNotNull { index, element ->
                integer("$field[$index]", element, bounds)
            }.orEmpty()

        fun weekType(field: String): BrowserJsonWeekType? = weekType(field, value.get(field))

        private fun weekType(field: String, element: JsonElement?): BrowserJsonWeekType? {
            val label = element?.textOrNull()
            val type = BrowserJsonWeekType.entries.firstOrNull { it.name == label }
            if (type == null) issue(field, "单双周规则须为 ALL、ODD、EVEN 或 UNKNOWN。")
            return type
        }

        fun weekRanges(): List<BrowserJsonWeekRange> =
            requiredArray("weekRanges")?.mapIndexed { index, element ->
                val field = "weekRanges[$index]"
                if (element !is JsonObject) {
                    issue(field, "周段必须是对象。")
                    BrowserJsonWeekRange(null, null, null)
                } else {
                    val limit = 1..MAX_BROWSER_WEEK
                    BrowserJsonWeekRange(
                        integer("$field.startWeek", element.get("startWeek"), limit),
                        integer("$field.endWeek", element.get("endWeek"), limit),
                        weekType("$field.weekType", element.get("weekType")),
                    )
                }
            }.orEmpty()

        fun warnings(): List<String> {
            val element = value.get("warnings") ?: return emptyList()
            if (element !is JsonArray) {
                issue("warnings", "警告必须是字符串数组。")
                return emptyList()
            }
            return element.mapIndexedNotNull { index, warning ->
                warning.textOrNull() ?: run {
                    issue("warnings[$index]", "警告必须是字符串。")
                    null
                }
            }
        }
    }

    private fun JsonElement.integerOrNull(): Int? =
        if (isJsonPrimitive && asJsonPrimitive.isNumber) asString.toIntOrNull() else null

    private fun JsonElement.textOrNull(): String? =
        if (isJsonPrimitive && asJsonPrimitive.isString) asString else null
}
