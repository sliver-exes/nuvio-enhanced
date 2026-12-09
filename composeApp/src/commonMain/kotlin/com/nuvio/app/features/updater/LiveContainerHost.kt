package com.nuvio.app.features.updater

enum class LiveContainerMode { None, Classic, Multitask }

/**
 * How this process is hosted by LiveContainer. In classic mode the guest runs inside the
 * LiveContainer process itself, so a livecontainer://install link is swallowed by the guest hook.
 */
expect fun liveContainerMode(): LiveContainerMode
