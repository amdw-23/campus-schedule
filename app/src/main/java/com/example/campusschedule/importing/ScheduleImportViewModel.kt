package com.example.campusschedule.importing

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.campusschedule.data.ImportCandidate
import com.example.campusschedule.data.ImportCommitResult
import com.example.campusschedule.data.ImportMode
import com.example.campusschedule.data.ImportReview
import com.example.campusschedule.data.ImportTarget
import com.example.campusschedule.data.ScheduleRepository
import com.example.campusschedule.data.SemesterConfig
import com.example.campusschedule.data.ScheduledCourse
import com.example.campusschedule.data.DEFAULT_PERIOD_COUNT
import com.example.campusschedule.importing.ocr.LocalPhotoOcr
import com.example.campusschedule.importing.ocr.OriginalPhoto
import com.example.campusschedule.importing.ocr.PhotoReadException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

internal enum class ImportSource { Excel, Image, Json, Backup }

internal data class ScheduleImportState(
    val timetable: ImportedTimetable? = null,
    val target: ImportTarget? = null,
    val mode: ImportMode = ImportMode.Append,
    val review: ImportReview? = null,
    val error: String? = null,
    val busy: Boolean = false,
    val applied: ImportCommitResult.Applied? = null,
    val photo: OriginalPhoto? = null,
    val photoMessage: String? = null,
    val source: ImportSource? = null,
    val backupSemester: SemesterConfig? = null,
    val emptyBackup: Boolean = false,
    val loadingDraft: Boolean = false,
    val savingDraft: Boolean = false,
    val draftNotice: String? = null,
)

internal class ScheduleImportViewModel(
    private val repository: ScheduleRepository,
    private val draftStore: ImportDraftStore? = null,
) : ViewModel() {
    private val current = MutableStateFlow(ScheduleImportState(loadingDraft = draftStore != null))
    val state = current.asStateFlow()
    private val draftWrites = Mutex()
    private val exportStatus = MutableStateFlow<String?>(null)
    val backupExportStatus = exportStatus.asStateFlow()

    init {
        if (draftStore != null) viewModelScope.launch {
            current.value = try {
                val draft = withContext(Dispatchers.IO) { draftStore.load() }
                if (draft == null) ScheduleImportState() else ScheduleImportState(
                    timetable = draft.timetable,
                    source = draft.source,
                    target = draft.target,
                    backupSemester = draft.backupSemester,
                    emptyBackup = draft.emptyBackup,
                    mode = if (draft.target?.restoreSettings == true && !draft.target.create) ImportMode.Replace
                    else ImportMode.Append,
                    draftNotice = if (draft.source == ImportSource.Image)
                        "已恢复识别结果和已保存的修改。原图可从相册重新选择。" else "已恢复导入草稿，请重新检查重复和冲突。",
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val reason = (error as? ScheduleFileException)?.message ?: "无法访问本机草稿。"
                ScheduleImportState(draftNotice = "$reason 可重新选择来源文件。")
            }
        }
    }

    private suspend fun persist(state: ScheduleImportState): String? {
        val store = draftStore ?: return null
        val draft = state.timetable?.let {
            ImportDraft(requireNotNull(state.source), it, state.target, state.backupSemester, state.emptyBackup)
        }
        return draftWrites.withLock {
            try {
                withContext(Dispatchers.IO) {
                    if (draft == null) store.clear() else store.save(draft)
                }
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "无法保存本机导入草稿。请检查设备存储空间。"
            }
        }
    }

    private suspend fun publishRead(state: ScheduleImportState) {
        val warning = if (state.timetable == null) null else persist(state)
        current.value = state.copy(draftNotice = warning)
    }

    fun readFile(resolver: ContentResolver, uri: Uri, source: ImportSource) {
        val previous = current.value
        if (previous.busy || previous.loadingDraft) return
        current.value = previous.copy(busy = true, review = null, error = null)
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    resolver.openInputStream(uri)?.use {
                        when (source) {
                            ImportSource.Excel -> ScheduleImportState(
                                timetable = parseHohaiTimetable(ExcelWorkbookReader.read(it)), source = source,
                            )
                            ImportSource.Json -> ScheduleImportState(
                                timetable = BrowserJsonTimetableReader.read(it).toImportDraft(), source = source,
                            )
                            ImportSource.Backup -> {
                                val backup = ScheduleFiles.readBackup(it)
                                val config = backup.semester
                                ScheduleImportState(
                                    timetable = ImportedTimetable(config.academicTerm, config.school, config.periodCount,
                                        backup.courses.mapIndexed { index, course ->
                                            ImportRow("备份第 ${index + 1} 条", "", course.copy(id = 0))
                                        }),
                                    source = source,
                                    backupSemester = config,
                                    emptyBackup = backup.courses.isEmpty(),
                                )
                            }
                            ImportSource.Image -> error("图片须通过相册选择。")
                        }
                    } ?: throw WorkbookImportException("无法打开选中的文件。")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: WorkbookImportException) {
                ScheduleImportState(error = error.message)
            } catch (error: BrowserJsonReadException) {
                ScheduleImportState(error = error.message)
            } catch (error: ScheduleFileException) {
                ScheduleImportState(error = error.message)
            } catch (_: SecurityException) {
                ScheduleImportState(error = "文件无法访问，请重新选择文件。")
            } catch (_: LinkageError) {
                ScheduleImportState(error = if (source == ImportSource.Excel) "此设备无法加载 Excel 读取组件。"
                else "此设备无法加载 JSON 读取组件。")
            } catch (_: Exception) {
                ScheduleImportState(error = "读取文件失败，请确认文件可用后重试。")
            }
            if (result.error != null) {
                current.value = previous.copy(review = null, error = if (previous.timetable == null) result.error
                else "${result.error} 已保留上一次导入草稿。")
            } else publishRead(result)
        }
    }

    fun readImage(resolver: ContentResolver, uri: Uri) {
        val previous = current.value
        if (previous.busy || previous.loadingDraft) return
        current.value = previous.copy(busy = true, review = null, error = null)
        viewModelScope.launch {
            var photo: OriginalPhoto? = null
            try {
                val original = withContext(Dispatchers.IO) { LocalPhotoOcr.decode(resolver, uri) }
                photo = original
                current.value = current.value.copy(photo = original)
                val recognized = withContext(Dispatchers.Default) { LocalPhotoOcr.recognize(original.bitmap) }
                val notices = listOfNotNull(
                    if (recognized.rotation != 0) "已自动纠正识别方向。" else null,
                    if (minOf(original.width, original.height) < 720) "图片分辨率较低，请仔细核对文字和周数。" else null,
                    recognized.parsed.message,
                )
                publishRead(ScheduleImportState(
                    timetable = recognized.parsed.timetable,
                    photo = original,
                    photoMessage = notices.joinToString(" ").ifBlank { null },
                    source = ImportSource.Image,
                ))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: PhotoReadException) {
                current.value = previous.copy(error = failure.message)
            } catch (_: SecurityException) {
                current.value = previous.copy(error = "图片无法访问，请重新选择。")
            } catch (_: LinkageError) {
                if (previous.timetable != null) current.value = previous.copy(error = "无法加载图片识别组件，已保留原草稿。")
                else publishRead(photoFailure(photo, "此设备无法加载图片识别组件。"))
            } catch (_: Exception) {
                if (previous.timetable != null) current.value = previous.copy(error = "图片识别失败，已保留原草稿。")
                else publishRead(photoFailure(photo, "图片识别失败，请重新选择清晰的课表截图，或对照原图手动补录。"))
            }
        }
    }

    private fun photoFailure(photo: OriginalPhoto?, message: String) = ScheduleImportState(
        timetable = photo?.let { ImportedTimetable(null, null, DEFAULT_PERIOD_COUNT, emptyList()) },
        photo = photo,
        error = message,
        source = ImportSource.Image,
    )

    fun removeRow(index: Int) = changeDraft { state ->
        val timetable = state.timetable ?: return@changeDraft state
        state.copy(timetable = timetable.copy(rows = timetable.rows.filterIndexed { position, _ -> position != index }))
    }

    fun setTarget(target: ImportTarget) = changeDraft {
        it.copy(target = target, mode = if (target.restoreSettings && !target.create) ImportMode.Replace else ImportMode.Append)
    }

    fun setBackupTarget(existing: SemesterConfig?, asCopy: Boolean = false) {
        val draft = current.value
        val config = draft.backupSemester ?: return
        val id = existing?.id ?: if (asCopy) UUID.randomUUID().toString() else config.id
        setTarget(ImportTarget(config.copy(id = id), create = existing == null, restoreSettings = true,
            allowEmptyBackup = draft.timetable?.rows?.isEmpty() == true && draft.emptyBackup))
    }

    fun setMode(mode: ImportMode) = changeDraft { it.copy(mode = mode) }

    fun setIncluded(index: Int, included: Boolean) = changeRow(index) { it.copy(included = included) }

    fun updateCourse(index: Int, course: ScheduledCourse) =
        changeRow(index) { it.copy(course = course.normalized(), issue = null, missingDay = false, included = true) }

    fun addRow(): Int? {
        val state = current.value
        val timetable = state.timetable ?: return null
        if (state.busy || timetable.rows.size >= MAX_IMPORT_ROWS) return null
        changeDraft {
            it.copy(timetable = timetable.copy(rows = timetable.rows + ImportRow(
                "手动补充", "", draftCourse(), missingDay = true, issue = "请填写课程信息。", included = false,
            )))
        }
        return timetable.rows.size
    }

    private fun changeRow(index: Int, transform: (ImportRow) -> ImportRow) = changeDraft { state ->
        val timetable = state.timetable ?: return@changeDraft state
        state.copy(timetable = timetable.copy(rows = timetable.rows.mapIndexed { position, row ->
            if (position == index) transform(row) else row
        }))
    }

    private fun changeDraft(transform: (ScheduleImportState) -> ScheduleImportState) {
        val state = current.value
        if (state.busy || state.loadingDraft) return
        val changed = transform(state).copy(review = null, error = null, draftNotice = null,
            savingDraft = draftStore != null && state.timetable != null)
        current.value = changed
        if (changed.timetable != null) viewModelScope.launch {
            val warning = persist(changed)
            if (current.value === changed) current.value = changed.copy(savingDraft = false, draftNotice = warning)
        }
    }

    fun review() {
        val state = current.value
        val timetable = state.timetable ?: return
        if (state.busy || state.savingDraft) return
        val target = state.target
        if (target == null) {
            current.value = state.copy(error = "请选择或新建目标学期。")
            return
        }
        val unresolved = timetable.rows.firstOrNull { it.included && it.issue != null }
        if (unresolved != null) {
            current.value = state.copy(error = "请先修改或跳过 ${unresolved.source} 的待核对项目。")
            return
        }
        val candidates = timetable.rows.mapIndexedNotNull { index, row ->
            if (row.included) ImportCandidate(index, row.course) else null
        }
        if (candidates.isEmpty() && !target.allowEmptyBackup) {
            current.value = state.copy(error = "请至少包含一条课程安排。")
            return
        }
        current.value = state.copy(busy = true, review = null, error = null)
        viewModelScope.launch {
            try {
                val result = repository.reviewImport(target, state.mode, candidates, timetable.academicTerm, timetable.school)
                current.value = state.copy(
                    review = result,
                    error = when {
                        result == null -> "目标学期已变更或没有设置第一周日期，请重新选择。"
                        result.unchanged -> "目标学期与这份备份完全相同，无需重复恢复。"
                        result.errors.isNotEmpty() -> "发现 ${result.errors.size} 条冲突或无效安排，请查看标记的课程，修改或跳过后重新检查。"
                        !result.canCommit -> "所选课程均已存在，无需重复导入。"
                        else -> null
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                current.value = state.copy(error = "检查课表失败，请重试。")
            }
        }
    }

    fun commit() {
        val state = current.value
        val review = state.review ?: return
        if (state.busy || !review.canCommit) {
            return
        }
        current.value = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                current.value = when (val result = repository.commitImport(review)) {
                    is ImportCommitResult.Applied -> {
                        val warning = withContext(NonCancellable) { persist(ScheduleImportState()) }
                        ScheduleImportState(applied = result, draftNotice = warning)
                    }
                    ImportCommitResult.ReviewChanged -> state.copy(
                        review = null, error = "目标课表已更新，请重新检查冲突并确认。",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                current.value = state.copy(error = "批量写入失败，课表已保留。请重试。")
            }
        }
    }

    fun reset() {
        val value = current.value
        if (!value.busy) current.value = ScheduleImportState(draftNotice = value.draftNotice)
    }

    fun discard(onDone: () -> Unit = {}) {
        val previous = current.value
        if (previous.busy || previous.loadingDraft) return
        current.value = previous.copy(busy = true)
        viewModelScope.launch {
            val warning = persist(ScheduleImportState())
            current.value = if (warning == null) ScheduleImportState() else previous.copy(draftNotice = warning)
            if (warning == null) onDone()
        }
    }

    fun exportSemester(resolver: ContentResolver, uri: Uri, id: String) {
        if (exportStatus.value == EXPORTING) return
        exportStatus.value = EXPORTING
        viewModelScope.launch {
            exportStatus.value = try {
                val backup = repository.exportSemester(id) ?: throw ScheduleFileException("找不到要备份的学期。")
                withContext(Dispatchers.IO) {
                    val bytes = ScheduleFiles.writeBackup(backup)
                    val output = resolver.openOutputStream(uri, "wt") ?: throw ScheduleFileException("无法打开备份文件。")
                    output.use { it.write(bytes) }
                }
                "已备份「${backup.semester.name}」的 ${backup.courses.size} 条课程。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                (error as? ScheduleFileException)?.message ?: "备份写入失败，生成的文件可能不完整。"
            }
        }
    }

    fun dismissExportStatus() {
        if (exportStatus.value != EXPORTING) exportStatus.value = null
    }

    companion object {
        const val EXPORTING = "正在生成学期备份…"
        fun factory(repository: ScheduleRepository, draftStore: ImportDraftStore) = viewModelFactory {
            initializer { ScheduleImportViewModel(repository, draftStore) }
        }
    }
}
