package com.onus.demotest.feature.accountsync

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.OnAccountsUpdateListener
import android.content.ContentResolver
import android.content.ContentValues
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.onus.demotest.R
import com.onus.demotest.data.ActivityStateManager
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/** 页面只负责账号选择、笔记编辑与结果展示；数据复制由系统调度的同步服务执行。 */
class AccountSyncDemoActivity : AppCompatActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var syncObserver: Any? = null
    private var accounts = emptyList<Account>()
    private var selectedId: String? = null
    private lateinit var spinner: Spinner
    private lateinit var titleInput: EditText
    private lateinit var bodyInput: EditText
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private val accountListener = OnAccountsUpdateListener {
        Log.d("onuszhao", "OnAccountsUpdateListener  isDestroyed=$isDestroyed")
        if (!isDestroyed) handleAccountsChanged()
    }
    private val dataObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) { refresh() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 沿用项目现有主题，旧系统由控件自身设置保证白底上的文字可读。
        setTheme(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) R.style.ActivityMain_Light else R.style.ActivityMain)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        supportActionBar?.hide()
        val padding = (16 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(padding, padding, padding, padding)
            setBackgroundResource(R.color.white)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundResource(R.color.white)
            isFillViewport = true
            addView(container)
        }
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
        }
        ViewCompat.requestApplyInsets(scroll)
        fun text(label: Int) = TextView(this).apply {
            setText(label); setTextColor(getColor(R.color.black)); textSize = 14f; container.addView(this)
        }
        text(R.string.account_sync_description)
        spinner = Spinner(this).also { container.addView(it) }
        fun button(label: Int, action: () -> Unit) = Button(this).apply {
            setText(label); isAllCaps = false; textSize = 13f
            setOnClickListener { try { action() } catch (e: Exception) { error(e) } }
            container.addView(this)
        }
        button(R.string.account_sync_add) {
            AccountSyncConfig.add(this) { e -> if (e != null) error(e) else rebuildAccounts() }
        }
        button(R.string.account_sync_login_again) {
            AccountSyncConfig.loginAgain(this, current()) { e -> if (e != null) error(e) else refresh() }
        }
        button(R.string.account_sync_remove) {
            val account = current()
            AlertDialog.Builder(this).setMessage(R.string.account_sync_remove_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    execute { AccountSyncConfig.remove(applicationContext, account); runOnUiThread { rebuildAccounts() } }
                }.show()
        }
        titleInput = EditText(this).apply {
            setHint(R.string.account_sync_note_title); setSingleLine(true)
            setTextColor(getColor(R.color.black)); setHintTextColor(android.graphics.Color.DKGRAY)
            backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.DKGRAY)
            container.addView(this)
        }
        bodyInput = EditText(this).apply {
            setHint(R.string.account_sync_note_body); minLines = 2; maxLines = 4
            setTextColor(getColor(R.color.black)); setHintTextColor(android.graphics.Color.DKGRAY)
            backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.DKGRAY)
            container.addView(this)
        }
        button(R.string.account_sync_new) { clearEditor() }
        button(R.string.account_sync_save) {
            val account = current(); val id = selectedId
            val title = titleInput.text.toString().trim(); val body = bodyInput.text.toString()
            require(title.length in 1..120 && body.length <= 2000) { getString(R.string.account_sync_note_invalid) }
            execute {
                val values = ContentValues().apply { put("title", title); put("body", body) }
                val uri = AccountSyncProvider.uri(applicationContext, account.name, id)
                if (id == null) contentResolver.insert(uri, values)
                else check(contentResolver.update(uri, values, null, null) == 1)
                runOnUiThread {
                    if (resumed && AccountSyncConfig.selected(this)?.name == account.name) clearEditor()
                }
            }
        }
        button(R.string.account_sync_request) { val a = current(); execute { AccountSyncConfig.request(applicationContext, a) } }
        button(R.string.account_sync_enable) { val a = current(); execute { AccountSyncConfig.enable(applicationContext, a) } }
        button(R.string.account_sync_stop) { val a = current(); execute { AccountSyncConfig.stop(applicationContext, a) } }
        button(R.string.account_sync_keep_local) { resolve("local") }
        button(R.string.account_sync_use_remote) { resolve("remote") }
        button(R.string.account_sync_edit_cloud) {
            val account = current()
            val id = checkNotNull(selectedId) { getString(R.string.account_sync_select_note) }
            val cloudTitle = EditText(this).apply { setHint(R.string.account_sync_note_title); setText(titleInput.text.toString()) }
            val cloudBody = EditText(this).apply { setHint(R.string.account_sync_note_body); setText(bodyInput.text.toString()) }
            val editor = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(cloudTitle); addView(cloudBody) }
            AlertDialog.Builder(this).setTitle(R.string.account_sync_edit_cloud).setView(editor)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val title = cloudTitle.text.toString().trim()
                    val body = cloudBody.text.toString()
                    execute {
                        val username = AccountManager.get(applicationContext).getUserData(account, AccountSyncConfig.USERNAME)
                        check(!username.isNullOrEmpty()) { getString(R.string.account_sync_login_required) }
                        SimulatedNotesCloud(applicationContext).use { it.editFromOtherSide(username, id, title, body) }
                        runOnUiThread { if (resumed) Toast.makeText(this, R.string.account_sync_cloud_edited, Toast.LENGTH_LONG).show() }
                    }
                }.show()
        }
        button(R.string.account_sync_refresh) { refresh() }
        status = text(R.string.account_sync_no_account).apply { setTextIsSelectable(true) }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; container.addView(this) }
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                (view as? TextView)?.setTextColor(getColor(R.color.black))
                accounts.getOrNull(position)?.let {
                    AccountSyncConfig.select(this@AccountSyncDemoActivity, it); clearEditor(); refresh()
                }
            }
        }
        AccountManager.get(this).addOnAccountsUpdatedListener(accountListener, handler, true)
    }

    private fun current() = checkNotNull(AccountSyncConfig.selected(this)) { getString(R.string.account_sync_create_first) }
    private fun clearEditor() { selectedId = null; titleInput.text.clear(); bodyInput.text.clear() }
    private fun resolve(choice: String) {
        val account = current(); val id = checkNotNull(selectedId) { getString(R.string.account_sync_select_note) }
        fun apply() = execute {
            check(contentResolver.update(AccountSyncProvider.uri(applicationContext, account.name, id),
                ContentValues().apply { put("resolve", choice) }, null, null) == 1)
        }
        if (choice == "remote") AlertDialog.Builder(this).setMessage(R.string.account_sync_remote_confirm)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok) { _, _ -> apply() }.show()
        else apply()
    }
    private fun execute(block: () -> Unit) {
        worker.execute {
            try { block() } catch (e: Exception) { runOnUiThread { error(e) } }
            runOnUiThread { refresh() }
        }
    }
    private fun error(e: Exception) {
        if (!isDestroyed && resumed) Toast.makeText(this, e.message ?: e.javaClass.simpleName, Toast.LENGTH_LONG).show()
    }
    private fun handleAccountsChanged() {
        // 系统设置中删除账号时页面已暂停，仍需清理本地数据。
        execute { contentResolver.call(AccountSyncProvider.root(applicationContext), "prune_accounts", null, null) }
        rebuildAccounts()
    }
    private fun rebuildAccounts() {
        val existAccounts = AccountSyncConfig.accounts(this)
        Log.d("onuszhao", "rebuildAccounts  size=${existAccounts.size}}  ${existAccounts.map { "${it.name}_${it.type}"}}")

        if (!resumed || !::spinner.isInitialized) return
        val newAccounts = AccountSyncConfig.accounts(this)
        val selected = AccountSyncConfig.selected(this)
        if (newAccounts != accounts) {
            accounts = newAccounts
            spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, accounts.map { it.name })
        }
        val index = accounts.indexOf(selected)
        if (index >= 0 && spinner.selectedItemPosition != index) spinner.setSelection(index)
        if (selected == null) clearEditor()
        refresh()
    }
    private fun refresh() {
        if (!resumed || !::status.isInitialized) return
        val account = AccountSyncConfig.selected(this)
        if (account == null) { status.setText(R.string.account_sync_no_account); list.removeAllViews(); return }
        worker.execute {
            try {
                val rows = mutableListOf<Note>()
                contentResolver.query(AccountSyncProvider.uri(applicationContext, account.name), null, null, null, null)?.use {
                    while (it.moveToNext()) {
                        fun str(key: String) = it.getString(it.getColumnIndexOrThrow(key)).orEmpty()
                        fun number(key: String) = it.getLong(it.getColumnIndexOrThrow(key))
                        rows += Note(str("_id"), str("title"), str("body"), number("revision"), number("dirty") != 0L,
                            number("remote_revision"), str("remote_title"), str("remote_body"))
                    }
                }
                val result = contentResolver.call(AccountSyncProvider.root(applicationContext), "status", account.name, null)
                val last = result?.getLong("time") ?: 0
                val whenText = if (last == 0L) getString(R.string.account_sync_never) else DateFormat.getDateTimeInstance().format(Date(last))
                val periodic = ContentResolver.getPeriodicSyncs(account, AccountSyncConfig.authority(this)).joinToString { "${it.period}s" }
                val summary = getString(R.string.account_sync_status, account.name,
                    rows.count { it.dirty }, rows.count { it.remoteRevision > 0 },
                    periodic.ifEmpty { getString(R.string.account_sync_none) },
                    ContentResolver.isSyncPending(account, AccountSyncConfig.authority(this)).toString(),
                    ContentResolver.isSyncActive(account, AccountSyncConfig.authority(this)).toString(),
                    whenText, result?.getString("message") ?: getString(R.string.account_sync_never))
                runOnUiThread {
                    if (!resumed || AccountSyncConfig.selected(this)?.name != account.name) return@runOnUiThread
                    status.text = summary; list.removeAllViews()
                    rows.forEach { note ->
                        list.addView(Button(this).apply {
                            isAllCaps = false; textSize = 13f
                            text = getString(R.string.account_sync_note_row, note.title, note.body, note.revision,
                                if (note.dirty) getString(R.string.account_sync_dirty) else getString(R.string.account_sync_clean)) +
                                if (note.remoteRevision > 0) getString(R.string.account_sync_conflict_row, note.remoteTitle, note.remoteBody) else ""
                            setOnClickListener { selectedId = note.id; titleInput.setText(note.title); bodyInput.setText(note.body) }
                        })
                    }
                }
            } catch (e: Exception) { runOnUiThread { error(e) } }
        }
    }

    override fun onResume() {
        super.onResume(); resumed = true
        ActivityStateManager.setCurActivity(this)
        contentResolver.registerContentObserver(AccountSyncProvider.root(this), true, dataObserver)
        syncObserver = ContentResolver.addStatusChangeListener(ContentResolver.SYNC_OBSERVER_TYPE_SETTINGS or
            ContentResolver.SYNC_OBSERVER_TYPE_PENDING or ContentResolver.SYNC_OBSERVER_TYPE_ACTIVE) { handler.post { refresh() } }
        handleAccountsChanged()
    }
    override fun onPause() {
        resumed = false
        contentResolver.unregisterContentObserver(dataObserver)
        syncObserver?.let { ContentResolver.removeStatusChangeListener(it) }; syncObserver = null
        super.onPause()
    }
    override fun onDestroy() {
        AccountManager.get(this).removeOnAccountsUpdatedListener(accountListener)
        handler.removeCallbacksAndMessages(null)
        worker.shutdown()
        if (ActivityStateManager.getCurActivity() === this) ActivityStateManager.release()
        super.onDestroy()
    }
    private data class Note(val id: String, val title: String, val body: String, val revision: Long,
        val dirty: Boolean, val remoteRevision: Long, val remoteTitle: String, val remoteBody: String)
}
