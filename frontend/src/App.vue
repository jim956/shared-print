<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'

const labels = { loading: '正在连接', queue_idle: '队列空闲 · 设备状态未知', idle: '打印机空闲', printing: '正在打印', offline: '打印机关机 / 离线',
  error: '打印机错误', backend_offline: '后端离线', cups_error: 'CUPS 通信异常', unknown: '状态未知' }
const jobStates = { 3: '等待打印', 4: '已保留', 5: '正在打印', 6: '已暂停', 7: '已取消', 8: '已终止', 9: '已完成' }
const device = ref({ state: 'loading' })
const jobs = ref([])
const queueError = ref('')
const file = ref(null)
const picker = ref(null)
const sending = ref(false)
const hovering = ref(false)
const cancelId = ref(null)
const cancelling = ref(false)
const notice = ref('')
const failed = ref(false)
const lastRead = ref('')
let interval = 5000
let timer
let active = true
let generation = 0
const detail = computed(() => [device.value.message, ...(device.value.reasons ?? []).filter(r => r !== 'none')].filter(Boolean).join(' · '))

async function api(path, options) {
  let response
  try { response = await fetch('./api/' + path, options) }
  catch { throw Object.assign(new Error('无法连接打印服务'), { code: 'backend_offline' }) }
  if (response.status === 204) return
  const data = await response.json().catch(() => ({}))
  if (!response.ok) throw Object.assign(new Error(data.error || '打印服务请求失败'), { code: data.code })
  return data
}

async function refresh() {
  const current = ++generation
  clearTimeout(timer)
  const [status, queue] = await Promise.allSettled([api('status'), api('jobs')])
  if (!active || generation !== current) return
  if (status.status === 'fulfilled') device.value = status.value
  else device.value = { printer: device.value.printer, state: status.reason.code || 'cups_error', message: status.reason.message }
  queueError.value = queue.status === 'rejected' ? queue.reason.message : ''
  if (!queueError.value) jobs.value = queue.value
  lastRead.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  timer = setTimeout(refresh, interval)
}

onMounted(async () => {
  try { const config = await api('config'); if (config.pollMs >= 1000) interval = config.pollMs } catch {}
  if (active) refresh()
})
onUnmounted(() => { active = false; clearTimeout(timer) })

function selectFile(selected) {
  if (sending.value || !selected) return
  file.value = selected
  notice.value = ''
}
async function submit() {
  if (!file.value || sending.value) return
  sending.value = true
  notice.value = ''
  const body = new FormData()
  body.append('file', file.value)
  try {
    const job = await api('jobs', { method: 'POST', body })
    file.value = null
    picker.value.value = ''
    notice.value = '已加入打印队列，任务 #' + job.id
    failed.value = false
  } catch (e) { notice.value = e.message + '。再次提交前请检查队列。'; failed.value = true }
  finally { sending.value = false; refresh() }
}
async function cancel(id) {
  if (cancelling.value) return
  cancelling.value = true
  try {
    await api('jobs/' + id, { method: 'DELETE' })
    notice.value = '已取消任务 #' + id
    failed.value = false
  } catch (e) { notice.value = e.message; failed.value = true }
  finally { cancelling.value = false; cancelId.value = null; refresh() }
}
</script>

<template>
  <header><div class="bar"><span class="mark" aria-hidden="true">▤</span><strong>共享打印台</strong></div></header>
  <main>
    <div class="intro"><h1>打印工作台</h1><span class="clock">上次检查 {{ lastRead || '—' }}</span></div>
    <section class="status" aria-label="打印机状态">
      <div><div class="caption">打印机状态</div><h2 aria-live="polite"><i :class="device.state"></i>{{ labels[device.state] }}</h2>
        <p v-if="detail">{{ detail }}</p></div><code v-if="device.printer">{{ device.printer }}</code>
    </section>
    <div class="panels">
      <section class="panel"><h2>上传文件</h2>
        <form @submit.prevent="submit">
          <label class="drop" :class="{ hovering }" @dragover.prevent="hovering = true" @dragleave="hovering = false"
            @drop.prevent="hovering = false; selectFile($event.dataTransfer.files[0])">
            <input ref="picker" type="file" accept=".pdf,.png,.jpg,.jpeg" :disabled="sending" @change="selectFile($event.target.files[0])">
            <span class="upload-icon" aria-hidden="true">↑</span>
            <strong>{{ file?.name || '选择或拖入文件' }}</strong>
            <small>{{ file ? Math.ceil(file.size / 1024) + ' KB · 点击重新选择' : 'PDF、JPEG 或 PNG' }}</small>
          </label>
          <button class="primary" :disabled="sending || !file">{{ sending ? '正在提交…' : '加入打印队列' }}</button>
        </form>
      </section>
      <section class="panel queue"><div class="row"><h2>打印队列</h2><button class="link" @click="refresh">刷新</button></div>
        <p v-if="queueError" role="status">队列读取失败：{{ queueError }}</p>
        <p v-else-if="!lastRead">正在读取队列…</p>
        <div v-else-if="!jobs.length" class="empty"><span aria-hidden="true">≡</span>暂无排队任务</div>
        <ul v-else><li v-for="job in jobs" :key="job.id"><div class="job"><strong>{{ job.title }}</strong>
          <small>#{{ job.id }} · {{ jobStates[job.state] || '状态未知' }}</small></div>
          <div v-if="cancelId === job.id" class="actions"><button :disabled="cancelling" @click="cancel(job.id)">确认取消</button>
            <button :disabled="cancelling" @click="cancelId = null">返回</button></div>
          <button v-else :disabled="cancelling" @click="cancelId = job.id">取消</button></li></ul>
      </section>
    </div>
    <p class="notice" :class="{ failed }" role="status">{{ notice }}</p>
  </main>
</template>
