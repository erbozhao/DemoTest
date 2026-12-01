package com.onus.demotest.feature.accountsync

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import org.json.JSONObject
import java.util.UUID

/** 私有笔记数据入口；账号条件由 URI 强制提供，调用方不能省略。 */
class AccountSyncProvider : ContentProvider() {
    private lateinit var helper: NotesDatabase
    private val app get() = requireNotNull(context)

    override fun onCreate(): Boolean {
        helper = NotesDatabase(app)
        return true
    }

    private fun owner(uri: Uri): String {
        require(uri.authority == AccountSyncConfig.authority(app) && uri.pathSegments.firstOrNull() == "notes")
        val name = requireNotNull(uri.getQueryParameter("account"))
        require(AccountSyncConfig.accounts(app).any { it.name == name }) { "账号已移除" }
        return name
    }

    override fun getType(uri: Uri) = "vnd.android.cursor.dir/vnd.demotest.note"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val name = owner(uri)
        require(projection == null || projection.all { it in COLUMNS })
        val id = uri.pathSegments.getOrNull(1)
        val where = "account=?" + (if (id != null) " AND _id=?" else "") +
            (if (uri.getQueryParameter("dirty") == "1") " AND dirty=1" else "")
        val args = if (id == null) arrayOf(name) else arrayOf(name, id)
        return helper.readableDatabase.query("notes", projection, where, args, null, null, "rowid DESC").apply {
            setNotificationUri(app.contentResolver, root(app))
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val name = owner(uri)
        val input = requireNotNull(values)
        val title = requireNotNull(input.getAsString("title")).trim()
        val body = input.getAsString("body").orEmpty()
        require(title.length in 1..120 && body.length <= 2000) { "标题需为 1–120 字，正文最多 2000 字" }
        val id = UUID.randomUUID().toString()
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val count = db.rawQuery("SELECT COUNT(*) FROM notes WHERE account=?", arrayOf(name)).use {
                it.moveToFirst(); it.getInt(0)
            }
            require(count < 100) { "演示版每个账号最多保存 100 条笔记" }
            db.insertOrThrow("notes", null, ContentValues().apply {
                put("account", name); put("_id", id); put("title", title); put("body", body)
            })
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        notifyChanged()
        return uri.buildUpon().appendPath(id).build()
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        val name = owner(uri)
        val id = requireNotNull(uri.pathSegments.getOrNull(1))
        val input = requireNotNull(values)
        val db = helper.writableDatabase
        var changed = 0
        db.beginTransaction()
        try {
            db.query("notes", null, "account=? AND _id=?", arrayOf(name, id), null, null, null).use { row ->
                if (row.moveToFirst()) {
                    fun text(key: String) = row.getString(row.getColumnIndexOrThrow(key))
                    fun number(key: String) = row.getLong(row.getColumnIndexOrThrow(key))
                    val out = ContentValues().apply { put("local_version", number("local_version") + 1) }
                    when (input.getAsString("resolve")) {
                        "local", "remote" -> {
                            require(number("remote_revision") > 0) { "该笔记没有待解决冲突" }
                            out.put("revision", number("remote_revision"))
                            if (input.getAsString("resolve") == "remote") {
                                out.put("title", text("remote_title")); out.put("body", text("remote_body"))
                                out.put("dirty", 0)
                            } else out.put("dirty", 1)
                            out.put("remote_revision", 0); out.putNull("remote_title"); out.putNull("remote_body")
                        }
                        else -> {
                            val title = requireNotNull(input.getAsString("title")).trim()
                            val body = input.getAsString("body").orEmpty()
                            require(title.length in 1..120 && body.length <= 2000)
                            out.put("title", title); out.put("body", body); out.put("dirty", 1)
                        }
                    }
                    changed = db.update("notes", out, "account=? AND _id=?", arrayOf(name, id))
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        notifyChanged()
        return changed
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("请通过账号管理入口清理本地数据")

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val db = helper.writableDatabase
        if (method == "prune_accounts") {
            val names = db.rawQuery("SELECT account FROM notes UNION SELECT account FROM sync_state", null).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getString(0)) }
            }
            names.forEach { name ->
                val account = android.accounts.Account(name, AccountSyncConfig.type(app))
                synchronized(AccountSyncConfig.lock(account)) {
                    if (!AccountSyncConfig.exists(app, account)) call("clear_account", name, null)
                }
            }
            return Bundle.EMPTY
        }
        val name = requireNotNull(arg)
        if (method == "clear_account") {
            db.beginTransaction()
            try {
                db.delete("notes", "account=?", arrayOf(name))
                db.delete("sync_state", "account=?", arrayOf(name))
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        } else {
            require(AccountSyncConfig.accounts(app).any { it.name == name }) { "账号已移除" }
            when (method) {
                "apply_sync" -> applySync(name, JSONObject(requireNotNull(extras?.getString("payload"))))
                "record_status" -> db.insertWithOnConflict("sync_state", null, ContentValues().apply {
                    put("account", name); put("message", extras?.getString("message").orEmpty())
                    put("time", System.currentTimeMillis())
                }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
                "status" -> return Bundle().apply {
                    db.query("sync_state", null, "account=?", arrayOf(name), null, null, null).use {
                        if (it.moveToFirst()) {
                            putString("message", it.getString(it.getColumnIndexOrThrow("message")))
                            putLong("time", it.getLong(it.getColumnIndexOrThrow("time")))
                        }
                    }
                }
                else -> throw IllegalArgumentException("未知操作")
            }
        }
        notifyChanged()
        return Bundle.EMPTY
    }

    /** 只有服务器确认的本地版本才可清除脏标记，避免上传期间的新编辑被覆盖。 */
    private fun applySync(name: String, payload: JSONObject) {
        val db = helper.writableDatabase
        val ack = mutableMapOf<String, JSONObject>()
        val accepted = payload.getJSONArray("acknowledged")
        for (i in 0 until accepted.length()) accepted.getJSONObject(i).let { ack[it.getString("id")] = it }
        val notes = payload.getJSONArray("notes")
        db.beginTransaction()
        try {
            for (i in 0 until notes.length()) {
                val remote = notes.getJSONObject(i)
                val id = remote.getString("id")
                val revision = remote.getLong("revision")
                db.query("notes", null, "account=? AND _id=?", arrayOf(name, id), null, null, null).use { row ->
                    val exists = row.moveToFirst()
                    fun number(key: String) = row.getLong(row.getColumnIndexOrThrow(key))
                    val acceptedVersion = ack[id]?.getLong("client_version")
                    val out = ContentValues()
                    if (!exists || number("dirty") == 0L || number("local_version") == acceptedVersion) {
                        out.put("title", remote.getString("title")); out.put("body", remote.getString("body"))
                        out.put("revision", revision); out.put("dirty", 0); out.put("remote_revision", 0)
                        out.putNull("remote_title"); out.putNull("remote_body")
                    } else if (acceptedVersion != null) {
                        // 模拟云端接收了旧版本，但本地已继续编辑：保留新内容，仅推进基线。
                        out.put("revision", revision)
                    } else if (number("revision") != revision) {
                        out.put("remote_revision", revision); out.put("remote_title", remote.getString("title"))
                        out.put("remote_body", remote.getString("body"))
                    }
                    if (exists) {
                        if (out.size() > 0) db.update("notes", out, "account=? AND _id=?", arrayOf(name, id))
                    }
                    else {
                        out.put("account", name); out.put("_id", id)
                        db.insertOrThrow("notes", null, out)
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun notifyChanged() = app.contentResolver.notifyChange(root(app), null, 0)

    companion object {
        private val COLUMNS = setOf("account", "_id", "title", "body", "revision", "local_version", "dirty",
            "remote_revision", "remote_title", "remote_body")
        fun root(context: Context): Uri = Uri.parse("content://${AccountSyncConfig.authority(context)}/notes")
        fun uri(context: Context, account: String, id: String? = null): Uri = root(context).buildUpon().apply {
            if (id != null) appendPath(id)
            appendQueryParameter("account", account)
        }.build()
    }
}
