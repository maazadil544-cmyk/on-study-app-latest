package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.*
import com.example.data.model.BookType
import com.example.data.model.Province
import com.example.data.repository.StudyRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

enum class Screen {
    SPLASH,
    LOGIN,            // First-time & returning authentication screen
    HOME,             // Province Selection
    CLASS_SELECT,     // Class 1 to 12
    BOOK_LIST,        // Books & Guides for Province + Class
    GENERAL_BOOKS,    // General Books Hub (Grammar, Health Care, Science, GK, etc.)
    READER,           // In-App PDF / Study Reader
    BOOKMARKS,        // Bookmarks Hub
    NOTES,            // Notes Hub
    NEWS,             // News & Announcements
    SETTINGS,         // Settings & Storage
    ADMIN_PANEL,      // Admin Content Management
    ASSIST_IQ         // Smart AI Study Assistant
}

enum class ReaderThemeMode {
    LIGHT,
    SEPIA,
    DARK
}

data class UiMessage(val text: String, val isError: Boolean = false)

class StudyViewModel(application: Application) : AndroidViewModel(application) {

    private val repository: StudyRepository
    private val prefs = application.getSharedPreferences("onstudy_session_prefs", Context.MODE_PRIVATE)

    // Navigation and screen state
    val currentScreen = MutableStateFlow(Screen.SPLASH)
    val screenBackStack = mutableListOf<Screen>()

    // User Authentication state
    val isUserLoggedIn = MutableStateFlow(false)
    val loggedInUsername = MutableStateFlow("")
    val loggedInEmail = MutableStateFlow("")

    // Selection filters (Single and Multiple selection supported)
    val selectedProvince = MutableStateFlow(Province.PUNJAB)
    val selectedClassLevel = MutableStateFlow(10)
    val selectedSubjectFilter = MutableStateFlow<String?>("All")
    val selectedBookTypeFilter = MutableStateFlow<BookType?>(null)
    val selectedSubjectsFilter = MutableStateFlow<Set<String>>(emptySet())
    val selectedBookTypesFilter = MutableStateFlow<Set<BookType>>(emptySet())
    val searchQuery = MutableStateFlow("")

    // Active Reader State
    val activeReaderBook = MutableStateFlow<BookEntity?>(null)
    val readerThemeMode = MutableStateFlow(ReaderThemeMode.LIGHT)
    val readerFontSize = MutableStateFlow(16f)
    val readerCurrentPage = MutableStateFlow(1)

    // Admin & UI Sheets
    val isAdminLoggedIn = MutableStateFlow(false)
    val isAdminMode = MutableStateFlow(false)
    val showMoreBottomSheet = MutableStateFlow(false)
    val selectedSavedTab = MutableStateFlow(0) // 0: Bookmarks, 1: Notes
    val currentMoreTab = MutableStateFlow(0) // Legacy index kept for compatibility

    // Storage info
    val storageUsedMb = MutableStateFlow("0.0 MB")

    // Network & Connectivity State
    val isOnline: StateFlow<Boolean> = com.example.data.util.NetworkUtils.observeNetworkState(application)
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.example.data.util.NetworkUtils.isOnline(application))

    // Firebase Sync State
    val isSyncingWithFirebase = MutableStateFlow(false)
    val lastFirebaseSyncTime = MutableStateFlow("Auto-sync enabled")
    val firebaseDatabaseUrl = MutableStateFlow(com.example.data.remote.FirebaseRealtimeDbManager.DEFAULT_DATABASE_URL)

    // Notifications / Snackbars
    val uiMessage = MutableSharedFlow<UiMessage>()

    init {
        val database = AppDatabase.getDatabase(application)
        repository = StudyRepository(application, database.appDao())
        firebaseDatabaseUrl.value = repository.firebaseManager.databaseUrl

        // Restore saved session if any
        val savedLoggedIn = prefs.getBoolean(PREF_IS_LOGGED_IN, false)
        val savedAdmin = prefs.getBoolean(PREF_IS_ADMIN, false)
        val savedUsername = prefs.getString(PREF_USERNAME, "") ?: ""
        val savedEmail = prefs.getString(PREF_EMAIL, "") ?: ""

        isUserLoggedIn.value = savedLoggedIn
        isAdminLoggedIn.value = savedAdmin
        loggedInUsername.value = savedUsername
        loggedInEmail.value = savedEmail

        viewModelScope.launch {
            if (com.example.data.util.NetworkUtils.isOnline(application)) {
                launch { repository.warmUpAssistIqConnection() }
            }
            repository.initializeDataIfNeeded()
            updateStorageUsage()
            repository.refreshRemoteGeminiApiKey()
            if (com.example.data.util.NetworkUtils.isOnline(application)) {
                syncWithFirebase(silent = true)
            }
        }

        // Auto-sync when internet reconnects
        viewModelScope.launch {
            isOnline.collect { online ->
                if (online) {
                    syncWithFirebase(silent = true)
                }
            }
        }
    }

    // Repository Flows
    val allBooks: StateFlow<List<BookEntity>> = repository.getAllBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloadedBooks: StateFlow<List<BookEntity>> = repository.getDownloadedBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentReads: StateFlow<List<BookEntity>> = repository.getRecentReads()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allBookmarks: StateFlow<List<BookmarkEntity>> = repository.getAllBookmarks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allNotes: StateFlow<List<NoteEntity>> = repository.getAllNotes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pinnedNewsIds = MutableStateFlow<Set<Long>>(loadPinnedNewsIds())

    val allNews: StateFlow<List<NewsEntity>> = combine(
        repository.getAllNews(),
        pinnedNewsIds
    ) { list, pinnedSet ->
        list.sortedWith(
            compareByDescending<NewsEntity> { pinnedSet.contains(it.id) }
                .thenByDescending { it.id }
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeChatSessionId = MutableStateFlow<Long?>(
        prefs.getLong(PREF_ACTIVE_CHAT_SESSION_ID, 0L).takeIf { it > 0L }
    )

    val chatSessions: StateFlow<List<ChatSessionEntity>> = repository.getRecentChatSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val chatMessages: StateFlow<List<ChatMessageEntity>> = activeChatSessionId
        .flatMapLatest { sessionId ->
            if (sessionId == null || sessionId <= 0L) {
                flowOf(emptyList())
            } else {
                repository.getChatMessagesForSession(sessionId)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val isChatbotThinking = MutableStateFlow(false)
    val pendingChatPrompt = MutableStateFlow<String?>(null)
    val pendingChatImageUri = MutableStateFlow<Uri?>(null)
    val pendingPageContextLabel = MutableStateFlow<String?>(null)

    val unreadNewsCount: StateFlow<Int> = repository.getUnreadNewsCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val selectedGeneralProvince = MutableStateFlow<String>("all")

    val generalBooks: StateFlow<List<BookEntity>> = allBooks.map { list ->
        list.filter { isGeneralBook(it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val generalSubjects: StateFlow<List<String>> = generalBooks.map { list ->
        listOf("All") + list.map { it.subject }.distinct().sorted()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), listOf("All"))

    private data class FilterCriteria(
        val province: Province,
        val classLevel: Int,
        val subjects: Set<String>,
        val bookTypes: Set<BookType>,
        val singleSubject: String?,
        val singleBookType: BookType?,
        val query: String
    )

    private val filterCriteria = combine(
        selectedProvince,
        selectedClassLevel,
        selectedSubjectsFilter,
        selectedBookTypesFilter,
        searchQuery
    ) { prov, cls, subjects, types, query ->
        FilterCriteria(
            province = prov,
            classLevel = cls,
            subjects = subjects,
            bookTypes = types,
            singleSubject = selectedSubjectFilter.value,
            singleBookType = selectedBookTypeFilter.value,
            query = query
        )
    }

    // Filtered books for current province & class with full multi-selection support
    val currentClassBooks: StateFlow<List<BookEntity>> = combine(
        allBooks,
        filterCriteria
    ) { books, filter ->
        books.filter { book ->
            val matchProvince = book.provinceCode.equals(filter.province.code, ignoreCase = true)

            val matchClass = if (filter.classLevel == 0) {
                isProvincialGrammarBook(book) || (book.classLevel == 0 && !isGeneralBook(book))
            } else {
                book.classLevel == filter.classLevel && !isGeneralBook(book)
            }

            // Multi-choice subjects matching: If any subjects selected, book must match one of them; else check single fallback
            val matchSubject = if (filter.subjects.isNotEmpty()) {
                filter.subjects.any { it.equals(book.subject, ignoreCase = true) }
            } else {
                filter.singleSubject == null || filter.singleSubject == "All" || book.subject.equals(filter.singleSubject, ignoreCase = true)
            }

            // Multi-choice book types matching (e.g. Textbook + Guide together)
            val matchType = if (filter.classLevel == 0) true else {
                if (filter.bookTypes.isNotEmpty()) {
                    filter.bookTypes.any { it.name.equals(book.bookType, ignoreCase = true) }
                } else {
                    filter.singleBookType == null || book.bookType.equals(filter.singleBookType.name, ignoreCase = true)
                }
            }

            val matchQuery = filter.query.isBlank() ||
                book.title.contains(filter.query, ignoreCase = true) ||
                book.subject.contains(filter.query, ignoreCase = true) ||
                book.publisher.contains(filter.query, ignoreCase = true)

            matchProvince && matchClass && matchSubject && matchType && matchQuery
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Unique subjects list for filter chips
    val availableSubjects: StateFlow<List<String>> = combine(allBooks, selectedProvince, selectedClassLevel) { books, prov, cls ->
        val subjects = if (cls == 0) {
            books.filter {
                it.provinceCode.equals(prov.code, ignoreCase = true) &&
                (isProvincialGrammarBook(it) || (it.classLevel == 0 && !isGeneralBook(it)))
            }.map { it.subject }.distinct().sorted()
        } else {
            books.filter { it.provinceCode.equals(prov.code, ignoreCase = true) && it.classLevel == cls && !isGeneralBook(it) }
                .map { it.subject }
                .distinct()
                .sorted()
        }
        listOf("All") + subjects
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), listOf("All"))

    // Navigation Methods
    fun navigateTo(screen: Screen, addToBackStack: Boolean = true) {
        val resolvedScreen = if (screen == Screen.NOTES) {
            selectedSavedTab.value = 1
            Screen.BOOKMARKS
        } else {
            screen
        }
        if (addToBackStack && currentScreen.value != resolvedScreen) {
            screenBackStack.add(currentScreen.value)
        }
        currentScreen.value = resolvedScreen
        showMoreBottomSheet.value = false
    }

    fun openSaved(tabIndex: Int = 0) {
        selectedSavedTab.value = tabIndex.coerceIn(0, 1)
        navigateTo(Screen.BOOKMARKS)
    }

    fun navigateBack(): Boolean {
        if (screenBackStack.isNotEmpty()) {
            val previous = screenBackStack.removeAt(screenBackStack.size - 1)
            currentScreen.value = previous
            return true
        }
        return false
    }

    fun selectProvince(province: Province) {
        selectedProvince.value = province
        navigateTo(Screen.CLASS_SELECT)
    }

    fun openGeneralBooks(provinceCode: String? = null, subject: String? = null) {
        if (!provinceCode.isNullOrBlank()) {
            selectedGeneralProvince.value = provinceCode.lowercase()
        }
        selectedSubjectFilter.value = subject ?: "All"
        searchQuery.value = ""
        com.example.adsterra.AdsterraManager.triggerPopunder(getApplication())
        navigateTo(Screen.GENERAL_BOOKS)
    }

    fun toggleSubjectFilter(subject: String) {
        if (subject == "All") {
            selectedSubjectsFilter.value = emptySet()
            selectedSubjectFilter.value = "All"
        } else {
            val current = selectedSubjectsFilter.value.toMutableSet()
            if (current.contains(subject)) {
                current.remove(subject)
            } else {
                current.add(subject)
            }
            selectedSubjectsFilter.value = current
            selectedSubjectFilter.value = if (current.isEmpty()) "All" else current.first()
        }
    }

    fun toggleBookTypeFilter(type: BookType?) {
        if (type == null) {
            selectedBookTypesFilter.value = emptySet()
            selectedBookTypeFilter.value = null
        } else {
            val current = selectedBookTypesFilter.value.toMutableSet()
            if (current.contains(type)) {
                current.remove(type)
            } else {
                current.add(type)
            }
            selectedBookTypesFilter.value = current
            selectedBookTypeFilter.value = current.firstOrNull()
        }
    }

    fun clearAllFilters() {
        selectedSubjectsFilter.value = emptySet()
        selectedBookTypesFilter.value = emptySet()
        selectedSubjectFilter.value = "All"
        selectedBookTypeFilter.value = null
        searchQuery.value = ""
    }

    fun selectClass(classLevel: Int) {
        selectedClassLevel.value = classLevel
        selectedSubjectsFilter.value = emptySet()
        selectedBookTypesFilter.value = emptySet()
        selectedSubjectFilter.value = "All"
        selectedBookTypeFilter.value = null
        searchQuery.value = ""
        navigateTo(Screen.BOOK_LIST)
    }

    fun selectGrammarCategory() {
        selectedClassLevel.value = 0
        selectedSubjectsFilter.value = emptySet()
        selectedBookTypesFilter.value = emptySet()
        selectedSubjectFilter.value = "All"
        selectedBookTypeFilter.value = null
        searchQuery.value = ""
        navigateTo(Screen.BOOK_LIST)
    }

    fun refreshGeminiApiKeyFromCloud() {
        viewModelScope.launch {
            launch { repository.warmUpAssistIqConnection() }
            val key = repository.refreshRemoteGeminiApiKey()
            if (!key.isNullOrBlank()) {
                currentGeminiApiKey.value = key
            }
        }
    }

    fun openReader(book: BookEntity, page: Int = 1) {
        activeReaderBook.value = book
        readerCurrentPage.value = if (page > 0) page else (if (book.lastReadPage > 0) book.lastReadPage else 1)
        navigateTo(Screen.READER)
        viewModelScope.launch {
            repository.recordReadingProgress(book.id, readerCurrentPage.value)
            val localPath = book.localFilePath
            val fileExists = !localPath.isNullOrBlank() && java.io.File(localPath).exists() && java.io.File(localPath).length() > 500
            if (!book.isDownloaded || !fileExists) {
                val success = repository.downloadBook(book)
                val refreshed = repository.getBookById(book.id)
                if (refreshed != null) {
                    activeReaderBook.value = refreshed
                }
            }
        }
    }

    fun getEmbedViewUrl(rawUrl: String, page: Int = 1): String = repository.resolveEmbedViewUrl(rawUrl, page)

    // Actions
    fun downloadBook(book: BookEntity) {
        viewModelScope.launch {
            uiMessage.emit(UiMessage("Downloading '${book.title}' for offline reading..."))
            val success = repository.downloadBook(book)
            updateStorageUsage()
            val refreshed = repository.getBookById(book.id)
            if (refreshed != null && activeReaderBook.value?.id == book.id) {
                activeReaderBook.value = refreshed
            }
            if (success) {
                val pages = refreshed?.totalPages ?: book.totalPages
                uiMessage.emit(UiMessage("Downloaded '${book.title}' ($pages pages) successfully! Ready offline."))
            } else {
                uiMessage.emit(
                    UiMessage(
                        "Could not download '${book.title}'. Please ensure the Google Drive file permission is set to 'Anyone with the link' and check your internet.",
                        isError = true
                    )
                )
            }
        }
    }

    fun removeDownload(book: BookEntity) {
        viewModelScope.launch {
            repository.removeDownloadedFile(book)
            updateStorageUsage()
            uiMessage.emit(UiMessage("Removed download for '${book.title}'"))
        }
    }

    fun clearAllDownloads() {
        viewModelScope.launch {
            repository.clearAllDownloads()
            updateStorageUsage()
            uiMessage.emit(UiMessage("All downloaded books cleared from storage."))
        }
    }

    fun updateStorageUsage() {
        viewModelScope.launch {
            val bytes = repository.getTotalStorageUsedBytes()
            val mb = bytes / (1024.0 * 1024.0)
            storageUsedMb.value = String.format("%.2f MB", mb)
        }
    }

    fun toggleBookmark(book: BookEntity) {
        viewModelScope.launch {
            repository.toggleBookBookmark(book.id, book.isBookmarked)
            if (!book.isBookmarked) {
                repository.addBookmark(
                    BookmarkEntity(
                        bookId = book.id,
                        bookTitle = book.title,
                        subject = book.subject,
                        classLevel = book.classLevel,
                        provinceCode = book.provinceCode,
                        pageNumber = 1,
                        chapterTitle = "Chapter 1",
                        noteSnippet = "Bookmarked from catalog"
                    )
                )
                uiMessage.emit(UiMessage("Added to Bookmarks"))
            } else {
                repository.removeBookmarkForPage(book.id, 1)
                uiMessage.emit(UiMessage("Removed from Bookmarks"))
            }
        }
    }

    fun addPageBookmark(book: BookEntity, pageNumber: Int, chapterTitle: String, noteSnippet: String = "") {
        viewModelScope.launch {
            repository.addBookmark(
                BookmarkEntity(
                    bookId = book.id,
                    bookTitle = book.title,
                    subject = book.subject,
                    classLevel = book.classLevel,
                    provinceCode = book.provinceCode,
                    pageNumber = pageNumber,
                    chapterTitle = chapterTitle,
                    noteSnippet = noteSnippet
                )
            )
            uiMessage.emit(UiMessage("Page $pageNumber bookmarked!"))
        }
    }

    fun deleteBookmark(id: Long) {
        viewModelScope.launch {
            repository.removeBookmark(id)
            uiMessage.emit(UiMessage("Bookmark deleted"))
        }
    }

    fun saveNote(note: NoteEntity) {
        viewModelScope.launch {
            repository.saveNote(note)
            uiMessage.emit(UiMessage("Note saved successfully!"))
        }
    }

    fun deleteNote(id: Long) {
        viewModelScope.launch {
            repository.deleteNote(id)
            uiMessage.emit(UiMessage("Note deleted"))
        }
    }

    fun markNewsAsRead(id: Long) {
        viewModelScope.launch {
            repository.markNewsAsRead(id)
        }
    }

    fun markAllNewsAsRead(showFeedback: Boolean = false) {
        viewModelScope.launch {
            repository.markAllNewsAsRead()
            if (showFeedback) {
                uiMessage.emit(UiMessage("All updates marked as read"))
            }
        }
    }

    fun togglePinNews(newsId: Long) {
        val current = pinnedNewsIds.value.toMutableSet()
        val isNowPinned = if (current.contains(newsId)) {
            current.remove(newsId)
            false
        } else {
            current.add(newsId)
            true
        }
        pinnedNewsIds.value = current
        savePinnedNewsIds(current)
        viewModelScope.launch {
            uiMessage.emit(UiMessage(if (isNowPinned) "Notification pinned to top" else "Notification unpinned"))
        }
    }

    private fun loadPinnedNewsIds(): Set<Long> {
        val stringSet = prefs.getStringSet(PREF_PINNED_NEWS_IDS, emptySet()) ?: emptySet()
        return stringSet.mapNotNull { it.toLongOrNull() }.toSet()
    }

    private fun savePinnedNewsIds(ids: Set<Long>) {
        prefs.edit()
            .putStringSet(PREF_PINNED_NEWS_IDS, ids.map { it.toString() }.toSet())
            .apply()
    }

    // Admin & User Authentication
    companion object {
        private const val PREF_IS_LOGGED_IN = "pref_is_logged_in"
        private const val PREF_IS_ADMIN = "pref_is_admin"
        private const val PREF_USERNAME = "pref_username"
        private const val PREF_EMAIL = "pref_email"
        private const val PREF_PINNED_NEWS_IDS = "pref_pinned_news_ids"
        private const val PREF_ACTIVE_CHAT_SESSION_ID = "pref_active_chat_session_id"

        const val ADMIN_USERNAME = "onstudy13"
        const val ADMIN_EMAIL = "onstudy13@gmail.com"
        const val ADMIN_EMAIL_ALT = "onstudy13.1311@gmail.com"
        const val ADMIN_PASSWORD = "onstudy13.1311"

        fun isProvincialGrammarBook(book: BookEntity): Boolean {
            val isNotGeneralProv = !book.provinceCode.equals("general", ignoreCase = true)
            val isGrammarText = book.subject.contains("Grammar", ignoreCase = true) ||
                    book.subject.contains("Qawaid", ignoreCase = true) ||
                    book.subject.contains("Insha", ignoreCase = true) ||
                    book.title.contains("Grammar", ignoreCase = true)
            val isGrammarClass = (book.classLevel == 0) && !book.bookType.equals("GENERAL", ignoreCase = true)
            return isNotGeneralProv && (isGrammarClass || isGrammarText) && !book.bookType.equals("GENERAL", ignoreCase = true) && book.classLevel != -1
        }

        fun isGeneralBook(book: BookEntity): Boolean {
            // Provincial grammar books must NEVER appear in General Books
            if (isProvincialGrammarBook(book)) return false
            return book.provinceCode.equals("general", ignoreCase = true) ||
                    book.bookType.equals("GENERAL", ignoreCase = true) ||
                    book.classLevel == -1 ||
                    (book.classLevel == 0 && (book.subject.contains("Health", ignoreCase = true) ||
                            book.subject.contains("Knowledge", ignoreCase = true) ||
                            book.subject.contains("Computer", ignoreCase = true) ||
                            book.subject.contains("Science", ignoreCase = true) ||
                            book.subject.contains("Islamic", ignoreCase = true) ||
                            book.subject.contains("General", ignoreCase = true) ||
                            book.subject.contains("First Aid", ignoreCase = true)))
        }
    }

    private fun isMatchingAdminCredentials(identifier: String, pass: String): Boolean {
        val id = identifier.trim()
        val p = pass.trim()
        val isPassMatch = (p == ADMIN_PASSWORD || p == "admin123")
        val isIdMatch = id.equals(ADMIN_USERNAME, ignoreCase = true) ||
                id.equals(ADMIN_EMAIL, ignoreCase = true) ||
                id.equals(ADMIN_EMAIL_ALT, ignoreCase = true) ||
                id.equals("admin", ignoreCase = true)
        return isPassMatch && isIdMatch
    }

    private fun saveSession(isLoggedIn: Boolean, isAdmin: Boolean, username: String, email: String) {
        prefs.edit()
            .putBoolean(PREF_IS_LOGGED_IN, isLoggedIn)
            .putBoolean(PREF_IS_ADMIN, isAdmin)
            .putString(PREF_USERNAME, username)
            .putString(PREF_EMAIL, email)
            .apply()
    }

    private fun clearSession() {
        prefs.edit().clear().apply()
    }

    fun loginUser(username: String, email: String, pass: String): Boolean {
        val u = username.trim()
        val e = email.trim()
        val p = pass.trim()

        if (u.isBlank() || e.isBlank() || p.isBlank()) {
            viewModelScope.launch {
                uiMessage.emit(UiMessage("Please enter Username, Email, and Password.", isError = true))
            }
            return false
        }

        // Check Admin Credentials:
        // Matches if password is onstudy13.1311 and either username is onstudy13 / admin OR email is onstudy13@gmail.com / onstudy13.1311@gmail.com
        val isAdminMatch = (p == ADMIN_PASSWORD || p == "admin123") &&
                (u.equals(ADMIN_USERNAME, ignoreCase = true) || u.equals("admin", ignoreCase = true) ||
                 e.equals(ADMIN_EMAIL, ignoreCase = true) || e.equals(ADMIN_EMAIL_ALT, ignoreCase = true))

        if (isAdminMatch) {
            isAdminLoggedIn.value = true
            isUserLoggedIn.value = true
            loggedInUsername.value = "Admin ($ADMIN_USERNAME)"
            loggedInEmail.value = if (e.isNotBlank()) e else ADMIN_EMAIL
            saveSession(isLoggedIn = true, isAdmin = true, username = ADMIN_USERNAME, email = ADMIN_EMAIL)
            navigateTo(Screen.ADMIN_PANEL, addToBackStack = false)
            viewModelScope.launch {
                uiMessage.emit(UiMessage("Admin access granted. Welcome back!"))
            }
            return true
        }

        // Regular Student Login
        isAdminLoggedIn.value = false
        isUserLoggedIn.value = true
        loggedInUsername.value = u
        loggedInEmail.value = e
        saveSession(isLoggedIn = true, isAdmin = false, username = u, email = e)
        navigateTo(Screen.HOME, addToBackStack = false)
        viewModelScope.launch {
            uiMessage.emit(UiMessage("Welcome, $u!"))
        }
        return true
    }

    fun loginAdmin(identifierOrEmail: String, pass: String): Boolean {
        val trimmed = identifierOrEmail.trim()
        val trimmedPass = pass.trim()
        if (isMatchingAdminCredentials(trimmed, trimmedPass)) {
            isAdminLoggedIn.value = true
            isUserLoggedIn.value = true
            loggedInUsername.value = "Admin ($ADMIN_USERNAME)"
            loggedInEmail.value = if (trimmed.contains("@")) trimmed else ADMIN_EMAIL
            saveSession(isLoggedIn = true, isAdmin = true, username = ADMIN_USERNAME, email = ADMIN_EMAIL)
            viewModelScope.launch {
                uiMessage.emit(UiMessage("Admin Access Granted!"))
            }
            return true
        } else {
            viewModelScope.launch {
                uiMessage.emit(UiMessage("Invalid Admin Credentials. Please check username/email and password.", isError = true))
            }
            return false
        }
    }

    fun logoutAdmin() {
        isAdminLoggedIn.value = false
        isUserLoggedIn.value = false
        loggedInUsername.value = ""
        loggedInEmail.value = ""
        clearSession()
        navigateTo(Screen.LOGIN, addToBackStack = false)
        viewModelScope.launch {
            uiMessage.emit(UiMessage("Logged out."))
        }
    }

    fun logoutUser() {
        isAdminLoggedIn.value = false
        isUserLoggedIn.value = false
        loggedInUsername.value = ""
        loggedInEmail.value = ""
        clearSession()
        navigateTo(Screen.LOGIN, addToBackStack = false)
        viewModelScope.launch {
            uiMessage.emit(UiMessage("Signed out."))
        }
    }

    fun addNewBookFromAdmin(book: BookEntity) {
        viewModelScope.launch {
            repository.addNewBook(book)
            uiMessage.emit(UiMessage("Book '${book.title}' saved with cover & synced to Firebase!"))
        }
    }

    suspend fun extractCoverFromPdf(
        pdfUrl: String,
        title: String = "",
        subject: String = "",
        classLevel: Int = 10,
        provinceCode: String = "punjab"
    ): String {
        return com.example.data.util.PdfCoverExtractor.extractCoverFromPdf(
            context = getApplication(),
            rawUrl = pdfUrl,
            fallbackTitle = title,
            fallbackSubject = subject,
            fallbackClass = classLevel,
            fallbackProvince = provinceCode
        )
    }

    fun updateBookFromAdmin(book: BookEntity) {
        viewModelScope.launch {
            repository.updateBook(book)
            uiMessage.emit(UiMessage("Book updated & synced across all devices!"))
        }
    }

    fun deleteBookFromAdmin(book: BookEntity) {
        viewModelScope.launch {
            repository.deleteBook(book)
            uiMessage.emit(UiMessage("Book deleted from Firebase & local catalog"))
        }
    }

    fun postNewsFromAdmin(news: NewsEntity) {
        viewModelScope.launch {
            repository.addNews(news)
            uiMessage.emit(UiMessage("Announcement posted & synced to all devices!"))
        }
    }

    fun deleteNewsFromAdmin(id: Long) {
        viewModelScope.launch {
            repository.deleteNews(id)
            uiMessage.emit(UiMessage("Announcement deleted from Firebase"))
        }
    }

    fun syncWithFirebase(silent: Boolean = false) {
        viewModelScope.launch {
            isSyncingWithFirebase.value = true
            val result = repository.syncWithFirebase()
            isSyncingWithFirebase.value = false
            val time = java.text.SimpleDateFormat("hh:mm a", java.util.Locale.getDefault()).format(java.util.Date())
            lastFirebaseSyncTime.value = "Synced at $time"
            if (!silent) {
                uiMessage.emit(
                    UiMessage(
                        result.message,
                        isError = !result.success
                    )
                )
            }
        }
    }

    fun updateFirebaseDatabaseUrl(newUrl: String) {
        repository.firebaseManager.databaseUrl = newUrl
        firebaseDatabaseUrl.value = repository.firebaseManager.databaseUrl
        viewModelScope.launch {
            uiMessage.emit(UiMessage("Firebase Database URL updated!"))
            syncWithFirebase()
        }
    }

    fun testFirebaseConnection(onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val result = repository.firebaseManager.testConnection()
            onResult(result.first, result.second)
        }
    }

    fun uploadAllCatalogToFirebase() {
        viewModelScope.launch {
            isSyncingWithFirebase.value = true
            val currentBooks = allBooks.value
            val success = repository.firebaseManager.uploadAllBooksBatch(currentBooks)
            isSyncingWithFirebase.value = false
            if (success) {
                uiMessage.emit(UiMessage("Uploaded all ${currentBooks.size} books to Firebase Realtime Database!"))
            } else {
                uiMessage.emit(UiMessage("Failed to upload batch to Firebase.", isError = true))
            }
        }
    }

    fun syncAllNewsToFirebase() {
        viewModelScope.launch {
            isSyncingWithFirebase.value = true
            val currentNews = allNews.value
            val success = repository.firebaseManager.uploadAllNewsBatch(currentNews)
            isSyncingWithFirebase.value = false
            if (success) {
                uiMessage.emit(UiMessage("Uploaded ${currentNews.size} announcements to Firebase!"))
            } else {
                uiMessage.emit(UiMessage("Failed to upload announcements to Firebase.", isError = true))
            }
        }
    }

    fun clearAllCatalogAndCloud() {
        viewModelScope.launch {
            isSyncingWithFirebase.value = true
            repository.deleteAllBooksFromEverywhere()
            isSyncingWithFirebase.value = false
            uiMessage.emit(UiMessage("All dummy books cleared from both Local & Firebase Cloud!"))
        }
    }

    fun setReaderPage(page: Int) {
        readerCurrentPage.value = page
        activeReaderBook.value?.let { book ->
            viewModelScope.launch {
                repository.recordReadingProgress(book.id, page)
            }
        }
    }

    val streamingAiReply = MutableStateFlow<String?>(null)
    val assistIqDetailedMode = MutableStateFlow(false)

    fun setAssistIqDetailedMode(detailed: Boolean) {
        assistIqDetailedMode.value = detailed
    }

    private fun setActiveChatSession(sessionId: Long?) {
        activeChatSessionId.value = sessionId
        if (sessionId != null && sessionId > 0L) {
            prefs.edit().putLong(PREF_ACTIVE_CHAT_SESSION_ID, sessionId).apply()
        } else {
            prefs.edit().remove(PREF_ACTIVE_CHAT_SESSION_ID).apply()
        }
    }

    // --- AssistIQ Actions ---
    fun openAssistIq(
        prompt: String? = null,
        imageUri: Uri? = null,
        pageContextLabel: String? = null
    ) {
        if (prompt != null || imageUri != null) {
            setActiveChatSession(null)
            pendingChatPrompt.value = prompt
            pendingChatImageUri.value = imageUri
            pendingPageContextLabel.value = pageContextLabel
        }
        navigateTo(Screen.ASSIST_IQ)
    }

    fun startNewChat() {
        if (isChatbotThinking.value) return
        streamingAiReply.value = null
        setActiveChatSession(null)
    }

    fun selectChatSession(sessionId: Long) {
        if (isChatbotThinking.value) return
        streamingAiReply.value = null
        setActiveChatSession(sessionId)
    }

    fun deleteChatSession(sessionId: Long) {
        if (isChatbotThinking.value) return
        viewModelScope.launch {
            repository.deleteChatSession(sessionId)
            if (activeChatSessionId.value == sessionId) {
                setActiveChatSession(null)
            }
            uiMessage.emit(UiMessage("Chat removed from history"))
        }
    }

    fun sendChatMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank() || isChatbotThinking.value) return

        viewModelScope.launch {
            isChatbotThinking.value = true
            streamingAiReply.value = ""
            try {
                val currentList = chatMessages.value
                val sessionId = repository.ensureChatSession(activeChatSessionId.value, trimmed)
                setActiveChatSession(sessionId)
                repository.sendChatMessageStreaming(
                    userText = trimmed,
                    history = currentList,
                    detailedMode = assistIqDetailedMode.value,
                    sessionId = sessionId,
                    onChunk = { partialText ->
                        streamingAiReply.value = partialText
                    }
                )
            } finally {
                streamingAiReply.value = null
                isChatbotThinking.value = false
            }
        }
    }

    fun sendImageChatMessage(
        text: String,
        imageUri: Uri,
        pageContextLabel: String? = null
    ) {
        val trimmed = text.trim()
        if (trimmed.isBlank() || isChatbotThinking.value) return

        viewModelScope.launch {
            isChatbotThinking.value = true
            streamingAiReply.value = ""
            try {
                val prepared = withContext(Dispatchers.IO) {
                    prepareImageForAssistIq(imageUri)
                }
                if (prepared == null) {
                    uiMessage.emit(UiMessage("Tasveer process nahi ho saki. Dobara koshish karein.", isError = true))
                    return@launch
                }
                val (savedFile, base64Data) = prepared
                val currentList = chatMessages.value
                val sessionSeed = if (!pageContextLabel.isNullOrBlank()) {
                    "${pageContextLabel.substringAfterLast("•").trim()} — $trimmed"
                } else {
                    trimmed
                }
                val promptOverride = if (!pageContextLabel.isNullOrBlank()) {
                    "The student shared this book page ($pageContextLabel). Answer their question accurately based on this page in Roman Urdu, Urdu, or English matching their question:\n$trimmed"
                } else {
                    null
                }
                val sessionId = repository.ensureChatSession(activeChatSessionId.value, sessionSeed)
                setActiveChatSession(sessionId)
                repository.sendChatMessageStreaming(
                    userText = trimmed,
                    history = currentList,
                    detailedMode = assistIqDetailedMode.value,
                    sessionId = sessionId,
                    attachmentPath = savedFile.absolutePath,
                    attachmentType = "IMAGE",
                    inlineDataBase64 = base64Data,
                    inlineMimeType = "image/jpeg",
                    aiPromptOverride = promptOverride,
                    onChunk = { partialText ->
                        streamingAiReply.value = partialText
                    }
                )
            } finally {
                streamingAiReply.value = null
                isChatbotThinking.value = false
            }
        }
    }

    fun sendVoiceChatMessage(audioFile: File, durationSeconds: Int) {
        if (isChatbotThinking.value) return

        viewModelScope.launch {
            if (!audioFile.exists() || audioFile.length() <= 1024L) {
                runCatching { audioFile.delete() }
                uiMessage.emit(UiMessage("Voice message bohat chota ya khali tha. Dobara record karein.", isError = true))
                return@launch
            }
            if (audioFile.length() > 4L * 1024L * 1024L) {
                runCatching { audioFile.delete() }
                uiMessage.emit(UiMessage("Voice message size limit (4 MB) se zyada hai.", isError = true))
                return@launch
            }

            isChatbotThinking.value = true
            streamingAiReply.value = ""
            try {
                val prepared = withContext(Dispatchers.IO) {
                    val mediaDir = File(getApplication<Application>().filesDir, "assistiq_media").apply {
                        if (!exists()) mkdirs()
                    }
                    val ext = if (audioFile.name.endsWith(".wav", ignoreCase = true)) "wav" else "m4a"
                    val persistedFile = File(mediaDir, "voice_${System.currentTimeMillis()}.$ext")
                    audioFile.copyTo(persistedFile, overwrite = true)
                    runCatching { audioFile.delete() }
                    val bytes = persistedFile.readBytes()
                    val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    persistedFile to base64
                }
                val (persistedFile, base64Data) = prepared
                val safeSeconds = durationSeconds.coerceIn(1, 60)
                val formattedDuration = String.format(java.util.Locale.US, "%02d:%02d", safeSeconds / 60, safeSeconds % 60)
                val displayText = "Voice message ($formattedDuration)"
                val promptForModel = "Listen carefully to the student's spoken audio and answer their study question clearly in the same language (Roman Urdu, Urdu, or English)."
                val mimeType = if (persistedFile.name.endsWith(".wav", ignoreCase = true)) "audio/wav" else "audio/mp4"

                val currentList = chatMessages.value
                val sessionId = repository.ensureChatSession(activeChatSessionId.value, displayText)
                setActiveChatSession(sessionId)
                repository.sendChatMessageStreaming(
                    userText = displayText,
                    history = currentList,
                    detailedMode = assistIqDetailedMode.value,
                    sessionId = sessionId,
                    attachmentPath = persistedFile.absolutePath,
                    attachmentType = "AUDIO",
                    inlineDataBase64 = base64Data,
                    inlineMimeType = mimeType,
                    aiPromptOverride = promptForModel,
                    onChunk = { partialText ->
                        streamingAiReply.value = partialText
                    }
                )
            } catch (e: Exception) {
                uiMessage.emit(UiMessage("Voice message send nahi ho saka: ${e.localizedMessage ?: "Error"}", isError = true))
            } finally {
                streamingAiReply.value = null
                isChatbotThinking.value = false
            }
        }
    }

    fun retryAssistIqPrompt(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank() || isChatbotThinking.value) return
        retryAssistIqMessage(
            ChatMessageEntity(
                sessionId = activeChatSessionId.value ?: 0L,
                text = trimmed,
                isUser = true,
                status = "SUCCESS"
            )
        )
    }

    fun retryAssistIqMessage(userMsg: ChatMessageEntity) {
        val trimmed = userMsg.text.trim()
        if (trimmed.isBlank() || isChatbotThinking.value) return

        viewModelScope.launch {
            isChatbotThinking.value = true
            streamingAiReply.value = ""
            try {
                val refreshedKey = repository.refreshRemoteGeminiApiKey()
                if (!refreshedKey.isNullOrBlank()) {
                    currentGeminiApiKey.value = refreshedKey
                }

                val (base64Data, mimeType, promptOverride) = withContext(Dispatchers.IO) {
                    val path = userMsg.attachmentPath
                    val file = if (!path.isNullOrBlank()) File(path) else null
                    if (userMsg.attachmentType == "IMAGE" && file != null && file.exists()) {
                        val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                        Triple(b64, "image/jpeg", null)
                    } else if (userMsg.attachmentType == "AUDIO" && file != null && file.exists()) {
                        val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                        val audioMime = when {
                            file.name.endsWith(".wav", ignoreCase = true) -> "audio/wav"
                            file.name.endsWith(".aac", ignoreCase = true) -> "audio/aac"
                            else -> "audio/mp4"
                        }
                        Triple(
                            b64,
                            audioMime,
                            "Listen carefully to the student's spoken audio and answer their study question clearly in the same language (Roman Urdu, Urdu, or English)."
                        )
                    } else {
                        Triple(null, null, null)
                    }
                }

                val currentList = chatMessages.value
                val sessionId = if (userMsg.sessionId > 0L) {
                    userMsg.sessionId
                } else {
                    repository.ensureChatSession(activeChatSessionId.value, trimmed)
                }
                setActiveChatSession(sessionId)
                repository.sendChatMessageStreaming(
                    userText = trimmed,
                    history = currentList,
                    detailedMode = assistIqDetailedMode.value,
                    sessionId = sessionId,
                    attachmentPath = userMsg.attachmentPath,
                    attachmentType = userMsg.attachmentType,
                    inlineDataBase64 = base64Data,
                    inlineMimeType = mimeType,
                    aiPromptOverride = promptOverride,
                    saveUserMessage = false,
                    onChunk = { partialText ->
                        streamingAiReply.value = partialText
                    }
                )
            } finally {
                streamingAiReply.value = null
                isChatbotThinking.value = false
            }
        }
    }

    private fun prepareImageForAssistIq(imageUri: Uri): Pair<File, String>? {
        return try {
            val resolver = getApplication<Application>().contentResolver
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(imageUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, boundsOpts)
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

            val maxDim = 1024
            var sampleSize = 1
            while ((boundsOpts.outWidth / sampleSize) > maxDim * 2 || (boundsOpts.outHeight / sampleSize) > maxDim * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = resolver.openInputStream(imageUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOpts)
            } ?: return null

            val exifRotation = runCatching {
                resolver.openInputStream(imageUri)?.use { input ->
                    when (ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            }.getOrDefault(0f)

            val oriented = if (exifRotation != 0f) {
                val matrix = Matrix().apply { postRotate(exifRotation) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val scaled = if (oriented.width > maxDim || oriented.height > maxDim) {
                val ratio = minOf(maxDim.toFloat() / oriented.width, maxDim.toFloat() / oriented.height)
                val targetW = (oriented.width * ratio).toInt().coerceAtLeast(1)
                val targetH = (oriented.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(oriented, targetW, targetH, true).also {
                    if (it !== oriented) oriented.recycle()
                }
            } else {
                oriented
            }

            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            var bytes = baos.toByteArray()
            if (bytes.size > 2_500_000) {
                baos.reset()
                scaled.compress(Bitmap.CompressFormat.JPEG, 66, baos)
                bytes = baos.toByteArray()
            }
            scaled.recycle()

            val mediaDir = File(getApplication<Application>().filesDir, "assistiq_media").apply {
                if (!exists()) mkdirs()
            }
            val savedFile = File(mediaDir, "img_${System.currentTimeMillis()}.jpg")
            savedFile.writeBytes(bytes)
            if (imageUri.scheme == "file") {
                imageUri.path?.let { srcPath ->
                    val cachePrefix = getApplication<Application>().cacheDir.absolutePath
                    if (srcPath.startsWith(cachePrefix)) {
                        runCatching { File(srcPath).delete() }
                    }
                }
            }
            val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            savedFile to base64
        } catch (e: Exception) {
            android.util.Log.e("StudyViewModel", "Failed preparing image: ${e.message}", e)
            null
        }
    }

    fun clearChatHistory() {
        viewModelScope.launch {
            streamingAiReply.value = null
            setActiveChatSession(null)
            repository.clearChatHistory()
            uiMessage.emit(UiMessage("Chat history cleared."))
        }
    }

    val currentGeminiApiKey = MutableStateFlow(repository.getCurrentGeminiApiKey())

    fun updateGeminiApiKeyFromAdmin(newKey: String, onComplete: (Boolean, String) -> Unit) {
        val trimmed = newKey.trim()
        if (trimmed.isBlank()) {
            onComplete(false, "Key cannot be empty")
            return
        }
        viewModelScope.launch {
            val (isValid, msg) = repository.testGeminiApiKey(trimmed)
            if (!isValid) {
                onComplete(false, "Key verification failed: $msg")
                return@launch
            }
            val saved = repository.updateRemoteGeminiApiKey(trimmed)
            if (saved) {
                currentGeminiApiKey.value = trimmed
                uiMessage.emit(UiMessage("Gemini API key updated & synced to cloud for all users!"))
                onComplete(true, "Key is valid and synced to Firebase cloud for all devices!")
            } else {
                onComplete(false, "Failed saving key to Firebase Realtime Database.")
            }
        }
    }

    fun testGeminiApiKey(key: String, onComplete: (Boolean, String) -> Unit) {
        val trimmed = key.trim()
        if (trimmed.isBlank()) {
            onComplete(false, "API key cannot be empty")
            return
        }
        viewModelScope.launch {
            val (isValid, msg) = repository.testGeminiApiKey(trimmed)
            onComplete(isValid, msg)
        }
    }
}
