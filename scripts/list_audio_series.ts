// product: Print candidates for review. Only hand-picked series go into audio_series.tsv.
type Chart = { feed: { entry: { id: { attributes: { 'im:id': string } } }[] } }
type Podcast = { collectionName: string; artistName: string; feedUrl?: string }

async function read<T>(url: string): Promise<T> {
  const response = await fetch(url)
  if (!response.ok) throw new Error(`HTTP ${response.status} for ${url}`)
  return (await response.json()) as T
}

for (const country of ['de', 'us']) {
  const chart = await read<Chart>(`https://itunes.apple.com/${country}/rss/toppodcasts/limit=100/genre=1483/json`)
  const ids = chart.feed.entry.map(entry => entry.id.attributes['im:id'])
  const { results } = await read<{ results: Podcast[] }>(
    `https://itunes.apple.com/lookup?country=${country}&id=${ids.join(',')}`,
  )
  for (const { collectionName, artistName, feedUrl } of results) {
    if (feedUrl) console.log([country, collectionName, artistName, feedUrl].join('\t'))
  }
}
