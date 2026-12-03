package com.music.spotui.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.danyfy.engine.R
import com.music.spotui.data.AppLanguage
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone

/** Walks [ContextWrapper] links to locate the hosting [Activity], or null in non-activity contexts. */
fun Context.findActivity(): Activity? =
    generateSequence(this) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>()
        .firstOrNull()

/** Applies [tag] and recreates a hosting [AppCompatActivity] so resource strings update immediately. */
fun selectAppLanguage(context: Context, current: String, tag: String) {
    if (tag == current) return
    AppLanguage.apply(context, tag)
    (context.findActivity() as? AppCompatActivity)?.recreate()
}

/** Human-readable label for a language tag, showing [autoLabel] for [AppLanguage.SYSTEM]. */
fun appLanguageLabel(tag: String, autoLabel: String): String =
    if (tag == AppLanguage.SYSTEM) autoLabel else AppLanguage.nativeName(tag)

/** Compact glass pill shown on onboarding screens so users can switch the app language right away. */
@Composable
fun AppLanguagePickerPill(
    modifier: Modifier = Modifier,
    onSelected: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(AppLanguage.current(ctx)) }
    var picking by remember { mutableStateOf(false) }
    val autoLabel = stringResource(R.string.language_auto)
    val label = appLanguageLabel(current, autoLabel)

    Surface(
        shape = RoundedCornerShape(50),
        color = Color.White.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
        modifier = modifier
            .zIndex(2f)
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(50))
            .testTag("welcome_language_button")
            .clickable { picking = true },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Language,
                contentDescription = stringResource(R.string.settings_item_app_language_title),
                tint = AppText,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                color = AppText,
                fontFamily = AppSans,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                maxLines = 1,
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = AppMuted,
                modifier = Modifier.size(16.dp),
            )
        }
    }

    if (picking) {
        AppLanguageSheet(
            current = current,
            onSelect = { tag ->
                picking = false
                selectAppLanguage(ctx, current, tag)
                current = tag
                onSelected(tag)
            },
            onDismiss = { picking = false },
        )
    }
}

/** Modal bottom sheet listing every supported app language with [AppLanguage.ENGLISH] first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppLanguageSheet(
    current: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val autoLabel = stringResource(R.string.language_auto)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = tone(0xFF282828),
    ) {
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            item {
                Text(
                    text = stringResource(R.string.settings_item_app_language_title),
                    color = AppText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                Text(
                    text = stringResource(R.string.language_partial_note),
                    color = AppMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                )
            }
            items(AppLanguage.AVAILABLE.size) { index ->
                val tag = AppLanguage.AVAILABLE[index]
                val selected = tag == current
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("lang_option_${tag.ifEmpty { "auto" }}")
                        .clickable { onSelect(tag) }
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = appLanguageLabel(tag, autoLabel),
                            color = if (selected) AppAccent else AppText,
                            fontSize = 16.sp,
                        )
                        if (tag == AppLanguage.SYSTEM) {
                            Text(
                                text = stringResource(R.string.language_auto_detail),
                                color = AppMuted,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = AppAccent,
                        )
                    }
                }
            }
        }
    }
}
