package moe.ouom.neriplayer.mod.broker.data

import java.time.Clock
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.broker.ModAttention
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.broker.Operation

/** [ModUserData] 里全部功能对应的操作 */
internal class UserDataOperations(
    services: ModHostServices,
    book: ModSongBook,
    attention: ModAttention,
    rehearsals: ModRehearsals,
    clock: () -> Clock,
    now: () -> Long,
    record: (modId: String, message: String) -> Unit
) {
    private val data = services.data
    private val songs = ModSongPicker(book, services::everySong)

    val all: Map<String, Operation> =
        HistoryOperations(data.history, book, songs, rehearsals, clock, now).all +
            DownloadOperations(data.downloads, data.consent, attention, book, songs, record).all +
            CollectionOperations(data, attention, book, songs, record, now).all
}
