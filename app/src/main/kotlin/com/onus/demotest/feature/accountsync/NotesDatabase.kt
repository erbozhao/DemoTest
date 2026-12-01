package com.onus.demotest.feature.accountsync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** 笔记的联合主键包含系统账号，所有读写都必须附带账号条件。 */
internal class NotesDatabase(context: Context) : SQLiteOpenHelper(context, "account_notes.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE notes (
            account TEXT NOT NULL, _id TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL,
            revision INTEGER NOT NULL DEFAULT 0, local_version INTEGER NOT NULL DEFAULT 1,
            dirty INTEGER NOT NULL DEFAULT 1, remote_revision INTEGER NOT NULL DEFAULT 0,
            remote_title TEXT, remote_body TEXT, PRIMARY KEY(account,_id))""")
        db.execSQL("""CREATE TABLE sync_state (
            account TEXT PRIMARY KEY, message TEXT NOT NULL, time INTEGER NOT NULL)""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}
