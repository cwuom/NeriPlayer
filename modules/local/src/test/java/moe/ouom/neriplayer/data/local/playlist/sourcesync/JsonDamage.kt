package moe.ouom.neriplayer.data.local.playlist.sourcesync

import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/** 平台的一个回答；[httpCode] 是 0 时根本没连上。[ends] 是它明确拒绝之后，哪些请求不该再发 */
internal data class Reply(val body: String, val httpCode: Int = 200, val ends: Ends = Ends.NOTHING) {
    enum class Ends { NOTHING, SOURCE, PLATFORM }
}

/**
 * 平台这一轮怎么出错。只由种子、轮次和是哪个请求决定，同时发出的几页谁先到都一样
 *
 * 平台会怎么错猜不全，逐个列举只测得到想得到的那些，所以真实格式的回答随便改：每个回答各自改坏 0 到 3 处
 */
internal class FaultPlan(private val seed: Int) {
    /** 每一百个回答里有几个被改坏，有几个干脆不给内容；都是 0 就是平台恢复正常 */
    class Trouble(val damaged: Int, val refused: Int)

    /** 一直错在同一个请求上，[refusal] 是空的就是每次都改坏同一处 */
    data class Fixed(val request: String, val refusal: Reply?)

    @Volatile
    var round = 0

    @Volatile
    var trouble = HEALTHY

    @Volatile
    var fixed: List<Fixed> = emptyList()

    val damages = AtomicInteger()
    val refusals = AtomicInteger()

    /** [request] 是哪个请求，[phase] 是这一轮第几遍读这个来源 */
    fun reply(request: String, phase: Int, refusals: List<Reply>, healthy: JSONObject): Reply {
        fixed.firstOrNull { it.request == request }?.let { return fixedReply(it, healthy) }
        val random = Random("$seed/$round/$request/$phase".hashCode())
        if (random.nextInt(100) < trouble.refused) {
            this.refusals.incrementAndGet()
            return refusals.random(random)
        }
        if (random.nextInt(100) < trouble.damaged) damage(healthy, random, times = random.nextInt(1, 4))
        return Reply(healthy.toString())
    }

    private fun fixedReply(fault: Fixed, healthy: JSONObject): Reply {
        if (fault.refusal != null) return fault.refusal.also { refusals.incrementAndGet() }
        damage(healthy, Random(seed), times = 1)
        return Reply(healthy.toString())
    }

    private fun damage(answer: JSONObject, random: Random, times: Int) {
        repeat(times) { JsonDamage(random).damage(answer) }
        damages.addAndGet(times)
    }

    companion object {
        val HEALTHY = Trouble(damaged = 0, refused = 0)
    }
}

/**
 * 把一份回答改坏一处，不看它是哪个平台的哪个接口
 *
 * 从最外层一路随机往里走，停在哪里就改哪里：列表删一条、重复一条或清空，数字改大改小，标志翻转，
 * 任何一项都可能整个没有或者换了类型
 */
internal class JsonDamage(private val random: Random) {
    private class Place(val holder: Any, val key: Any, val value: Any) {
        val isList: Boolean get() = value is JSONArray
        val holdsMore: Boolean get() = value is JSONObject || value is JSONArray

        fun remove() {
            if (holder is JSONObject) holder.remove(key as String) else (holder as JSONArray).remove(key as Int)
        }

        fun put(changed: Any) {
            if (holder is JSONObject) holder.put(key as String, changed) else (holder as JSONArray).put(key as Int, changed)
        }
    }

    fun damage(answer: JSONObject) {
        var place = pickPlace(answer) ?: return
        while (place.holdsMore && random.nextInt(4) < if (place.isList) 2 else 3) place = pickPlace(place.value) ?: break
        alter(place)
    }

    /** 装着别的东西的和标志更要紧，标题、时长这些改坏了影响不了增删 */
    private fun pickPlace(holder: Any): Place? = placesIn(holder)
        .flatMap { place -> List(if (place.holdsMore || place.value is Boolean) 3 else 1) { place } }
        .randomOrNull(random)

    private fun placesIn(holder: Any): List<Place> = when (holder) {
        is JSONObject -> holder.keys().asSequence().sorted().map { Place(holder, it, holder.get(it)) }.toList()
        is JSONArray -> List(holder.length()) { Place(holder, it, holder.get(it)) }
        else -> emptyList()
    }

    private fun alter(place: Place) {
        val value = place.value
        when (random.nextInt(6)) {
            0 -> place.remove()
            1 -> place.put(listOf(JSONObject.NULL, JSONObject(), "?", true).random(random))
            else -> when (value) {
                is JSONArray -> alterList(value)
                is Boolean -> place.put(!value)
                is Number -> place.put(otherNumber(value.toLong()))
                else -> place.remove()
            }
        }
    }

    private fun alterList(list: JSONArray) {
        val size = list.length()
        when {
            size == 0 || random.nextInt(5) == 0 -> while (list.length() > 0) list.remove(0)
            random.nextBoolean() -> list.remove(random.nextInt(size))
            else -> list.put(JSONArray(JSONArray().put(list.get(random.nextInt(size))).toString()).get(0))
        }
    }

    /** 编号改成旁边那个就成了另一首歌；总数不改得太大，免得真的去翻几百页 */
    private fun otherNumber(value: Long): Long {
        val changed = when (random.nextInt(4)) {
            0 -> 0L
            1 -> value + random.nextInt(1, 4)
            2 -> value - random.nextInt(1, 4)
            else -> random.nextLong(80)
        }
        return if (changed == value) value + 1 else changed
    }
}
