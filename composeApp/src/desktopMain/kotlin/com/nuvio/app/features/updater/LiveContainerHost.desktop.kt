package com.nuvio.app.features.updater

actual fun liveContainerMode(): LiveContainerMode = LiveContainerMode.None

actual fun openUrlAndQuit(url: String) = Unit
