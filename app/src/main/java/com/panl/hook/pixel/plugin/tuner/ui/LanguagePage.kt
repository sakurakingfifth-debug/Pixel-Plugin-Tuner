@file:OptIn(ExperimentalMaterial3Api::class)

package com.panl.hook.pixel.plugin.tuner.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LanguagePage(onBack: () -> Unit) {
    val selectedOption = LocalAppLanguageOption.current
    val setLanguage = LocalSetAppLanguage.current
    val scheme = MaterialTheme.colorScheme
    Scaffold(
        containerColor = scheme.surface,
        contentColor = scheme.onSurface,
        topBar = {
            PageHeader(
                title = "语言",
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    top = innerPadding.calculateTopPadding(),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                ),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = 8.dp,
                    bottom = 32.dp + innerPadding.calculateBottomPadding(),
                ),
            ) {
                item(key = "language_hint") {
                    Text(
                        text = tr("选择应用显示语言"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 10.dp),
                    )
                }
                items(AppLanguageOption.entries.size) { index ->
                    val option = AppLanguageOption.entries[index]
                    val title = when (option) {
                        AppLanguageOption.FollowSystem -> tr("跟随语言")
                        AppLanguageOption.SimplifiedChinese -> "简体中文"
                        AppLanguageOption.English -> "English"
                    }
                    val subtitle = if (option == AppLanguageOption.FollowSystem) {
                        tr("跟随语言（使用系统当前语言）")
                    } else {
                        null
                    }
                    LanguageOptionRow(
                        title = title,
                        subtitle = subtitle,
                        selected = option == selectedOption,
                        onClick = { setLanguage(option) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageOptionRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                ),
                fontWeight = FontWeight.SemiBold,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        RadioButton(
            selected = selected,
            onClick = null,
        )
    }
}
