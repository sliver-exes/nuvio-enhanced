package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable

/** True when the platform asks apps to keep motion to a minimum. */
@Composable
expect fun rememberReduceMotion(): Boolean
