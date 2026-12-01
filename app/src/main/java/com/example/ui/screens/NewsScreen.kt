package com.example.ui.screens

import android.content.Intent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.AppTopBar
import com.example.ui.theme.*
import com.example.ui.viewmodel.Screen
import com.example.ui.viewmodel.StudyViewModel

@Composable
fun NewsScreen(viewModel: StudyViewModel) {
    val newsList by viewModel.allNews.collectAsStateWithLifecycle()
    val pinnedIds by viewModel.pinnedNewsIds.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncingWithFirebase.collectAsStateWithLifecycle()
    val unreadCount by viewModel.unreadNewsCount.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Auto-read immediately whenever the Notification panel is open
    LaunchedEffect(unreadCount) {
        if (unreadCount > 0) {
            viewModel.markAllNewsAsRead(showFeedback = false)
        }
    }

    Scaffold(
        containerColor = Color.White,
        topBar = {
            AppTopBar(
                title = "Notifications",
                subtitle = "${newsList.size} Updates",
                showBackButton = true,
                onBackClick = { viewModel.navigateBack() },
                viewModel = viewModel
            )
        },
        bottomBar = {
            GeometricBottomNavigation(viewModel = viewModel, currentScreen = Screen.NEWS)
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color.White)
        ) {
            // Slim borderless live-sync strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (isOnline) Slate50 else Color(0xFFFFFBEB))
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isOnline) Emerald600 else Color(0xFFD97706))
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isOnline) {
                            if (isSyncing) "Syncing updates..." else "Live updates"
                        } else {
                            "Offline • Saved updates"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.5.sp,
                            color = if (isOnline) Slate600 else Color(0xFF92400E)
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isOnline) {
                    IconButton(
                        onClick = { viewModel.syncWithFirebase() },
                        enabled = !isSyncing,
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("sync_news_button")
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = Emerald600
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = "Sync notifications",
                                tint = Emerald600,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = Slate100, thickness = 1.dp)

            if (newsList.isEmpty()) {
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
                                .size(60.dp)
                                .clip(CircleShape)
                                .background(Slate100),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Campaign,
                                contentDescription = null,
                                tint = Slate500,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "No Notifications Yet",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = Slate800
                            )
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Important announcements and updates will appear here.",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = Slate500,
                                fontSize = 12.sp
                            )
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    itemsIndexed(newsList, key = { _, item -> item.id }) { index, item ->
                        val isPinned = pinnedIds.contains(item.id)
                        val notifType = item.notificationType.ifBlank { item.category }
                        val (categoryColor, categoryBg, categoryIcon) = when (notifType) {
                            "System Notify" -> Triple(Color(0xFF7C3AED), Color(0xFFF3E8FF), Icons.Default.Dns)
                            "Alerts" -> Triple(Color(0xFFDC2626), Color(0xFFFEE2E2), Icons.Default.WarningAmber)
                            "Others" -> Triple(Color(0xFF2563EB), Color(0xFFDBEAFE), Icons.Default.Campaign)
                            else -> Triple(Emerald700, Emerald100, Icons.Default.School)
                        }

                        var isExpanded by remember(item.id) { mutableStateOf(false) }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isPinned) Color(0xFFFFFBEB) else Color.White)
                                .clickable { isExpanded = !isExpanded }
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .animateContentSize(animationSpec = tween(180))
                                .testTag("news_card_${item.id}"),
                            verticalAlignment = Alignment.Top
                        ) {
                            // Compact tinted circular category icon
                            Box(
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(categoryBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = categoryIcon,
                                    contentDescription = notifType,
                                    tint = categoryColor,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            // Title, single-line metadata, compact expandable description
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = "$notifType • ${item.date}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = categoryColor,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 11.sp
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isPinned) {
                                        Icon(
                                            imageVector = Icons.Filled.PushPin,
                                            contentDescription = "Pinned",
                                            tint = Color(0xFFD97706),
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(2.dp))

                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.5.sp,
                                        color = Slate900,
                                        lineHeight = 19.sp
                                    ),
                                    maxLines = if (isExpanded) Int.MAX_VALUE else 2,
                                    overflow = TextOverflow.Ellipsis
                                )

                                if (item.description.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = item.description,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = Slate600,
                                            lineHeight = 18.sp,
                                            fontSize = 12.5.sp
                                        ),
                                        maxLines = if (isExpanded) Int.MAX_VALUE else 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(4.dp))

                            // Compact icon-only Pin & Share actions (no bulky boxes)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(0.dp)
                            ) {
                                IconButton(
                                    onClick = { viewModel.togglePinNews(item.id) },
                                    modifier = Modifier
                                        .size(36.dp)
                                        .testTag("pin_news_button_${item.id}")
                                ) {
                                    Icon(
                                        imageVector = if (isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                                        contentDescription = if (isPinned) "Unpin" else "Pin",
                                        tint = if (isPinned) Color(0xFFD97706) else Slate400,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_SUBJECT, item.title)
                                            val shareBody = buildString {
                                                append("📢 ")
                                                append(item.title)
                                                append("\n\n")
                                                if (item.description.isNotBlank()) {
                                                    append(item.description)
                                                    append("\n\n")
                                                }
                                                append("🏷️ Type: $notifType\n")
                                                append("📅 Date: ${item.date}\n")
                                                append("— Shared via ON Study App")
                                            }
                                            putExtra(Intent.EXTRA_TEXT, shareBody)
                                        }
                                        val chooser = Intent.createChooser(shareIntent, "Share Notification via")
                                        context.startActivity(chooser)
                                    },
                                    modifier = Modifier
                                        .size(36.dp)
                                        .testTag("share_news_button_${item.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Share,
                                        contentDescription = "Share notification",
                                        tint = Slate500,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        if (index < newsList.lastIndex) {
                            HorizontalDivider(
                                color = Slate100,
                                thickness = 1.dp,
                                modifier = Modifier.padding(start = 66.dp, end = 16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
