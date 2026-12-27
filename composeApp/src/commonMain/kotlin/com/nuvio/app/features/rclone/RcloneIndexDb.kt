package com.nuvio.app.features.rclone

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.nuvio.app.features.library.LibraryClock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * The index in SQLite (androidx.sqlite, bundled driver: the same engine on Android and iPhone, with FTS5, and not
 * the system library whose build options differ per OS version). One writer connection and one reader connection
 * in WAL mode, so a search never waits for a batch to commit. Every batch is one transaction.
 *
 * If this SQLite build has no FTS5, search falls back to LIKE; the rest is unaffected.
 */
internal class RcloneIndexDb(
    private val path: String,
    private val now: () -> Long = { LibraryClock.nowEpochMs() },
) : RcloneIndexStore {
    private val writeLock = SynchronizedObject()
    private val readLock = SynchronizedObject()
    private var writer: SQLiteConnection? = null
    private var reader: SQLiteConnection? = null
    private var fts = false

    private fun write(): SQLiteConnection = writer ?: openWriter().also { writer = it }

    private fun read(): SQLiteConnection = reader ?: openReader().also { reader = it }

    private fun openWriter(): SQLiteConnection {
        val db = BundledSQLiteDriver().open(path)
        try {
            db.execSQL("PRAGMA busy_timeout = 5000")
            db.execSQL("PRAGMA journal_mode = WAL")
            db.execSQL("PRAGMA synchronous = NORMAL")
            val migrated = migrateIfNeeded(db)
            val version = db.query("PRAGMA user_version") { it.getLong(0) }.firstOrNull() ?: 0L
            addSortColumns(db)
            addMirrorColumns(db)
            for (sql in SCHEMA) db.execSQL(sql)
            var sortDone = version >= SORT_VERSION
            if (version < SORT_VERSION) {
                // Once per database: fill the keys first, then build the index (cheaper than updating indexed rows).
                // The version is set only after the backfill finished, so an interrupted one starts over next open.
                val filled = try {
                    backfillSortKeys(db)
                    true
                } catch (e: Exception) {
                    false // Rows without a key only sort first; the next open tries again.
                }
                db.execSQL(SORT_INDEX)
                if (filled) db.execSQL("PRAGMA user_version = $SORT_VERSION")
                sortDone = filled
            } else {
                db.execSQL(SORT_INDEX)
            }
            if (sortDone && version < MIRROR_VERSION) migrateToMirror(db)
            fts = try {
                db.execSQL(FTS_TABLE)
                for (sql in FTS_TRIGGERS) db.execSQL(sql)
                if (migrated) db.execSQL("INSERT INTO files_fts(files_fts) VALUES ('rebuild')")
                true
            } catch (e: Exception) {
                false
            }
            resetRootPathRows(db)
            if (migrated) {
                // Gives the pages the old rows used back to the file; a failure only leaves the file larger.
                try {
                    db.execSQL("VACUUM")
                } catch (e: Exception) {
                }
            }
        } catch (e: Exception) {
            db.close()
            throw e
        }
        return db
    }

    /**
     * Moves a version-1 database (every file row carried its full path) to the folders layout in one transaction:
     * file ids are kept, so the matched ids in file_ids stay valid. Returns true when it migrated.
     */
    private fun migrateIfNeeded(db: SQLiteConnection): Boolean {
        val old = db.query("PRAGMA table_info(files)") { it.getText(1) }.contains("path")
        if (!old) return false
        transaction(db) {
            for (sql in MIGRATION) db.execSQL(sql)
        }
        return true
    }

    /**
     * Version 4 to 5: every index made before the fix of the list paths (operations/list answers from the fs root, see
     * [RcloneIndexListing.relativeTo]) holds doubled paths and folders marked listed that never were. All rows, run
     * records and folder states go, so each switched-on remote is "not indexed" at the next start and goes through the
     * queue again; settings live elsewhere and stay. The version is set last: an interrupted reset starts over.
     */
    private fun resetRootPathRows(db: SQLiteConnection) {
        val version = db.query("PRAGMA user_version") { it.getLong(0) }.firstOrNull() ?: 0L
        if (!needsRootPathReset(version)) return
        try {
            transaction(db) {
                for (sql in ROOT_PATH_RESET) db.execSQL(sql)
            }
            db.execSQL("PRAGMA user_version = $ROOT_PATH_VERSION")
        } catch (e: Exception) {
            // Stays at the old version; the next open tries again.
        }
    }

    /** Version 2 to 3: the natural sort keys of folder paths and file names. A database made before has no such columns. */
    private fun addSortColumns(db: SQLiteConnection) {
        for ((table, column) in listOf("files" to "skey", "folders" to "kpath")) {
            val columns = db.query("PRAGMA table_info($table)") { it.getText(1) }
            if (columns.isNotEmpty() && column !in columns) {
                db.execSQL("ALTER TABLE $table ADD COLUMN $column TEXT NOT NULL DEFAULT ''")
            }
        }
    }

    /** Version 3 to 4: per-folder state and the last finish time of a run. Old databases lack the columns. */
    private fun addMirrorColumns(db: SQLiteConnection) {
        val folders = db.query("PRAGMA table_info(folders)") { it.getText(1) }
        if (folders.isNotEmpty()) {
            for (column in listOf("state", "reason", "attempts", "listed")) {
                if (column !in folders) db.execSQL("ALTER TABLE folders ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
            }
        }
        val runs = db.query("PRAGMA table_info(runs)") { it.getText(1) }
        if (runs.isNotEmpty() && "finished" !in runs) db.execSQL("ALTER TABLE runs ADD COLUMN finished INTEGER NOT NULL DEFAULT 0")
    }

    /**
     * Once per database: every folder the old index knows becomes "pending" (its rows hold videos and subtitles only, so
     * it must be listed again to be a mirror), checked "never" so the next recheck lists everything, and each remote's
     * last complete run is forgotten so that recheck is due at the next start. The browse view lists such folders live
     * meanwhile. The file triggers are dropped here and made again, now leaving out files that are not videos or subtitles.
     * The version is set last: an interrupted migration starts over.
     */
    private fun migrateToMirror(db: SQLiteConnection) {
        try {
            transaction(db) {
                db.execSQL("DROP TRIGGER IF EXISTS files_ai")
                db.execSQL("DROP TRIGGER IF EXISTS files_ad")
                db.execSQL("UPDATE folders SET state = $PENDING, checked = 0, listed = 0")
                db.execSQL("UPDATE runs SET last_complete = 0")
            }
            db.execSQL("PRAGMA user_version = $MIRROR_VERSION")
        } catch (e: Exception) {
            // Stays at the old version; the next open tries again.
        }
    }

    /** Gives every row without a sort key its key (rows of a version-2 database, or of the version-1 move). Idempotent. */
    private fun backfillSortKeys(db: SQLiteConnection) {
        RcloneSortKey.backfill(sortTable(db, "SELECT id, name FROM files WHERE skey = '' AND id > ? ORDER BY id LIMIT ?", "UPDATE files SET skey = ? WHERE id = ?"))
        RcloneSortKey.backfill(sortTable(db, "SELECT id, path FROM folders WHERE kpath = '' AND path <> '' AND id > ? ORDER BY id LIMIT ?", "UPDATE folders SET kpath = ? WHERE id = ?"))
    }

    private fun sortTable(db: SQLiteConnection, select: String, update: String) = object : SortKeyTable {
        override fun missing(afterId: Long, limit: Int): List<Pair<Long, String>> =
            db.query(select, { it.bindLong(1, afterId); it.bindLong(2, limit.toLong()) }) { it.getLong(0) to it.getText(1) }

        override fun assign(keys: List<Pair<Long, String>>) {
            transaction(db) {
                for ((id, key) in keys) db.execute(update) { it.bindText(1, key); it.bindLong(2, id) }
            }
        }
    }

    private fun openReader(): SQLiteConnection {
        write() // the schema exists before anyone reads
        val db = BundledSQLiteDriver().open(path)
        db.execSQL("PRAGMA busy_timeout = 5000")
        return db
    }

    private inline fun <T> transaction(db: SQLiteConnection, block: () -> T): T {
        db.execSQL("BEGIN IMMEDIATE")
        try {
            val result = block()
            db.execSQL("COMMIT")
            return result
        } catch (e: Throwable) {
            try {
                db.execSQL("ROLLBACK")
            } catch (ignored: Exception) {
            }
            throw e
        }
    }

    private inline fun <T> SQLiteConnection.query(sql: String, bind: (SQLiteStatement) -> Unit = {}, row: (SQLiteStatement) -> T): List<T> {
        val statement = prepare(sql)
        try {
            bind(statement)
            val out = ArrayList<T>()
            while (statement.step()) out += row(statement)
            return out
        } finally {
            statement.close()
        }
    }

    private fun SQLiteConnection.execute(sql: String, bind: (SQLiteStatement) -> Unit = {}) {
        val statement = prepare(sql)
        try {
            bind(statement)
            statement.step()
        } finally {
            statement.close()
        }
    }

    override fun status(remote: String): IndexStatus = synchronized(writeLock) {
        val rows = write().query(
            "SELECT run, state, last_complete, files, pending, finished, " +
                "(SELECT COUNT(*) FROM folders d WHERE d.remote = runs.remote AND d.state <> $LISTED) FROM runs WHERE remote = ?",
            { it.bindText(1, remote) },
        ) {
            IndexStatus(
                if (it.getLong(1) == RUNNING) IndexRunState.Running else IndexRunState.Idle,
                it.getLong(0), it.getLong(2), it.getLong(3), it.getLong(4), leftFolders = it.getLong(6), lastFinishMs = it.getLong(5),
            )
        }
        rows.firstOrNull() ?: IndexStatus(IndexRunState.None, 0, 0, 0, 0)
    }

    override fun leftFolders(remote: String): Long = synchronized(writeLock) {
        write().query("SELECT COUNT(*) FROM folders WHERE remote = ? AND state <> $LISTED", { it.bindText(1, remote) }) { it.getLong(0) }.first()
    }

    override fun folderListed(remote: String, folder: String): Boolean = synchronized(readLock) {
        read().query(
            "SELECT 1 FROM folders WHERE remote = ? AND path = ? AND state = $LISTED AND listed > 0 " +
                "AND EXISTS (SELECT 1 FROM runs WHERE runs.remote = folders.remote)",
            { it.bindText(1, remote); it.bindText(2, folder) },
        ) { 1 }.isNotEmpty()
    }

    override fun folderFresh(remote: String, folder: String, nowMs: Long, maxAgeMs: Long): Boolean = synchronized(writeLock) {
        write().query(
            "SELECT 1 FROM folders WHERE remote = ? AND path = ? AND state = $LISTED AND listed >= ?",
            { it.bindText(1, remote); it.bindText(2, folder); it.bindLong(3, nowMs - maxAgeMs) },
        ) { 1 }.isNotEmpty()
    }

    override fun beginRun(remote: String, nowMs: Long): Long = synchronized(writeLock) {
        val db = write()
        transaction(db) {
            val previous = db.query("SELECT run, last_complete, files FROM runs WHERE remote = ?", { it.bindText(1, remote) }) {
                Triple(it.getLong(0), it.getLong(1), it.getLong(2))
            }.firstOrNull()
            val run = (previous?.first ?: 0L) + 1
            db.execute("DELETE FROM tasks WHERE remote = ?") { it.bindText(1, remote) }
            db.execute(
                "INSERT OR REPLACE INTO runs(remote, run, state, started, last_complete, files, pending) VALUES (?, ?, $RUNNING, ?, ?, ?, 1)",
            ) {
                it.bindText(1, remote)
                it.bindLong(2, run)
                it.bindLong(3, nowMs)
                it.bindLong(4, previous?.second ?: 0L)
                it.bindLong(5, previous?.third ?: 0L)
            }
            db.execute("INSERT INTO tasks(remote, run, path, recursive) VALUES (?, ?, '', 0)") {
                it.bindText(1, remote)
                it.bindLong(2, run)
            }
            run
        }
    }

    override fun nextTask(remote: String, run: Long): CrawlTask? = synchronized(writeLock) {
        write().query(
            "SELECT id, path, recursive FROM tasks WHERE remote = ? AND run = ? AND done = 0 ORDER BY id LIMIT 1",
            { it.bindText(1, remote); it.bindLong(2, run) },
        ) { task(it) }.firstOrNull()
    }

    override fun nextTasks(remote: String, run: Long, limit: Int): List<CrawlTask> = synchronized(writeLock) {
        write().query(
            "SELECT id, path, recursive FROM tasks WHERE remote = ? AND run = ? AND done = 0 ORDER BY id LIMIT ?",
            { it.bindText(1, remote); it.bindLong(2, run); it.bindLong(3, limit.toLong()) },
        ) { task(it) }
    }

    // The recursive column holds the task mode: 0 one level, 1 a slice, 2 the whole subtree.
    private fun task(row: SQLiteStatement) = CrawlTask(row.getLong(0), row.getText(1), row.getLong(2) == 1L, row.getLong(2) == 2L)

    override fun commit(
        remote: String,
        run: Long,
        task: CrawlTask,
        entries: List<IndexEntry>,
        folders: List<Pair<String, Boolean>>,
        listed: List<String>,
        subtree: Boolean,
    ): IndexCommit = synchronized(writeLock) {
        val db = write()
        transaction(db) {
            var added = 0
            var changed = 0
            var addedVideos = 0
            val nowMs = now()
            val ids = HashMap<String, Long>()
            val newest = HashMap<String, Long>()
            val dirty = HashSet<String>()
            val fresh = HashSet<String>()
            val findFolder = db.prepare("SELECT id, listed FROM folders WHERE remote = ? AND path = ?")
            val addFolder = db.prepare("INSERT INTO folders(remote, path, kpath, changed, checked, seen) VALUES (?, ?, ?, 0, ?, ?)")
            val markFolder = db.prepare("UPDATE folders SET checked = ?, seen = ? WHERE id = ?")
            val find = db.prepare("SELECT size, mod_time, kind, pv FROM files WHERE folder_id = ? AND name = ?")
            val touch = db.prepare("UPDATE files SET seen = ? WHERE folder_id = ? AND name = ?")
            val upsert = db.prepare(UPSERT)
            fun folderId(folder: String): Long = ids.getOrPut(folder) {
                findFolder.reset()
                findFolder.bindText(1, remote)
                findFolder.bindText(2, folder)
                val known = if (findFolder.step()) findFolder.getLong(0) else null
                // A row that was only queued (never listed) is as new as one made now.
                val neverListed = known != null && findFolder.getLong(1) == 0L
                findFolder.reset()
                if (known != null) {
                    if (neverListed) fresh += folder
                    markFolder.reset()
                    markFolder.bindLong(1, nowMs)
                    markFolder.bindLong(2, run)
                    markFolder.bindLong(3, known)
                    markFolder.step()
                    known
                } else {
                    addFolder.reset()
                    addFolder.bindText(1, remote)
                    addFolder.bindText(2, folder)
                    addFolder.bindText(3, RcloneSortKey.of(folder))
                    addFolder.bindLong(4, nowMs)
                    addFolder.bindLong(5, run)
                    addFolder.step()
                    fresh += folder
                    db.query("SELECT last_insert_rowid()") { it.getLong(0) }.first()
                }
            }
            val newVideos = ArrayList<Pair<Long, String>>()
            val noteAdded = db.prepare("INSERT OR REPLACE INTO added(remote, file_id, run) SELECT ?, id, ? FROM files WHERE folder_id = ? AND name = ?")
            try {
                // The listed folder gets its row even when it holds no videos, so a recheck knows it was looked at.
                folderId(task.path)
                // Folders the answer holds completely: listed OK, even without a single file.
                for (f in listed) folderId(f)
                for (entry in entries) {
                    val folder = RclonePaths.parent(entry.path)
                    val fid = folderId(folder)
                    find.reset()
                    find.bindLong(1, fid)
                    find.bindText(2, entry.name)
                    val existing = if (find.step()) {
                        IndexEntry(entry.path, entry.name, find.getLong(0), find.getLong(1), find.getLong(2).toInt(), parserVersion = find.getLong(3).toInt())
                    } else {
                        null
                    }
                    find.reset()
                    val change = RcloneIndexDiff.classify(existing, entry)
                    newest[folder] = maxOf(newest[folder] ?: 0L, entry.modTimeMs)
                    if (change == IndexChange.Unchanged) {
                        touch.reset()
                        touch.bindLong(1, run)
                        touch.bindLong(2, fid)
                        touch.bindText(3, entry.name)
                        touch.step()
                    } else {
                        dirty += folder
                        if (change == IndexChange.Added) {
                            added++
                            if (entry.kind == INDEX_KIND_VIDEO) {
                                addedVideos++
                                newVideos += fid to entry.name
                            }
                        } else {
                            changed++
                        }
                        upsert.reset()
                        upsert.bindLong(1, fid)
                        upsert.bindText(2, entry.name)
                        upsert.bindLong(3, entry.size)
                        upsert.bindLong(4, entry.modTimeMs)
                        upsert.bindLong(5, entry.kind.toLong())
                        bindOptionalText(upsert, 6, entry.title)
                        bindOptionalLong(upsert, 7, entry.year?.toLong())
                        bindOptionalLong(upsert, 8, entry.season?.toLong())
                        bindOptionalLong(upsert, 9, entry.episode?.toLong())
                        upsert.bindText(10, entry.badges)
                        bindOptionalText(upsert, 11, entry.group)
                        bindOptionalText(upsert, 12, entry.title?.let(RcloneNameParser::normalizeTitle))
                        upsert.bindLong(13, entry.parserVersion.toLong())
                        upsert.bindLong(14, run)
                        upsert.bindText(15, RcloneSortKey.of(entry.name))
                        upsert.step()
                    }
                }
                // The new videos are in files now; the "added" list keeps them by file id.
                for ((fid, name) in newVideos) {
                    noteAdded.reset()
                    noteAdded.bindText(1, remote)
                    noteAdded.bindLong(2, run)
                    noteAdded.bindLong(3, fid)
                    noteAdded.bindText(4, name)
                    noteAdded.step()
                }
            } finally {
                findFolder.close()
                addFolder.close()
                markFolder.close()
                find.close()
                touch.close()
                upsert.close()
                noteAdded.close()
            }
            // A folder seen for the first time is as old as its newest file; one that gained or changed a file
            // changed just now. That decides how often a recheck lists it (see RcloneFolderPolicy).
            for ((folder, id) in ids) {
                val changedAt = when {
                    folder in fresh -> newest[folder] ?: 0L
                    folder in dirty -> nowMs
                    else -> continue
                }
                db.execute("UPDATE folders SET changed = ? WHERE id = ?") { it.bindLong(1, changedAt); it.bindLong(2, id) }
            }
            db.execute("DELETE FROM warnings WHERE remote = ? AND path = ?") { it.bindText(1, remote); it.bindText(2, task.path) }
            // Listed OK: the task's folder, the folders the answer completed, and every folder that got a file from it.
            val done = db.prepare("UPDATE folders SET state = $LISTED, reason = 0, attempts = 0, listed = ? WHERE id = ?")
            try {
                for (id in ids.values) {
                    done.reset()
                    done.bindLong(1, nowMs)
                    done.bindLong(2, id)
                    done.step()
                }
            } finally {
                done.close()
            }
            if (folders.isNotEmpty()) {
                // A folder that is queued exists in the index from now on, waiting for its listing.
                val pending = db.prepare(
                    "INSERT INTO folders(remote, path, kpath, changed, checked, seen, state) VALUES (?, ?, ?, 0, 0, ?, $PENDING) " +
                        "ON CONFLICT(remote, path) DO UPDATE SET seen = excluded.seen",
                )
                try {
                    for ((folder, _) in folders) {
                        pending.reset()
                        pending.bindText(1, remote)
                        pending.bindText(2, folder)
                        pending.bindText(3, RcloneSortKey.of(folder))
                        pending.bindLong(4, run)
                        pending.step()
                    }
                } finally {
                    pending.close()
                }
                val queue = db.prepare("INSERT INTO tasks(remote, run, path, recursive) VALUES (?, ?, ?, ?)")
                try {
                    for ((folder, recursive) in folders) {
                        queue.reset()
                        queue.bindText(1, remote)
                        queue.bindLong(2, run)
                        queue.bindText(3, folder)
                        queue.bindLong(4, if (subtree) 2 else if (recursive) 1 else 0)
                        queue.step()
                    }
                } finally {
                    queue.close()
                }
            }
            db.execute("UPDATE tasks SET done = 1 WHERE id = ?") { it.bindLong(1, task.id) }
            db.execute("UPDATE runs SET files = files + ?, pending = pending + ? - 1 WHERE remote = ? AND run = ?") {
                it.bindLong(1, addedVideos.toLong())
                it.bindLong(2, folders.size.toLong())
                it.bindText(3, remote)
                it.bindLong(4, run)
            }
            IndexCommit(added, changed)
        }
    }

    override fun finish(remote: String, run: Long, nowMs: Long, complete: Boolean): Int = synchronized(writeLock) {
        val completeFlag = if (complete) 1 else 0
        val db = write()
        transaction(db) {
            val stale = "folder_id IN (SELECT id FROM folders WHERE remote = ?) AND seen < ?"
            val before = db.query("SELECT COUNT(*) FROM files WHERE $stale", { it.bindText(1, remote); it.bindLong(2, run) }) {
                it.getLong(0)
            }.first()
            db.execute("DELETE FROM file_ids WHERE file_id IN (SELECT id FROM files WHERE $stale)") {
                it.bindText(1, remote)
                it.bindLong(2, run)
            }
            // Files first: the search triggers read the folder path of the row they remove.
            db.execute("DELETE FROM files WHERE $stale") { it.bindText(1, remote); it.bindLong(2, run) }
            db.execute("DELETE FROM folders WHERE remote = ? AND seen < ?") { it.bindText(1, remote); it.bindLong(2, run) }
            db.execute("DELETE FROM tasks WHERE remote = ?") { it.bindText(1, remote) }
            trimAdded(db, remote, run)
            db.execute(
                "UPDATE runs SET state = $IDLE, last_complete = CASE WHEN $completeFlag THEN ? ELSE last_complete END, finished = ?, pending = 0, " +
                    "files = (SELECT COUNT(*) FROM files f JOIN folders d ON d.id = f.folder_id WHERE d.remote = ? AND f.kind = 0) " +
                    "WHERE remote = ? AND run = ?",
            ) {
                it.bindLong(1, nowMs)
                it.bindLong(2, nowMs)
                it.bindText(3, remote)
                it.bindText(4, remote)
                it.bindLong(5, run)
            }
            before.toInt()
        }
    }

    /**
     * Keeps the newest [ADDED_KEEP] files of this run, and drops the older runs' rows when this run added any
     * (a run that found nothing new leaves the previous list as it was). Rows of files that vanished go too.
     */
    private fun trimAdded(db: SQLiteConnection, remote: String, run: Long) {
        db.execute("DELETE FROM added WHERE remote = ? AND NOT EXISTS (SELECT 1 FROM files f WHERE f.id = added.file_id)") {
            it.bindText(1, remote)
        }
        db.execute(
            "DELETE FROM added WHERE remote = ? AND run = ? AND rowid NOT IN (" +
                "SELECT a.rowid FROM added a JOIN files f ON f.id = a.file_id " +
                "WHERE a.remote = ? AND a.run = ? ORDER BY f.mod_time DESC, f.id DESC LIMIT $ADDED_KEEP)",
        ) { it.bindText(1, remote); it.bindLong(2, run); it.bindText(3, remote); it.bindLong(4, run) }
        db.execute(
            "DELETE FROM added WHERE remote = ? AND run < ? AND EXISTS (SELECT 1 FROM added b WHERE b.remote = ? AND b.run = ?)",
        ) { it.bindText(1, remote); it.bindLong(2, run); it.bindText(3, remote); it.bindLong(4, run) }
    }

    override fun recentlyAdded(remotes: Collection<String>, limit: Int): List<IndexHit> {
        if (remotes.isEmpty()) return emptyList()
        return synchronized(readLock) {
            val marks = remotes.joinToString(",") { "?" }
            read().query(
                "SELECT $HIT_COLUMNS FROM added a JOIN files f ON f.id = a.file_id JOIN folders d ON d.id = f.folder_id " +
                    "WHERE a.remote IN ($marks) AND f.kind = 0 ORDER BY f.mod_time DESC, f.id DESC LIMIT ?",
                { st ->
                    remotes.forEachIndexed { i, r -> st.bindText(1 + i, r) }
                    st.bindLong(1 + remotes.size, limit.toLong())
                },
                ::readHit,
            )
        }
    }

    override fun search(query: String, remotes: Collection<String>, limit: Int): List<IndexHit> {
        val words = RcloneNameParser.normalizeTitle(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || remotes.isEmpty()) return emptyList()
        return synchronized(readLock) {
            val db = read()
            val marks = remotes.joinToString(",") { "?" }
            val sql: String
            val bind: (SQLiteStatement) -> Unit
            if (fts) {
                sql = "SELECT $HIT_COLUMNS " +
                    "FROM files_fts JOIN files f ON f.id = files_fts.rowid JOIN folders d ON d.id = f.folder_id " +
                    "WHERE files_fts MATCH ? AND f.kind = 0 AND d.remote IN ($marks) ORDER BY rank LIMIT ?"
                bind = { st ->
                    st.bindText(1, words.joinToString(" ") { "\"$it\"*" })
                    remotes.forEachIndexed { i, r -> st.bindText(2 + i, r) }
                    st.bindLong(2 + remotes.size, limit.toLong())
                }
            } else {
                val likes = words.joinToString(" AND ") { "lower(f.name || ' ' || d.path) LIKE ? ESCAPE '\\'" }
                sql = "SELECT $HIT_COLUMNS " +
                    "FROM files f JOIN folders d ON d.id = f.folder_id WHERE f.kind = 0 AND d.remote IN ($marks) AND $likes ORDER BY f.name LIMIT ?"
                bind = { st ->
                    remotes.forEachIndexed { i, r -> st.bindText(1 + i, r) }
                    words.forEachIndexed { i, w -> st.bindText(1 + remotes.size + i, "%" + w + "%") }
                    st.bindLong(1 + remotes.size + words.size, limit.toLong())
                }
            }
            db.query(sql, bind) {
                IndexHit(
                    remote = it.getText(0),
                    path = it.getText(1),
                    name = it.getText(2),
                    size = it.getLong(3),
                    title = optionalText(it, 4),
                    year = optionalLong(it, 5)?.toInt(),
                    season = optionalLong(it, 6)?.toInt(),
                    episode = optionalLong(it, 7)?.toInt(),
                    badges = it.getText(8),
                )
            }
        }
    }

    /**
     * [search] inside [folder] and below it: the folder's own files (`d.path = ?`) and its sub-folders (a binary range, see [RcloneFolderScope]),
     * so "Shows" never reaches "Shows2". The scope is in the same query, so the limit applies to rows inside it.
     */
    override fun searchUnder(query: String, remotes: Collection<String>, folder: String, limit: Int): List<IndexHit> {
        if (folder.isEmpty()) return search(query, remotes, limit)
        val words = RcloneNameParser.normalizeTitle(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || remotes.isEmpty()) return emptyList()
        // Not LIKE: SQLite's LIKE ignores ASCII case, so "Shows" would reach "shows/", and it needs % _ \ escaped. A binary
        // range on the folder column is exact on any name and keeps the boundary: "Shows" never holds "Shows2/".
        val scope = "(d.path = ? OR (d.path >= ? AND d.path < ?))"
        val (from, to) = RcloneFolderScope.below(folder)
        return synchronized(readLock) {
            val db = read()
            val marks = remotes.joinToString(",") { "?" }
            val sql: String
            val bind: (SQLiteStatement) -> Unit
            if (fts) {
                sql = "SELECT $HIT_COLUMNS " +
                    "FROM files_fts JOIN files f ON f.id = files_fts.rowid JOIN folders d ON d.id = f.folder_id " +
                    "WHERE files_fts MATCH ? AND f.kind = 0 AND d.remote IN ($marks) AND $scope ORDER BY rank LIMIT ?"
                bind = { st ->
                    st.bindText(1, words.joinToString(" ") { "\"$it\"*" })
                    remotes.forEachIndexed { i, r -> st.bindText(2 + i, r) }
                    st.bindText(2 + remotes.size, folder)
                    st.bindText(3 + remotes.size, from)
                    st.bindText(4 + remotes.size, to)
                    st.bindLong(5 + remotes.size, limit.toLong())
                }
            } else {
                val likes = words.joinToString(" AND ") { "lower(f.name || ' ' || d.path) LIKE ? ESCAPE '\\'" }
                sql = "SELECT $HIT_COLUMNS " +
                    "FROM files f JOIN folders d ON d.id = f.folder_id WHERE f.kind = 0 AND d.remote IN ($marks) AND $scope AND $likes ORDER BY f.name LIMIT ?"
                bind = { st ->
                    remotes.forEachIndexed { i, r -> st.bindText(1 + i, r) }
                    st.bindText(1 + remotes.size, folder)
                    st.bindText(2 + remotes.size, from)
                    st.bindText(3 + remotes.size, to)
                    words.forEachIndexed { i, w -> st.bindText(4 + remotes.size + i, "%" + w + "%") }
                    st.bindLong(4 + remotes.size + words.size, limit.toLong())
                }
            }
            db.query(sql, bind, ::readHit)
        }
    }

    private fun readHit(it: SQLiteStatement) = IndexHit(
        remote = it.getText(0),
        path = it.getText(1),
        name = it.getText(2),
        size = it.getLong(3),
        title = optionalText(it, 4),
        year = optionalLong(it, 5)?.toInt(),
        season = optionalLong(it, 6)?.toInt(),
        episode = optionalLong(it, 7)?.toInt(),
        badges = it.getText(8),
        matchId = optionalText(it, 9),
    )

    override fun candidates(titleKeys: Collection<String>, matchId: String?, remotes: Collection<String>, limit: Int): List<IndexHit> {
        if (remotes.isEmpty() || (titleKeys.isEmpty() && matchId == null)) return emptyList()
        return synchronized(readLock) {
            val db = read()
            val remoteMarks = remotes.joinToString(",") { "?" }
            val out = LinkedHashMap<String, IndexHit>()
            if (titleKeys.isNotEmpty()) {
                val keyMarks = titleKeys.joinToString(",") { "?" }
                // kind = 0 is in the WHERE so the partial title index applies.
                val sql = "SELECT $HIT_COLUMNS FROM files f JOIN folders d ON d.id = f.folder_id " +
                    "WHERE f.kind = 0 AND f.norm_title IN ($keyMarks) AND d.remote IN ($remoteMarks) LIMIT ?"
                db.query(sql, { st ->
                    var i = 1
                    titleKeys.forEach { st.bindText(i++, it) }
                    remotes.forEach { st.bindText(i++, it) }
                    st.bindLong(i, limit.toLong())
                }, ::readHit).forEach { out["${it.remote}\u0000${it.path}"] = it }
            }
            if (matchId != null) {
                val sql = "SELECT $HIT_COLUMNS FROM file_ids i JOIN files f ON f.id = i.file_id JOIN folders d ON d.id = f.folder_id " +
                    "WHERE i.id = ? AND f.kind = 0 AND d.remote IN ($remoteMarks) LIMIT ?"
                db.query(sql, { st ->
                    st.bindText(1, matchId)
                    remotes.forEachIndexed { i, r -> st.bindText(2 + i, r) }
                    st.bindLong(2 + remotes.size, limit.toLong())
                }, ::readHit).forEach { out["${it.remote}\u0000${it.path}"] = it }
            }
            out.values.toList()
        }
    }

    override fun recentVideos(remote: String, offset: Int, limit: Int): List<IndexHit> = synchronized(readLock) {
        read().query(
            "SELECT $HIT_COLUMNS FROM files f JOIN folders d ON d.id = f.folder_id " +
                "WHERE d.remote = ? AND f.kind = 0 ORDER BY f.mod_time DESC, f.id LIMIT ? OFFSET ?",
            { it.bindText(1, remote); it.bindLong(2, limit.toLong()); it.bindLong(3, offset.toLong()) },
            ::readHit,
        )
    }

    override fun children(remote: String, folder: String, limit: Int): IndexChildren = synchronized(readLock) {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val db = read()
        // The videos right in the folder: one row of folders, then its files by the (folder_id, name) key.
        val videos = db.query(
            "SELECT $HIT_COLUMNS FROM files f JOIN folders d ON d.id = f.folder_id " +
                "WHERE d.remote = ? AND d.path = ? AND f.kind = 0 LIMIT ?",
            { it.bindText(1, remote); it.bindText(2, folder); it.bindLong(3, limit.toLong()) },
            ::readHit,
        )
        // A range on the (remote, path) key of folders: only the folders below this one are touched. The part of the
        // path after the prefix, up to its first slash, is the child folder; only folders holding a video count.
        val folders = db.query(
            "SELECT DISTINCT CASE WHEN instr(r, '/') > 0 THEN substr(r, 1, instr(r, '/') - 1) ELSE r END FROM " +
                "(SELECT substr(d.path, length(?) + 1) AS r FROM folders d WHERE d.remote = ? AND d.path >= ? AND d.path < ? " +
                "AND EXISTS (SELECT 1 FROM files f WHERE f.folder_id = d.id AND f.kind = 0)) WHERE r <> '' LIMIT ?",
            { it.bindText(1, prefix); it.bindText(2, remote); it.bindText(3, prefix); it.bindText(4, prefix + PATH_RANGE_END); it.bindLong(5, limit.toLong()) },
        ) { it.getText(0) }
        IndexChildren(folders, videos)
    }

    override fun childVideos(remote: String, folder: String, offset: Int, limit: Int, archives: Boolean): List<IndexHit> = synchronized(readLock) {
        val kinds = if (archives) RcloneArchiveRows.browseKindSql() else "f.kind = 0"
        read().query(
            "SELECT $HIT_COLUMNS FROM files f JOIN folders d ON d.id = f.folder_id " +
                "WHERE d.remote = ? AND d.path = ? AND $kinds ORDER BY f.skey, f.name LIMIT ? OFFSET ?",
            { it.bindText(1, remote); it.bindText(2, folder); it.bindLong(3, limit.toLong()); it.bindLong(4, offset.toLong()) },
            ::readHit,
        )
    }

    override fun childFolders(remote: String, folder: String, offset: Int, limit: Int): List<String> = synchronized(readLock) {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        // Natural order, paged in SQL: each descendant row carries the key of its whole path (kpath), made segment by
        // segment, so the key of the child is the first segment of what follows the key of the prefix.
        read().query(
            "SELECT c FROM (SELECT CASE WHEN instr(r, '/') > 0 THEN substr(r, 1, instr(r, '/') - 1) ELSE r END AS c, " +
                "CASE WHEN instr(k, '/') > 0 THEN substr(k, 1, instr(k, '/') - 1) ELSE k END AS ck FROM " +
                "(SELECT substr(d.path, length(?) + 1) AS r, substr(d.kpath, length(?) + 1) AS k FROM folders d " +
                "WHERE d.remote = ? AND d.path >= ? AND d.path < ?) WHERE r <> '') " +
                "GROUP BY c ORDER BY MIN(ck), c LIMIT ? OFFSET ?",
            {
                it.bindText(1, prefix); it.bindText(2, RcloneSortKey.of(prefix)); it.bindText(3, remote)
                it.bindText(4, prefix); it.bindText(5, prefix + PATH_RANGE_END)
                it.bindLong(6, limit.toLong()); it.bindLong(7, offset.toLong())
            },
        ) { it.getText(0) }
    }

    override fun video(remote: String, path: String): IndexHit? = synchronized(readLock) {
        read().query(
            "SELECT $HIT_COLUMNS FROM files f JOIN folders d ON d.id = f.folder_id " +
                "WHERE d.remote = ? AND d.path = ? AND f.name = ? AND f.kind = 0",
            { it.bindText(1, remote); it.bindText(2, path.substringBeforeLast('/', "")); it.bindText(3, path.substringAfterLast('/')) },
            ::readHit,
        ).firstOrNull()
    }

    override fun subtitleNames(remote: String, folder: String, namePrefix: String): List<String> =
        synchronized(readLock) {
            // A range on the (folder_id, name) key: only the rows that start with the video's base name are touched.
            read().query(
                "SELECT f.name FROM files f JOIN folders d ON d.id = f.folder_id " +
                    "WHERE d.remote = ? AND d.path = ? AND f.name >= ? AND f.name < ? AND f.kind = 1",
                { it.bindText(1, remote); it.bindText(2, folder); it.bindText(3, namePrefix); it.bindText(4, namePrefix + PATH_RANGE_END) },
            ) { it.getText(0) }
        }

    override fun remotes(): List<String> = synchronized(writeLock) {
        write().query("SELECT remote FROM runs ORDER BY remote") { it.getText(0) }
    }

    override fun sizeBytes(): Long = synchronized(writeLock) {
        val db = write()
        val pages = db.query("PRAGMA page_count") { it.getLong(0) }.firstOrNull() ?: 0L
        val pageSize = db.query("PRAGMA page_size") { it.getLong(0) }.firstOrNull() ?: 0L
        pages * pageSize
    }

    override fun clear(remote: String): Unit = synchronized(writeLock) {
        val db = write()
        transaction(db) {
            val mine = "folder_id IN (SELECT id FROM folders WHERE remote = ?)"
            db.execute("DELETE FROM file_ids WHERE file_id IN (SELECT id FROM files WHERE $mine)") { it.bindText(1, remote) }
            db.execute("DELETE FROM files WHERE $mine") { it.bindText(1, remote) }
            db.execute("DELETE FROM folders WHERE remote = ?") { it.bindText(1, remote) }
            db.execute("DELETE FROM warnings WHERE remote = ?") { it.bindText(1, remote) }
            db.execute("DELETE FROM added WHERE remote = ?") { it.bindText(1, remote) }
            db.execute("DELETE FROM tasks WHERE remote = ?") { it.bindText(1, remote) }
            db.execute("DELETE FROM runs WHERE remote = ?") { it.bindText(1, remote) }
        }
    }

    override fun setMatch(remote: String, path: String, normTitle: String, year: Int?, matchId: String, replace: Boolean): Unit =
        synchronized(writeLock) {
            val db = write()
            val ids = RcloneMatchId.titlePageIds(matchId)
            transaction(db) {
                // The rows that take the id, read before any update so the "keeps its own id" guard sees the old state.
                val affected = LinkedHashSet<Long>()
                db.query(
                    "SELECT f.id FROM files f JOIN folders d ON d.id = f.folder_id WHERE d.remote = ? AND d.path = ? AND f.name = ?",
                    { it.bindText(1, remote); it.bindText(2, RclonePaths.parent(path)); it.bindText(3, RclonePaths.name(path)) },
                ) {
                    it.getLong(0)
                }.forEach { affected += it }
                val guard = if (replace) "" else " AND f.match_id IS NULL"
                if (normTitle.isNotEmpty()) {
                    db.query(
                        "SELECT f.id FROM files f JOIN folders d ON d.id = f.folder_id " +
                            "WHERE d.remote = ? AND f.kind = 0 AND f.norm_title = ? AND f.year IS ?$guard",
                        { it.bindText(1, remote); it.bindText(2, normTitle); bindOptionalLong(it, 3, year?.toLong()) },
                    ) { it.getLong(0) }.forEach { affected += it }
                }
                for (fileId in affected) {
                    db.execute("UPDATE files SET match_id = ? WHERE id = ?") { it.bindText(1, matchId); it.bindLong(2, fileId) }
                    db.execute("DELETE FROM file_ids WHERE file_id = ?") { it.bindLong(1, fileId) }
                    for (id in ids) {
                        db.execute("INSERT OR IGNORE INTO file_ids(file_id, id) VALUES (?, ?)") { it.bindLong(1, fileId); it.bindText(2, id) }
                    }
                }
            }
        }

    override fun subtreeDue(remote: String, path: String, nowMs: Long): Boolean = synchronized(writeLock) {
        val (where, binds) = subtree(path)
        // A skipped folder waits as RcloneFolderPolicy.retryAfterMs says (same numbers as here); any other by when it last changed.
        val due = "(? - checked >= CASE WHEN state = $SKIPPED THEN " +
            "(CASE WHEN reason = ${RcloneFolderState.REASON_TIMEOUT} THEN " +
            "MIN(${RcloneFolderPolicy.OLD_INTERVAL_MS}, ${RcloneFolderPolicy.RETRY_BASE_MS} << MAX(0, MIN(attempts - 1, ${RcloneFolderPolicy.RETRY_MAX_SHIFT}))) " +
            "ELSE ${RcloneFolderPolicy.OLD_INTERVAL_MS} END) " +
            "WHEN ? - changed < ${RcloneFolderPolicy.RECENT_WINDOW_MS} " +
            "THEN ${RcloneFolderPolicy.DAY_MS} ELSE ${RcloneFolderPolicy.OLD_INTERVAL_MS} END)"
        val row = write().query(
            "SELECT COUNT(*), COALESCE(SUM($due), 0) FROM folders WHERE remote = ? AND $where",
            {
                it.bindLong(1, nowMs)
                it.bindLong(2, nowMs)
                it.bindText(3, remote)
                binds.forEachIndexed { i, v -> it.bindText(4 + i, v) }
            },
        ) { it.getLong(0) to it.getLong(1) }.first()
        row.first == 0L || row.second > 0L
    }

    override fun skip(remote: String, run: Long, task: CrawlTask, path: String): Unit = synchronized(writeLock) {
        val db = write()
        val (where, binds) = subtree(path)
        transaction(db) {
            db.execute("UPDATE files SET seen = ? WHERE folder_id IN (SELECT id FROM folders WHERE remote = ? AND $where)") {
                it.bindLong(1, run)
                it.bindText(2, remote)
                binds.forEachIndexed { i, v -> it.bindText(3 + i, v) }
            }
            db.execute("UPDATE folders SET seen = ? WHERE remote = ? AND $where") {
                it.bindLong(1, run)
                it.bindText(2, remote)
                binds.forEachIndexed { i, v -> it.bindText(3 + i, v) }
            }
            db.execute("UPDATE tasks SET done = 1 WHERE id = ?") { it.bindLong(1, task.id) }
            db.execute("UPDATE runs SET pending = pending - 1 WHERE remote = ? AND run = ?") {
                it.bindText(1, remote)
                it.bindLong(2, run)
            }
        }
    }

    override fun recordWarning(remote: String, path: String, chars: Long, nowMs: Long): Unit = synchronized(writeLock) {
        val db = write()
        transaction(db) {
            db.execute("INSERT OR REPLACE INTO warnings(remote, path, chars, at) VALUES (?, ?, ?, ?)") {
                it.bindText(1, remote)
                it.bindText(2, path)
                it.bindLong(3, chars)
                it.bindLong(4, nowMs)
            }
            // A row for the folder, checked now. When it is tried again follows [RcloneFolderPolicy.retryAfterMs]:
            // a folder that failed for a reason that may pass backs off by attempt count, the rest is tried weekly.
            val run = db.query("SELECT run FROM runs WHERE remote = ?", { it.bindText(1, remote) }) { it.getLong(0) }.firstOrNull() ?: 0L
            db.execute(
                "INSERT INTO folders(remote, path, kpath, changed, checked, seen, state, reason, attempts) VALUES (?, ?, ?, 0, ?, ?, $SKIPPED, ?, 1) " +
                    "ON CONFLICT(remote, path) DO UPDATE SET checked = excluded.checked, seen = excluded.seen, " +
                    "state = $SKIPPED, reason = excluded.reason, attempts = attempts + 1",
            ) {
                it.bindText(1, remote)
                it.bindText(2, path)
                it.bindText(3, RcloneSortKey.of(path))
                it.bindLong(4, nowMs)
                it.bindLong(5, run)
                it.bindLong(6, RcloneFolderState.reason(chars).toLong())
            }
        }
    }

    override fun recordLive(remote: String, folder: String, entries: List<IndexEntry>, subfolders: List<String>, nowMs: Long): Unit =
        synchronized(writeLock) {
            val db = write()
            transaction(db) {
                // Rows made now belong to the run that is going (or the last one), so its finish does not delete them.
                val run = db.query("SELECT run FROM runs WHERE remote = ?", { it.bindText(1, remote) }) { it.getLong(0) }.firstOrNull() ?: 0L
                fun folderRow(path: String, state: Int): Long {
                    db.execute(
                        "INSERT INTO folders(remote, path, kpath, changed, checked, seen, state) VALUES (?, ?, ?, 0, ?, ?, ?) " +
                            "ON CONFLICT(remote, path) DO UPDATE SET seen = excluded.seen" +
                            (if (state == LISTED) ", checked = excluded.checked, state = $LISTED, reason = 0, attempts = 0, listed = ?" else ""),
                    ) {
                        it.bindText(1, remote)
                        it.bindText(2, path)
                        it.bindText(3, RcloneSortKey.of(path))
                        it.bindLong(4, if (state == LISTED) nowMs else 0L)
                        it.bindLong(5, run)
                        it.bindLong(6, state.toLong())
                        if (state == LISTED) it.bindLong(7, nowMs)
                    }
                    if (state == LISTED) db.execute("UPDATE folders SET listed = ? WHERE remote = ? AND path = ? AND listed = 0") { it.bindLong(1, nowMs); it.bindText(2, remote); it.bindText(3, path) }
                    return db.query("SELECT id FROM folders WHERE remote = ? AND path = ?", { it.bindText(1, remote); it.bindText(2, path) }) { it.getLong(0) }.first()
                }
                val id = folderRow(folder, LISTED)
                // The live listing is the truth for this folder: what it does not name is gone.
                db.execute("UPDATE files SET seen = -1 WHERE folder_id = ?") { it.bindLong(1, id) }
                for (entry in entries) {
                    db.execute(UPSERT_LIVE) {
                        it.bindLong(1, id)
                        it.bindText(2, entry.name)
                        it.bindLong(3, entry.size)
                        it.bindLong(4, entry.modTimeMs)
                        it.bindLong(5, entry.kind.toLong())
                        bindOptionalText(it, 6, entry.title)
                        bindOptionalLong(it, 7, entry.year?.toLong())
                        bindOptionalLong(it, 8, entry.season?.toLong())
                        bindOptionalLong(it, 9, entry.episode?.toLong())
                        it.bindText(10, entry.badges)
                        bindOptionalText(it, 11, entry.group)
                        bindOptionalText(it, 12, entry.title?.let(RcloneNameParser::normalizeTitle))
                        it.bindLong(13, entry.parserVersion.toLong())
                        it.bindLong(14, run)
                        it.bindText(15, RcloneSortKey.of(entry.name))
                    }
                }
                db.execute("DELETE FROM file_ids WHERE file_id IN (SELECT id FROM files WHERE folder_id = ? AND seen = -1)") { it.bindLong(1, id) }
                db.execute("DELETE FROM files WHERE folder_id = ? AND seen = -1") { it.bindLong(1, id) }
                for (sub in subfolders) folderRow(RclonePaths.join(folder, sub), PENDING)
                db.execute("DELETE FROM warnings WHERE remote = ? AND path = ?") { it.bindText(1, remote); it.bindText(2, folder) }
            }
        }

    override fun warnings(remote: String): List<IndexWarning> = synchronized(readLock) {
        read().query("SELECT path, chars, at FROM warnings WHERE remote = ? ORDER BY path", { it.bindText(1, remote) }) {
            IndexWarning(remote, it.getText(0), it.getLong(1), it.getLong(2))
        }
    }

    /** SQL for "the folder [path] and everything below it", with its bound values. */
    private fun subtree(path: String): Pair<String, List<String>> =
        if (path.isEmpty()) "1 = 1" to emptyList() else "(path = ? OR (path >= ? AND path < ?))" to listOf(path, "$path/", "$path\u0030")

    override fun close() {
        synchronized(readLock) {
            reader?.close()
            reader = null
        }
        synchronized(writeLock) {
            writer?.close()
            writer = null
        }
    }

    private fun bindOptionalText(st: SQLiteStatement, index: Int, value: String?) =
        if (value == null) st.bindNull(index) else st.bindText(index, value)

    private fun bindOptionalLong(st: SQLiteStatement, index: Int, value: Long?) =
        if (value == null) st.bindNull(index) else st.bindLong(index, value)

    private fun optionalText(st: SQLiteStatement, index: Int): String? = if (st.isNull(index)) null else st.getText(index)

    private fun optionalLong(st: SQLiteStatement, index: Int): Long? = if (st.isNull(index)) null else st.getLong(index)

    companion object {
        private const val LISTED = RcloneFolderState.LISTED
        private const val PENDING = RcloneFolderState.PENDING
        private const val SKIPPED = RcloneFolderState.SKIPPED

        /** Schema version that has per-folder state and the file triggers that leave out "other" files. */
        const val MIRROR_VERSION = 4L

        /** Schema version after the list-path fix: older databases are emptied once (see [resetRootPathRows]). */
        const val ROOT_PATH_VERSION = 5L

        /** True for a database that went through the mirror migration but not yet the list-path reset. Older ones migrate first. */
        fun needsRootPathReset(version: Long): Boolean = version in MIRROR_VERSION until ROOT_PATH_VERSION

        /** Files first: their triggers read the folder row. */
        val ROOT_PATH_RESET = listOf(
            "DELETE FROM file_ids",
            "DELETE FROM added",
            "DELETE FROM files",
            "DELETE FROM folders",
            "DELETE FROM tasks",
            "DELETE FROM warnings",
            "DELETE FROM runs",
        )

        /** A live listing's file row: keeps what a run stored (parse fields, a known modification time). */
        const val UPSERT_LIVE = "INSERT INTO files(folder_id, name, size, mod_time, kind, title, year, season, episode, badges, grp, norm_title, pv, seen, skey) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
            "ON CONFLICT(folder_id, name) DO UPDATE SET size = excluded.size, kind = excluded.kind, seen = excluded.seen, " +
            "mod_time = CASE WHEN excluded.mod_time > 0 THEN excluded.mod_time ELSE files.mod_time END"

        private const val RUNNING = 1L
        private const val IDLE = 0L
        private const val ADDED_KEEP = 200

        /**
         * The greatest character, U+10FFFF (F4 8F BF BF in UTF-8). The end of a prefix range "path >= p AND path < p + this":
         * SQLite compares UTF-8 bytes, and the old U+FFFF (EF BF BF) sorted below any name that starts with an emoji.
         */
        const val PATH_RANGE_END = "\uDBFF\uDFFF"

        /** A file's full path, from its folder's path and its own name. */
        const val PATH_EXPR = "(CASE WHEN d.path = '' THEN f.name ELSE d.path || '/' || f.name END)"
        const val HIT_COLUMNS = "d.remote, $PATH_EXPR, f.name, f.size, f.title, f.year, f.season, f.episode, f.badges, f.match_id"

        const val UPSERT = "INSERT INTO files(folder_id, name, size, mod_time, kind, title, year, season, episode, badges, grp, norm_title, pv, seen, skey) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
            "ON CONFLICT(folder_id, name) DO UPDATE SET size = excluded.size, kind = excluded.kind, " +
            "mod_time = CASE WHEN excluded.mod_time > 0 THEN excluded.mod_time ELSE files.mod_time END, " +
            "title = excluded.title, year = excluded.year, season = excluded.season, episode = excluded.episode, " +
            "badges = excluded.badges, grp = excluded.grp, norm_title = excluded.norm_title, pv = excluded.pv, seen = excluded.seen, skey = excluded.skey"

        /** The parent folder of a version-1 row, from its full path ('' for a file at the root). */
        private const val OLD_PARENT = "substr(rtrim(path, replace(path, '/', '')), 1, length(rtrim(path, replace(path, '/', ''))) - 1)"

        /** Version 1 to 2. File ids are copied as they are. FTS and its triggers are rebuilt by the caller. */
        val MIGRATION = listOf(
            "DROP TRIGGER IF EXISTS files_ai",
            "DROP TRIGGER IF EXISTS files_ad",
            "DROP TABLE IF EXISTS files_fts",
            "DROP INDEX IF EXISTS files_key",
            "DROP INDEX IF EXISTS files_seen",
            "DROP INDEX IF EXISTS files_title",
            "ALTER TABLE files RENAME TO files_old",
            "CREATE TABLE folders (" +
                "id INTEGER PRIMARY KEY, remote TEXT NOT NULL, path TEXT NOT NULL, kpath TEXT NOT NULL DEFAULT '', " +
                "changed INTEGER NOT NULL DEFAULT 0, checked INTEGER NOT NULL DEFAULT 0, seen INTEGER NOT NULL DEFAULT 0)",
            FILES_TABLE,
            "INSERT INTO folders(remote, path, changed, checked, seen) " +
                "SELECT remote, $OLD_PARENT, MAX(mod_time), COALESCE((SELECT last_complete FROM runs r WHERE r.remote = files_old.remote), 0), MAX(seen) " +
                "FROM files_old GROUP BY remote, $OLD_PARENT",
            "CREATE UNIQUE INDEX folders_key ON folders(remote, path)",
            "INSERT INTO files(id, folder_id, name, size, mod_time, kind, title, year, season, episode, badges, grp, norm_title, match_id, pv, seen) " +
                "SELECT o.id, d.id, o.name, o.size, o.mod_time, o.kind, o.title, o.year, o.season, o.episode, o.badges, o.grp, o.norm_title, o.match_id, o.pv, o.seen " +
                "FROM files_old o JOIN folders d ON d.remote = o.remote AND d.path = " +
                "substr(rtrim(o.path, replace(o.path, '/', '')), 1, length(rtrim(o.path, replace(o.path, '/', ''))) - 1)",
            "DROP TABLE files_old",
            "PRAGMA user_version = 2",
        )

        private const val FILES_TABLE = "CREATE TABLE IF NOT EXISTS files (" +
            "id INTEGER PRIMARY KEY, folder_id INTEGER NOT NULL, name TEXT NOT NULL, " +
            "size INTEGER NOT NULL, mod_time INTEGER NOT NULL, kind INTEGER NOT NULL, " +
            "title TEXT, year INTEGER, season INTEGER, episode INTEGER, badges TEXT NOT NULL DEFAULT '', grp TEXT, " +
            "norm_title TEXT, match_id TEXT, pv INTEGER NOT NULL, seen INTEGER NOT NULL, skey TEXT NOT NULL DEFAULT '')"

        /** Schema version that has the sort keys filled and [SORT_INDEX] built. */
        const val SORT_VERSION = 3L

        /** A folder's videos in natural order, paged by LIMIT/OFFSET. Built after the key backfill. */
        const val SORT_INDEX = "CREATE INDEX IF NOT EXISTS files_sort ON files(folder_id, skey)"

        val SCHEMA = listOf(
            // One row per folder path, so a path is stored once however many files sit in it.
            "CREATE TABLE IF NOT EXISTS folders (" +
                "id INTEGER PRIMARY KEY, remote TEXT NOT NULL, path TEXT NOT NULL, kpath TEXT NOT NULL DEFAULT '', " +
                "changed INTEGER NOT NULL DEFAULT 0, checked INTEGER NOT NULL DEFAULT 0, seen INTEGER NOT NULL DEFAULT 0, " +
                "state INTEGER NOT NULL DEFAULT 0, reason INTEGER NOT NULL DEFAULT 0, attempts INTEGER NOT NULL DEFAULT 0, listed INTEGER NOT NULL DEFAULT 0)",
            "CREATE UNIQUE INDEX IF NOT EXISTS folders_key ON folders(remote, path)",
            FILES_TABLE,
            "CREATE UNIQUE INDEX IF NOT EXISTS files_key ON files(folder_id, name)",
            "CREATE INDEX IF NOT EXISTS files_seen ON files(folder_id, seen)",
            // The newest-first pages of a remote's catalogue read this in order.
            "CREATE INDEX IF NOT EXISTS files_recent ON files(kind, mod_time)",
            "CREATE INDEX IF NOT EXISTS files_title ON files(norm_title, year) WHERE kind = 0",
            // One row per id a matched file answers to, in the form the title page uses ("tt...", "tmdb:603").
            "CREATE TABLE IF NOT EXISTS file_ids (file_id INTEGER NOT NULL, id TEXT NOT NULL, PRIMARY KEY (id, file_id)) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS file_ids_file ON file_ids(file_id)",
            // The videos each remote's last productive run added: the "New in your Cloud" row reads this.
            "CREATE TABLE IF NOT EXISTS added (remote TEXT NOT NULL, file_id INTEGER NOT NULL, run INTEGER NOT NULL, PRIMARY KEY (remote, file_id))",
            "CREATE TABLE IF NOT EXISTS runs (" +
                "remote TEXT PRIMARY KEY, run INTEGER NOT NULL, state INTEGER NOT NULL, started INTEGER NOT NULL, " +
                "last_complete INTEGER NOT NULL DEFAULT 0, files INTEGER NOT NULL DEFAULT 0, pending INTEGER NOT NULL DEFAULT 0, " +
                "finished INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS tasks (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, remote TEXT NOT NULL, run INTEGER NOT NULL, " +
                "path TEXT NOT NULL, recursive INTEGER NOT NULL, done INTEGER NOT NULL DEFAULT 0)",
            "CREATE INDEX IF NOT EXISTS tasks_open ON tasks(remote, run, done, id)",
            // Folders whose listing was too large to read; shown in Remote health.
            "CREATE TABLE IF NOT EXISTS warnings (remote TEXT NOT NULL, path TEXT NOT NULL, chars INTEGER NOT NULL, at INTEGER NOT NULL, " +
                "PRIMARY KEY (remote, path)) WITHOUT ROWID",
            "CREATE VIEW IF NOT EXISTS files_v AS SELECT f.id AS id, f.name AS name, d.path AS path FROM files f JOIN folders d ON d.id = f.folder_id",
        )

        const val FTS_TABLE = "CREATE VIRTUAL TABLE IF NOT EXISTS files_fts USING fts5(" +
            "name, path, content='files_v', content_rowid='id', tokenize='unicode61 remove_diacritics 2')"

        val FTS_TRIGGERS = listOf(
            "CREATE TRIGGER IF NOT EXISTS files_ai AFTER INSERT ON files WHEN new.kind < 2 BEGIN " +
                "INSERT INTO files_fts(rowid, name, path) VALUES (new.id, new.name, (SELECT path FROM folders WHERE id = new.folder_id)); END",
            "CREATE TRIGGER IF NOT EXISTS files_ad AFTER DELETE ON files WHEN old.kind < 2 BEGIN " +
                "INSERT INTO files_fts(files_fts, rowid, name, path) VALUES ('delete', old.id, old.name, (SELECT path FROM folders WHERE id = old.folder_id)); END",
        )
    }
}
