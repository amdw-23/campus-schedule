package com.example.campusschedule.importing

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException

/** Call from the I/O dispatcher. The ViewModel serializes reads and writes. */
internal class ImportDraftStore(directory: File) {
    private val file = AtomicFile(File(directory, "import-draft.json"))

    fun load(): ImportDraft? = try {
        file.openRead().use(ScheduleFiles::readDraft)
    } catch (error: FileNotFoundException) {
        if (file.baseFile.exists()) throw error
        null
    }

    fun save(draft: ImportDraft) {
        val bytes = ScheduleFiles.writeDraft(draft)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    fun clear() {
        file.delete()
        check(!file.baseFile.exists()) { "Could not clear the import draft" }
    }
}
