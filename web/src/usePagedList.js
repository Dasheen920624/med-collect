import { onUnmounted, ref, shallowRef } from 'vue'
import { list } from './api'

export function usePagedList(path, initialSize, error, onResult) {
  const table = shallowRef({ rows: [], total: 0, page: 1, size: initialSize })
  const loading = ref(false)
  const scrollKey = ref(0)
  let applied = {}, size = initialSize, displayedKey, pending

  function load(page = table.value.page) {
    const params = { ...applied, page, size }
    const key = JSON.stringify(params)
    if (pending?.key === key) return pending.result
    pending?.controller.abort()
    const request = { key, controller: new AbortController() }
    pending = request
    loading.value = true
    error.value = ''
    request.result = read(request, params)
    return request.result
  }

  async function read(request, params) {
    const options = { signal: request.controller.signal }
    try {
      let result = await list(path, params, options)
      const lastPage = Math.max(1, Math.ceil(result.total / result.size))
      if (request === pending && result.page > lastPage) {
        params.page = lastPage
        result = result.total ? await list(path, params, options) : { ...result, page: 1 }
      }
      if (request !== pending) return
      const key = JSON.stringify(params)
      const replaced = key !== displayedKey
      if (replaced) scrollKey.value++
      displayedKey = key
      table.value = result
      onResult?.(result, replaced)
    } catch (e) {
      if (request === pending && e.name !== 'AbortError') error.value = e.message
    } finally {
      if (request === pending) {
        pending = null
        loading.value = false
      }
    }
  }

  function search(filters, page = 1) {
    applied = { ...filters }
    return load(page)
  }

  function resize(next) {
    size = next
    return load(1)
  }

  onUnmounted(() => {
    pending?.controller.abort()
    pending = null
  })

  return { table, loading, scrollKey, search, load, resize }
}
