@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.nuvio.app.features.rclone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController

@Composable
internal actual fun rememberShareText(): (String) -> Unit = remember {
    { text ->
        var presenter: UIViewController? = UIApplication.sharedApplication.keyWindow?.rootViewController
        while (presenter?.presentedViewController != null) presenter = presenter.presentedViewController
        if (presenter != null) {
            val sheet = UIActivityViewController(activityItems = listOf(text), applicationActivities = null)
            sheet.popoverPresentationController?.let { popover ->
                popover.sourceView = presenter.view
                popover.sourceRect = presenter.view.bounds.useContents {
                    CGRectMake(size.width / 2.0, size.height / 2.0, 1.0, 1.0)
                }
                popover.permittedArrowDirections = 0uL
            }
            presenter.presentViewController(sheet, animated = true, completion = null)
        }
    }
}
