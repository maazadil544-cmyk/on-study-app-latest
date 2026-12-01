package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.BookEntity
import com.example.data.local.BookmarkEntity
import com.example.data.local.NoteEntity
import com.example.data.model.BookType
import com.example.ui.components.AppTopBar
import com.example.ui.components.BookCoverImage
import com.example.ui.theme.*
import com.example.ui.viewmodel.Screen
import com.example.ui.viewmodel.StudyViewModel
import com.example.ui.viewmodel.UiMessage
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun BookmarksScreen(viewModel: StudyViewModel) {
    val selectedTab by viewModel.selectedSavedTab.collectAsStateWithLifecycle()
    val bookmarks by viewModel.allBookmarks.collectAsStateWithLifecycle()
    val allBooks by viewModel.allBooks.collectAsStateWithLifecycle()
    val notes by viewModel.allNotes.collectAsStateWithLifecycle()

    var selectedBookmarkForPreview by remember { mutableStateOf<BookmarkEntity?>(null) }
    var showEditorDialogForNote by remember { mutableStateOf<NoteEntity?>(null) }
    var isCreatingNewNote by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = Slate50,
        topBar = {
            AppTopBar(
                title = "Saved",
                subtitle = "${bookmarks.size} Bookmarks • ${notes.size} Notes",
                showBackButton = true,
                onBackClick = { viewModel.navigateBack() },
                viewModel = viewModel
            )
        },
        bottomBar = {
            GeometricBottomNavigation(viewModel = viewModel, currentScreen = Screen.BOOKMARKS)
        },
        floatingActionButton = {
            if (selectedTab == 1) {
                FloatingActionButton(
                    onClick = {
                        isCreatingNewNote = true
                        showEditorDialogForNote = NoteEntity(title = "", content = "")
                    },
                    containerColor = Emerald600,
                    contentColor = Color.White,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .shadow(6.dp, RoundedCornerShape(18.dp), spotColor = Emerald600)
                        .testTag("add_note_fab")
                ) {
                    Icon(imageVector = Icons.Default.Add, contentDescription = "Add New Note")
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Segmented Pill Switcher: 1. Bookmarks | 2. Notes
            Surface(
                color = Color.White,
                border = BorderStroke(1.dp, Slate200),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SavedTabChip(
                        label = "Bookmarks",
                        count = bookmarks.size,
                        icon = Icons.Outlined.BookmarkBorder,
                        selectedIcon = Icons.Filled.Bookmark,
                        isSelected = selectedTab == 0,
                        testTag = "saved_tab_bookmarks",
                        onClick = { viewModel.selectedSavedTab.value = 0 },
                        modifier = Modifier.weight(1f)
                    )
                    SavedTabChip(
                        label = "Notes",
                        count = notes.size,
                        icon = Icons.Outlined.EditNote,
                        selectedIcon = Icons.Filled.EditNote,
                        isSelected = selectedTab == 1,
                        testTag = "saved_tab_notes",
                        onClick = { viewModel.selectedSavedTab.value = 1 },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    fadeIn(animationSpec = tween(160)) togetherWith fadeOut(animationSpec = tween(120))
                },
                label = "SavedTabTransition",
                modifier = Modifier.weight(1f)
            ) { tab ->
                if (tab == 0) {
                    SavedBookmarksContent(
                        bookmarks = bookmarks,
                        allBooks = allBooks,
                        onOpenPreview = { selectedBookmarkForPreview = it },
                        onDeleteBookmark = { viewModel.deleteBookmark(it) }
                    )
                } else {
                    SavedNotesContent(
                        notes = notes,
                        onCreateFirstNote = {
                            isCreatingNewNote = true
                            showEditorDialogForNote = NoteEntity(title = "", content = "")
                        },
                        onEditNote = { note ->
                            isCreatingNewNote = false
                            showEditorDialogForNote = note
                        },
                        onDeleteNote = { viewModel.deleteNote(it) }
                    )
                }
            }
        }
    }

    // Bookmark Saved Message Preview Dialog (shown before redirecting to specific page)
    selectedBookmarkForPreview?.let { bookmark ->
        val matchedBook = allBooks.firstOrNull { it.id == bookmark.bookId }

        AlertDialog(
            onDismissRequest = { selectedBookmarkForPreview = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = Color.White,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFFEF3C7)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Bookmark,
                            contentDescription = null,
                            tint = Color(0xFFD97706),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Saved Bookmark",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = Slate900
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Page ${bookmark.pageNumber} • ${bookmark.provinceCode.uppercase()}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = Emerald700,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Slate50,
                        border = BorderStroke(1.dp, Slate200),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (matchedBook != null) {
                                BookCoverImage(
                                    coverImage = matchedBook.coverImage,
                                    title = matchedBook.title,
                                    subject = matchedBook.subject,
                                    bookType = BookType.fromString(matchedBook.bookType),
                                    fileLink = matchedBook.fileLink,
                                    modifier = Modifier
                                        .width(42.dp)
                                        .height(56.dp),
                                    cornerRadius = 8.dp,
                                    elevation = 2.dp
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = bookmark.bookTitle,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = Slate900
                                    ),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${if (bookmark.classLevel == 0) "Grammar & Composition" else "Class ${bookmark.classLevel}"} • ${bookmark.subject}",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = Slate600,
                                        fontSize = 11.5.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Emerald100
                                ) {
                                    Text(
                                        text = bookmark.chapterTitle,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = Emerald800,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.5.sp
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (bookmark.noteSnippet.isNotBlank()) Color(0xFFFFFBEB) else Slate50,
                        border = BorderStroke(
                            1.dp,
                            if (bookmark.noteSnippet.isNotBlank()) Color(0xFFFDE68A) else Slate200
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.StickyNote2,
                                    contentDescription = null,
                                    tint = if (bookmark.noteSnippet.isNotBlank()) Color(0xFFD97706) else Slate500,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Saved Message",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = if (bookmark.noteSnippet.isNotBlank()) Color(0xFF92400E) else Slate700
                                    )
                                )
                            }

                            Text(
                                text = if (bookmark.noteSnippet.isNotBlank()) {
                                    bookmark.noteSnippet
                                } else {
                                    "No custom message added. Saved at Page ${bookmark.pageNumber} (${bookmark.chapterTitle})."
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = if (bookmark.noteSnippet.isNotBlank()) Slate900 else Slate600,
                                    lineHeight = 20.sp,
                                    fontSize = 13.5.sp
                                )
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        selectedBookmarkForPreview = null
                        if (matchedBook != null) {
                            viewModel.openReader(matchedBook, bookmark.pageNumber)
                        } else {
                            viewModel.uiMessage.tryEmit(
                                UiMessage("Book '${bookmark.bookTitle}' is no longer in the catalog.", isError = true)
                            )
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Emerald600),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("bookmark_preview_open_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoStories,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Open (Page ${bookmark.pageNumber})",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { selectedBookmarkForPreview = null },
                    modifier = Modifier.testTag("bookmark_preview_close_button")
                ) {
                    Text("Close", color = Slate600, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    // Note Editor Dialog
    showEditorDialogForNote?.let { note ->
        NoteEditorDialog(
            initialNote = note,
            isNew = isCreatingNewNote,
            onDismiss = { showEditorDialogForNote = null },
            onSave = { updatedNote ->
                viewModel.saveNote(updatedNote)
                showEditorDialogForNote = null
            }
        )
    }
}

@Composable
private fun SavedTabChip(
    label: String,
    count: Int,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selectedIcon: androidx.compose.ui.graphics.vector.ImageVector,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) Emerald600 else Color.Transparent,
        animationSpec = tween(160),
        label = "SavedTabBg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (isSelected) Color.White else Slate600,
        animationSpec = tween(160),
        label = "SavedTabContent"
    )

    Row(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(testTag),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (isSelected) selectedIcon else icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp,
                color = contentColor
            ),
            maxLines = 1,
            softWrap = false
        )
        Spacer(modifier = Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(if (isSelected) Color.White.copy(alpha = 0.22f) else Slate100)
                .padding(horizontal = 7.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = if (isSelected) Color.White else Slate700
                ),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun SavedBookmarksContent(
    bookmarks: List<BookmarkEntity>,
    allBooks: List<BookEntity>,
    onOpenPreview: (BookmarkEntity) -> Unit,
    onDeleteBookmark: (Long) -> Unit
) {
    if (bookmarks.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFFEF08A)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BookmarkBorder,
                        contentDescription = null,
                        tint = Color(0xFFCA8A04),
                        modifier = Modifier.size(34.dp)
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "No Bookmarks Saved",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        color = Slate800
                    )
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Tap the bookmark icon on any guide or chapter while studying to quick-save it here.",
                    style = MaterialTheme.typography.bodySmall.copy(color = Slate500),
                    textAlign = TextAlign.Center
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)
        ) {
            items(bookmarks, key = { it.id }) { bookmark ->
                val matchedBook = allBooks.firstOrNull { it.id == bookmark.bookId }

                Surface(
                    onClick = { onOpenPreview(bookmark) },
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, Slate200),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bookmark_item_${bookmark.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (matchedBook != null) {
                            BookCoverImage(
                                coverImage = matchedBook.coverImage,
                                title = matchedBook.title,
                                subject = matchedBook.subject,
                                bookType = BookType.fromString(matchedBook.bookType),
                                fileLink = matchedBook.fileLink,
                                modifier = Modifier
                                    .width(40.dp)
                                    .height(54.dp),
                                cornerRadius = 8.dp,
                                elevation = 1.dp
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFFEF9C3)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Bookmark,
                                    contentDescription = null,
                                    tint = Color(0xFFCA8A04),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bookmark.bookTitle,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.5.sp,
                                    color = Slate900
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${bookmark.provinceCode.uppercase()} • ${if (bookmark.classLevel == 0) "Grammar" else "Class ${bookmark.classLevel}"} • Page ${bookmark.pageNumber}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = Emerald600,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = bookmark.chapterTitle,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = Slate600,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 11.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (bookmark.noteSnippet.isNotBlank()) {
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = "\"${bookmark.noteSnippet}\"",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = Slate500,
                                        fontSize = 11.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        IconButton(
                            onClick = { onDeleteBookmark(bookmark.id) },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Slate100)
                                .testTag("delete_bookmark_${bookmark.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "Delete bookmark",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedNotesContent(
    notes: List<NoteEntity>,
    onCreateFirstNote: () -> Unit,
    onEditNote: (NoteEntity) -> Unit,
    onDeleteNote: (Long) -> Unit
) {
    if (notes.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(Emerald100),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.EditNote,
                        contentDescription = null,
                        tint = Emerald700,
                        modifier = Modifier.size(34.dp)
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "No Notes Created",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        color = Slate800
                    )
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Write your own formulas, chapter summaries, and revision cheat-sheets.",
                    style = MaterialTheme.typography.bodySmall.copy(color = Slate500),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onCreateFirstNote,
                    colors = ButtonDefaults.buttonColors(containerColor = Emerald600),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(imageVector = Icons.Default.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Create First Note", fontWeight = FontWeight.Bold)
                }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 84.dp)
        ) {
            items(notes, key = { it.id }) { note ->
                val colorPalette = listOf(
                    Pair(Color(0xFFCCFBF1), Emerald600),
                    Pair(Color(0xFFE0F2FE), Color(0xFF0369A1)),
                    Pair(Color(0xFFFEF3C7), Color(0xFFB45309)),
                    Pair(Color(0xFFF3E8FF), Color(0xFF7E22CE)),
                    Pair(Color(0xFFFFE4E6), Color(0xFFBE123C))
                )
                val (bgContainer, accentColor) = colorPalette.getOrElse(note.colorIndex % colorPalette.size) {
                    colorPalette.first()
                }

                Surface(
                    onClick = { onEditNote(note) },
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, Slate200),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("note_card_${note.id}")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = bgContainer,
                                modifier = Modifier.weight(1f, fill = false)
                            ) {
                                Text(
                                    text = note.subject ?: "General Note",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = accentColor,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                IconButton(
                                    onClick = { onEditNote(note) },
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Slate100)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Edit,
                                        contentDescription = "Edit note",
                                        tint = Slate600,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteNote(note.id) },
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Slate100)
                                        .testTag("delete_note_${note.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = "Delete note",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = note.title,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = Slate900
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        if (!note.bookTitle.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Linked to: ${note.bookTitle}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = Emerald600,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (note.content.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = note.content,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = Slate600,
                                    lineHeight = 19.sp,
                                    fontSize = 13.sp
                                ),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        val dateStr = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault()).format(Date(note.updatedAt))
                        Text(
                            text = "Updated $dateStr",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = Slate400,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            )
                        )
                    }
                }
            }
        }
    }
}
