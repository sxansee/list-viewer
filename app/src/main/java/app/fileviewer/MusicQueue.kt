package app.fileviewer

import kotlin.random.Random

/*
 * What goes into the play queue when a song is chosen on a screen, and in which order a shuffled queue plays. The player
 * (ExoPlayer) keeps the queue and does the playing; this only decides what to hand it. Like the library it knows nothing about
 * Android, so the tests run it directly.
 */

/** The most songs that are handed to the player at once. A longer list is cut to this many. */
const val MAX_QUEUE = 3000

/** The songs to hand to the player, and which of them to start with ([start] is a position in [songs]). */
class QueuePlan(val songs: List<Song>, val start: Int)

/**
 * The queue for playing [source] (the list on the screen) in its own order from the song at [tapped]. A list of up to [max]
 * songs is the queue itself; a longer one is cut to [max] songs around the chosen one, so the songs next to it are still there.
 */
fun planQueue(source: List<Song>, tapped: Int, max: Int = MAX_QUEUE): QueuePlan {
    if (source.isEmpty()) return QueuePlan(emptyList(), 0)
    val at = tapped.coerceIn(0, source.size - 1)
    if (source.size <= max) return QueuePlan(source, at)
    val from = (at - max / 2).coerceIn(0, source.size - max)
    return QueuePlan(ArrayList(source.subList(from, from + max)), at - from)
}

private fun swap(a: IntArray, i: Int, j: Int) {
    val t = a[i]
    a[i] = a[j]
    a[j] = t
}

/**
 * The queue for playing [source] shuffled. A list of up to [max] songs is all in the queue; from a longer one a random [max]
 * of them are taken. The songs stay in the order of [source] (the player does the shuffling, see [shuffleOrder]), so turning
 * the shuffle off plays them in that order. The song at [must], when it is given, is always taken and is the one to start with;
 * otherwise the start is a random song.
 */
fun planSample(source: List<Song>, random: Random, max: Int = MAX_QUEUE, must: Int = -1): QueuePlan {
    if (source.isEmpty()) return QueuePlan(emptyList(), 0)
    val chosen = if (must in source.indices) must else -1
    val taken: IntArray
    if (source.size <= max) {
        taken = IntArray(source.size) { it }
    } else {
        // The first `max` places of a shuffled list of the positions are the sample; the chosen song is put in the first place.
        val all = IntArray(source.size) { it }
        var from = 0
        if (chosen >= 0) {
            swap(all, 0, chosen)
            from = 1
        }
        for (i in from until max) swap(all, i, i + random.nextInt(source.size - i))
        taken = all.copyOf(max)
        taken.sort()
    }
    val songs = taken.map { source[it] }
    val start = if (chosen >= 0) taken.indexOf(chosen) else random.nextInt(songs.size)
    return QueuePlan(songs, start)
}

/**
 * The order in which a queue of [count] songs plays when it is shuffled: a list of the positions in the queue, each once, with
 * [first] at the front (the song that was chosen plays first) and all the others in random order after it.
 */
fun shuffleOrder(count: Int, first: Int, random: Random): IntArray {
    val order = IntArray(count) { it }
    if (count < 2) return order
    swap(order, 0, first.coerceIn(0, count - 1))
    for (i in count - 1 downTo 2) swap(order, i, 1 + random.nextInt(i))
    return order
}

/**
 * The order of play [order] (the positions in the queue, each once) with [item] standing right after the position [after],
 * or at the end when [after] is null or is not in the order. [item] is taken out of its old place first, if it had one.
 */
fun placeInOrder(order: IntArray, item: Int, after: Int?): IntArray {
    val out = ArrayList<Int>(order.size + 1)
    for (x in order) if (x != item) out.add(x)
    val at = if (after == null) -1 else out.indexOf(after)
    out.add(if (at < 0) out.size else at + 1, item)
    return out.toIntArray()
}
