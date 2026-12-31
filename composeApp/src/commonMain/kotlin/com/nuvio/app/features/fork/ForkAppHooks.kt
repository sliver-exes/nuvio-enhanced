package com.nuvio.app.fork

/**
 * Area O6 (app shell, navigation, deep links, build). Upstream files call these one-liners, each marked
 * `// fork:app:<name>`; the map is docs/FORK-PATCHES-app.md.
 */
object ForkAppHooks {
    /**
     * Stops the Home hero trailer when Home is no longer the visible tab. The controller lives in the Home hero
     * (area O2); it sets this when the hero is reapplied. A no-op until then.
     */
    var stopHeroTrailer: () -> Unit = {}
}
