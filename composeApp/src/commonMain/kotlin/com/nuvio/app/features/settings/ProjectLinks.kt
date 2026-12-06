package com.nuvio.app.features.settings

import com.nuvio.app.features.updater.GITHUB_OWNER
import com.nuvio.app.features.updater.GITHUB_REPO

internal object ProjectLinks {
    val repository = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO"
    val newIssue = "$repository/issues/new/choose"
}
