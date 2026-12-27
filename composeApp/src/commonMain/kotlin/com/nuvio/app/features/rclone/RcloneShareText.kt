package com.nuvio.app.features.rclone

import androidx.compose.runtime.Composable

/** Opens the system share sheet with [text]. The returned function does nothing when no sheet can be shown. */
@Composable
internal expect fun rememberShareText(): (String) -> Unit
