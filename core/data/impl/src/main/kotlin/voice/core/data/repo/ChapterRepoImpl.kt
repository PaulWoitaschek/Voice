package voice.core.data.repo

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.repo.internals.dao.ChapterDao
import voice.core.data.runForMaxSqlVariableNumber

// guard: one cache for the whole app, so chapters a sync updates show up everywhere
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
public class ChapterRepoImpl(private val dao: ChapterDao) : ChapterRepo {

  private val cache: MutableMap<ChapterId, Chapter?> = Collections.synchronizedMap(mutableMapOf())
  private val puts = AtomicInteger()

  internal val version: Int
    get() = puts.get()

  override suspend fun get(id: ChapterId): Chapter? {
    val cached = cache[id]
    // perf: a missing chapter is cached as `null`
    if (cached != null || cache.containsKey(id)) return cached
    val loaded = dao.chapter(id)
    // guard: a put while this was read is newer
    return cache.putIfAbsent(id, loaded) ?: loaded
  }

  override suspend fun get(ids: List<ChapterId>): List<Chapter> {
    warmup(ids)
    return ids.mapNotNull { cache[it] }
  }

  internal suspend fun warmup(ids: List<ChapterId>) {
    val missing = ids.filter { it !in cache }
    missing
      .runForMaxSqlVariableNumber {
        dao.chapters(it)
      }
      .forEach { cache.putIfAbsent(it.id, it) }
  }

  override suspend fun put(chapter: Chapter) {
    put(listOf(chapter))
  }

  override suspend fun put(chapters: List<Chapter>) {
    if (chapters.isEmpty()) return
    dao.insertAll(chapters)
    publish(chapters)
  }

  internal fun publish(chapters: List<Chapter>) {
    chapters.forEach { cache[it.id] = it }
    puts.incrementAndGet()
  }
}
