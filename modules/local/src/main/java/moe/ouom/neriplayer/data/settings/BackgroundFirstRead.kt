package moe.ouom.neriplayer.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KProperty

/**
 * 第一次读取固定放到后台线程
 *
 * DataStore 1.3 起，第一次读取是在调用方的协程里拿着锁等结果的。主线程上的协程正在第一次读取时，
 * 如果主线程又停下来同步等设置，锁就再也还不掉，两边互相等死
 */
internal class BackgroundFirstRead(private val store: DataStore<Preferences>) : DataStore<Preferences> by store {
    @Volatile
    private var loaded = false

    override val data: Flow<Preferences> = flow {
        if (!loaded) {
            withContext(Dispatchers.IO) { store.data.first() }
            loaded = true
        }
        emitAll(store.data)
    }
}

/** 同一个文件在进程里只能有一个 DataStore，包装也只建一次 */
internal class BackgroundFirstReadProperty(
    private val delegate: ReadOnlyProperty<Context, DataStore<Preferences>>
) : ReadOnlyProperty<Context, DataStore<Preferences>> {
    @Volatile
    private var store: DataStore<Preferences>? = null

    override fun getValue(thisRef: Context, property: KProperty<*>): DataStore<Preferences> =
        store ?: synchronized(this) {
            store ?: BackgroundFirstRead(delegate.getValue(thisRef, property)).also { store = it }
        }
}
