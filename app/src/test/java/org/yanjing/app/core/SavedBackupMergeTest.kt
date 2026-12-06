package org.yanjing.app.core

import org.junit.Assert.assertEquals
import org.junit.Test
import org.yanjing.app.data.BackupPreview
import org.yanjing.app.data.SavedBackup
import org.yanjing.app.data.SavedVerse

class SavedBackupMergeTest {
    private val verse = Verse(VerseKey(43, 3, 16), "Fixture", "fixture")

    @Test fun mergingTagsDoesNotMakeAnOlderNoteNewer() {
        val local = SavedVerse(BibleVersion.KJV, verse, "Older note", listOf("local"), savedAt = 50, updatedAt = 100)
        val tagsOnly = local.copy(note = "", tags = listOf("tags"), updatedAt = 300)
        val revised = local.copy(note = "Revised note", tags = listOf("study"), updatedAt = 200)

        for (incoming in listOf(listOf(tagsOnly, revised), listOf(revised, tagsOnly))) {
            val result = incoming.fold(listOf(local)) { current, item ->
                SavedBackup.merge(current, BackupPreview(listOf(item), skipped = 0))
            }.single()
            assertEquals("Revised note", result.note)
            assertEquals(setOf("local", "tags", "study"), result.tags.toSet())
            assertEquals(300L, result.updatedAt)
            assertEquals(200L, result.effectiveNoteUpdatedAt)
        }
    }

    @Test fun equalNoteTimestampsKeepTheLocalNote() {
        val local = SavedVerse(BibleVersion.KJV, verse, "Local note", listOf("local"), updatedAt = 100)
        val sameTime = local.copy(note = "Different note", tags = listOf("study"), updatedAt = 300, noteUpdatedAt = 100)
        val result = SavedBackup.merge(listOf(local), BackupPreview(listOf(sameTime), skipped = 0)).single()
        assertEquals(local.note, result.note)
        assertEquals(listOf("local", "study"), result.tags)
    }
}
