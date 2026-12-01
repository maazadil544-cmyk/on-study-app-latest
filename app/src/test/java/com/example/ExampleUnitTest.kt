package com.example

import com.example.data.local.BookEntity
import com.example.ui.viewmodel.StudyViewModel
import org.junit.Assert.*
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun provincialGrammarBook_isIdentifiedCorrectly_andExcludedFromGeneralBooks() {
        val kpkGrammarBook = BookEntity(
            title = "KPK Board English Grammar & Composition",
            provinceCode = "kpk",
            classLevel = 0,
            subject = "English Grammar",
            bookType = "GUIDE",
            fileLink = "https://example.com/kpk.pdf",
            publisher = "KPTB"
        )

        // Must be identified as provincial grammar
        assertTrue("KPK grammar book must be recognized as provincial grammar", StudyViewModel.isProvincialGrammarBook(kpkGrammarBook))
        // Must NOT be identified as general book
        assertFalse("KPK grammar book must NEVER be recognized as general book", StudyViewModel.isGeneralBook(kpkGrammarBook))
    }

    @Test
    fun provincialGeneralBook_isIdentifiedCorrectly() {
        val kpkGeneralBook = BookEntity(
            title = "KPK General Knowledge & Informative Guide",
            provinceCode = "kpk",
            classLevel = -1,
            subject = "General Knowledge",
            bookType = "GENERAL",
            fileLink = "https://example.com/kpk_gk.pdf",
            publisher = "KPTB"
        )

        // Must NOT be provincial grammar
        assertFalse("KPK general book is not grammar", StudyViewModel.isProvincialGrammarBook(kpkGeneralBook))
        // Must be recognized as general book
        assertTrue("KPK general book must be recognized as general book", StudyViewModel.isGeneralBook(kpkGeneralBook))
    }

    @Test
    fun nationalGeneralBook_isIdentifiedAsGeneral() {
        val nationalBook = BookEntity(
            title = "Everyday Science & Computer Basics",
            provinceCode = "general",
            classLevel = 0,
            subject = "Computer Skills",
            bookType = "GENERAL",
            fileLink = "https://example.com/general.pdf"
        )

        assertFalse(StudyViewModel.isProvincialGrammarBook(nationalBook))
        assertTrue(StudyViewModel.isGeneralBook(nationalBook))
    }

    @Test
    fun adminCredentials_matchExpectedValues() {
        assertEquals("onstudy13", StudyViewModel.ADMIN_USERNAME)
        assertEquals("onstudy13@gmail.com", StudyViewModel.ADMIN_EMAIL)
        assertEquals("onstudy13.1311", StudyViewModel.ADMIN_PASSWORD)
    }

    @Test
    fun assistIqModels_prioritizeFastValidFlashModels() {
        val fastModels = com.example.data.remote.AssistIqService.FAST_MODELS
        val detailedModels = com.example.data.remote.AssistIqService.DETAILED_MODELS

        assertTrue(fastModels.isNotEmpty())
        assertTrue(detailedModels.isNotEmpty())
        assertTrue(fastModels.first().contains("flash"))
        assertFalse(fastModels.any { it.contains("3.6") || it.contains("3.7") || it.contains("3.8") })
    }

    @Test
    fun chatMessageEntity_supportsMultimodalAttachmentsWithSafeDefaults() {
        val textMsg = com.example.data.local.ChatMessageEntity(
            text = "What is inertia?",
            isUser = true
        )
        assertNull(textMsg.attachmentPath)
        assertNull(textMsg.attachmentType)

        val imageMsg = com.example.data.local.ChatMessageEntity(
            text = "Solve this math question",
            isUser = true,
            attachmentPath = "/data/user/0/app/files/assistiq_media/img_1.jpg",
            attachmentType = "IMAGE"
        )
        assertEquals("IMAGE", imageMsg.attachmentType)
        assertTrue(imageMsg.text.isNotBlank())

        val voiceMsg = com.example.data.local.ChatMessageEntity(
            sessionId = 3L,
            text = "Voice message (00:08)",
            isUser = true,
            attachmentPath = "/data/user/0/app/files/assistiq_media/voice_1.wav",
            attachmentType = "AUDIO"
        )
        assertEquals("AUDIO", voiceMsg.attachmentType)
        assertEquals(3L, voiceMsg.sessionId)
        assertNotNull(voiceMsg.attachmentPath)
    }

    @Test
    fun assistIqHistoryLimit_isCappedAtFiveSessions() {
        assertEquals(5, com.example.data.repository.StudyRepository.MAX_CHAT_HISTORY_SESSIONS)
        val session = com.example.data.local.ChatSessionEntity(
            id = 1L,
            title = "Newton's Laws Revision",
            preview = "First law of motion states..."
        )
        assertEquals("Newton's Laws Revision", session.title)
        assertTrue(session.updatedAt > 0L)
    }
}


