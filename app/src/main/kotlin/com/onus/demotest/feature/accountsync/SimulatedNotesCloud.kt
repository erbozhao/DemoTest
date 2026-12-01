package com.onus.demotest.feature.accountsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal class DemoSessionExpired : Exception("模拟登录已失效，请重新登录")

/** 独立数据库模拟云端；不会访问网络或校验真实密码，也不与其他设备共享。 */
internal class SimulatedNotesCloud(context: Context) : SQLiteOpenHelper(context, "simulated_notes_cloud.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE sessions(token TEXT PRIMARY KEY, username TEXT NOT NULL)")
        db.execSQL("CREATE TABLE notes(username TEXT NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(username,id))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun login(username: String, password: String): String {
        require(username.isNotBlank() && password.isNotBlank())
        val token = UUID.randomUUID().toString()
        writableDatabase.insertOrThrow("sessions", null, ContentValues().apply {
            put("token", token); put("username", username)
        })
        return token
    }

    fun logout(token: String) { writableDatabase.delete("sessions", "token=?", arrayOf(token)) }

    fun sync(token: String, uploads: JSONArray): JSONObject {
        val db = writableDatabase
        val accepted = JSONArray()
        val conflicts = JSONArray()
        val notes = JSONArray()
        db.beginTransaction()
        try {
            checkCancellation()
            val username = db.query("sessions", arrayOf("username"), "token=?", arrayOf(token), null, null, null).use {
                if (!it.moveToFirst()) throw DemoSessionExpired()
                it.getString(0)
            }
            for (i in 0 until uploads.length()) {
                checkCancellation()
                val item = uploads.getJSONObject(i)
                val id = item.getString("id")
                val title = item.getString("title")
                val body = item.getString("body")
                val base = item.getLong("base_revision")
                val version = item.getLong("client_version")
                require(title.length in 1..120 && body.length <= 2000 && base >= 0 && version > 0)
                val current = db.query("notes", null, "username=? AND id=?", arrayOf(username, id), null, null, null).use {
                    if (!it.moveToFirst()) null else Triple(it.getLong(it.getColumnIndexOrThrow("revision")),
                        it.getString(it.getColumnIndexOrThrow("title")), it.getString(it.getColumnIndexOrThrow("body")))
                }
                val actual = current?.first ?: 0L
                if (base != actual) {
                    if (current != null && current.second == title && current.third == body) {
                        accepted.put(JSONObject().put("id", id).put("client_version", version).put("revision", actual))
                    } else conflicts.put(id)
                    continue
                }
                if (current == null) {
                    val count = db.rawQuery("SELECT COUNT(*) FROM notes WHERE username=?", arrayOf(username)).use { it.moveToFirst(); it.getInt(0) }
                    require(count < 100) { "每个演示账号最多保存 100 条笔记" }
                }
                val revision = actual + 1
                db.insertWithOnConflict("notes", null, ContentValues().apply {
                    put("username", username); put("id", id); put("title", title); put("body", body); put("revision", revision)
                }, SQLiteDatabase.CONFLICT_REPLACE)
                accepted.put(JSONObject().put("id", id).put("client_version", version).put("revision", revision))
            }
            db.query("notes", null, "username=?", arrayOf(username), null, null, "id").use {
                while (it.moveToNext()) notes.put(JSONObject().put("id", it.getString(it.getColumnIndexOrThrow("id")))
                    .put("title", it.getString(it.getColumnIndexOrThrow("title")))
                    .put("body", it.getString(it.getColumnIndexOrThrow("body")))
                    .put("revision", it.getLong(it.getColumnIndexOrThrow("revision"))))
            }
            checkCancellation()
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return JSONObject().put("notes", notes).put("acknowledged", accepted).put("conflicts", conflicts)
    }

    /** 页面可模拟另一端编辑，不修改笔记本地库，便于验证下载及冲突。 */
    fun editFromOtherSide(username: String, id: String, title: String, body: String) {
        require(title.length in 1..120 && body.length <= 2000)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val revision = db.query("notes", arrayOf("revision"), "username=? AND id=?", arrayOf(username, id), null, null, null).use {
                check(it.moveToFirst()) { "请先同步这条笔记，再模拟另一端修改" }; it.getLong(0) + 1
            }
            db.update("notes", ContentValues().apply { put("title", title); put("body", body); put("revision", revision) },
                "username=? AND id=?", arrayOf(username, id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun checkCancellation() { if (Thread.currentThread().isInterrupted) throw InterruptedException() }
}
