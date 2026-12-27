package com.nuvio.app.features.rclone

/** What the small status line under a switched-on remote says. */
internal sealed interface RemoteLine {
    data class Running(val files: Long) : RemoteLine
    data class Queued(val position: Int) : RemoteLine
    data object WaitingForWifi : RemoteLine
    data object NotIndexed : RemoteLine

    /** The remote is switched off: nothing is indexed or rechecked for it, whatever its old index holds. */
    data object Off : RemoteLine
    data class Indexed(val lastCompleteMs: Long, val files: Long) : RemoteLine
    data class Partial(val files: Long, val leftFolders: Long = 0) : RemoteLine

    /** True while the remote runs or waits, so its row shows a progress mark. */
    val busy: Boolean get() = this is Running || this is Queued || this is WaitingForWifi
}

internal object RcloneSheetLogic {
    fun remoteLine(remote: String, index: RcloneIndexState, active: Boolean = true): RemoteLine {
        if (index.running == remote) return RemoteLine.Running(index.runningFiles)
        val at = index.queued.indexOf(remote)
        if (at >= 0) {
            return if (index.waitingForWifi && at == 0 && index.running == null) RemoteLine.WaitingForWifi else RemoteLine.Queued(at + 1)
        }
        if (!active) return RemoteLine.Off
        val status = index.status[remote]
        return when {
            status == null || status.state == IndexRunState.None -> RemoteLine.NotIndexed
            status.lastCompleteMs > 0 -> RemoteLine.Indexed(status.lastCompleteMs, status.files)
            else -> RemoteLine.Partial(status.files, status.leftFolders)
        }
    }

    /** The icon button of a row: Stop while the remote runs or waits for its turn, else Index now. */
    fun showsStop(line: RemoteLine): Boolean = line is RemoteLine.Running

    /** The bottom button: Stop while anything runs or waits, else Index active remotes. */
    fun showsStopAll(index: RcloneIndexState): Boolean = index.busy

    fun activeCount(remotes: List<RcloneRemote>, selected: Set<String>): Int = remotes.count { it.supported && it.name in selected }
}
