@file:OptIn(ExperimentalMaterial3Api::class)

package com.panl.hook.pixel.plugin.tuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.panl.hook.pixel.plugin.tuner.R

@Composable
internal fun LanguagePage(onBack: () -> Unit) {
    val selectedOption = LocalAppLanguageOption.current
    val setLanguage = LocalSetAppLanguage.current
    val scheme = MaterialTheme.colorScheme
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val systemDefaultLabel = tr("系统默认设置")

    val normalizedQuery = query.trim().lowercase()
    fun matches(option: AppLanguageOption): Boolean {
        if (normalizedQuery.isEmpty()) return true
        val label = if (option.tag == AppLanguages.SYSTEM_TAG) {
            systemDefaultLabel
        } else {
            option.nativeName
        }
        return label.lowercase().contains(normalizedQuery) ||
            option.tag.lowercase().contains(normalizedQuery)
    }

    val suggested = AppLanguages.suggested.filter(::matches)
    val allLanguages = AppLanguages.all.filter(::matches)

    Scaffold(
        containerColor = scheme.surface,
        contentColor = scheme.onSurface,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(
                    onClick = onBack,
                    modifier = Modifier.size(40.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = scheme.surfaceContainerHigh,
                        contentColor = scheme.onSurface,
                    ),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = tr("返回"),
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = tr("应用语言"),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        searchActive = !searchActive
                        if (!searchActive) query = ""
                    },
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_search),
                        contentDescription = if (searchActive) tr("清除搜索") else tr("搜索语言"),
                        tint = scheme.onSurface,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        },
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    top = innerPadding.calculateTopPadding(),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                ),
        ) {
            if (searchActive) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    placeholder = { Text(tr("搜索语言")) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                )
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(
                    top = 4.dp,
                    bottom = 32.dp + innerPadding.calculateBottomPadding(),
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (suggested.isNotEmpty()) {
                    item(key = "suggested_header") {
                        LanguageSectionHeader(title = tr("建议的语言"))
                    }
                    items(
                        count = suggested.size,
                        key = { index -> "suggested_${suggested[index].tag}" },
                    ) { index ->
                        val option = suggested[index]
                        LanguageOptionCard(
                            label = if (option.tag == AppLanguages.SYSTEM_TAG) {
                                systemDefaultLabel
                            } else {
                                option.nativeName
                            },
                            selected = option.tag == selectedOption.tag,
                            onClick = { setLanguage(option) },
                        )
                    }
                }
                if (allLanguages.isNotEmpty()) {
                    item(key = "all_header") {
                        LanguageSectionHeader(
                            title = tr("所有语言"),
                            topPadding = 18.dp,
                        )
                    }
                    items(
                        count = allLanguages.size,
                        key = { index -> "all_${allLanguages[index].tag}" },
                    ) { index ->
                        val option = allLanguages[index]
                        LanguageOptionCard(
                            label = option.nativeName,
                            selected = option.tag == selectedOption.tag,
                            onClick = { setLanguage(option) },
                        )
                    }
                }
                if (suggested.isEmpty() && allLanguages.isEmpty()) {
                    item(key = "language_empty") {
                        Text(
                            text = tr("未找到语言"),
                            style = MaterialTheme.typography.titleMedium,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 32.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageSectionHeader(
    title: String,
    topPadding: Dp = 14.dp,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = topPadding, bottom = 8.dp),
    )
}

@Composable
private fun LanguageOptionCard(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainerLow,
        contentColor = scheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                )
                .padding(horizontal = 20.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
