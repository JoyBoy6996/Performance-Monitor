package com.framescope.monitor.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import com.framescope.monitor.ui.theme.FrameScopePalette
import com.framescope.monitor.ui.theme.Space

/** Screen title and actions on an opaque, readable Material surface. */
@Composable
fun FrostedHeading(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    cornerRadius: Dp = FrameScopePalette.radiusPage,
    navigationIcon: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {}
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(
            bottomStart = cornerRadius, bottomEnd = cornerRadius
        )
    ) {
        Column(Modifier.statusBarsPadding().padding(horizontal = Space.gutter, vertical = Space.sm)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = Space.touch),
                verticalAlignment = Alignment.CenterVertically
            ) {
                navigationIcon()
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                actions()
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    modifier = Modifier.padding(top = Space.xxs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
