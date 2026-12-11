package com.nuvio.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import com.nuvio.app.core.ui.LocalFold
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.LocalVerticalBarWidth
import com.nuvio.app.features.autosync.AutoSyncPreferencesIos
import com.nuvio.app.features.profiles.ProfileBiometricAuth
import platform.UIKit.UIColor
import platform.UIKit.UIViewController

private val nuvioBackgroundColor = UIColor(red = 0.051, green = 0.051, blue = 0.051, alpha = 1.0)

@Suppress("unused")
@OptIn(ExperimentalComposeUiApi::class)
fun MainViewController(
    verticalBar: VerticalBar = VerticalBar(),
    hinge: Hinge = Hinge(),
): UIViewController {
    AutoSyncPreferencesIos.initialize()
    return ComposeUIViewController(
        configure = { onFocusBehavior = OnFocusBehavior.DoNothing },
        content = {
            CompositionLocalProvider(
                LocalVerticalBarPadding provides verticalBar.padding,
                LocalVerticalBarWidth provides verticalBar.width,
                LocalFold provides hinge.fold,
            ) {
                App()
            }
        },
    ).apply {
        ProfileBiometricAuth.initialize(this)
        view.backgroundColor = nuvioBackgroundColor
    }
}
