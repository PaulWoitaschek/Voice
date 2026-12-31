import catalog from '../../../../../core/freebooks/src/main/assets/series.json?raw'

export function GET() {
  return new Response(catalog, { headers: { 'Content-Type': 'application/json' } })
}
