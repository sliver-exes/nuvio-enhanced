package com.nuvio.app.features.updater

enum class LiveContainerMode { None, Classic, Multitask }

/**
 * How this process is hosted by LiveContainer. In classic mode the guest runs inside the
 * LiveContainer process itself, so a livecontainer://install link is swallowed by the guest hook.
 */
expect fun liveContainerMode(): LiveContainerMode

/**
 * Opens [url] in the system browser and, once the system accepted it, ends this process so a
 * classic-mode LiveContainer can cold-start into its UI. No-op where there is no such host.
 */
expect fun openUrlAndQuit(url: String)
