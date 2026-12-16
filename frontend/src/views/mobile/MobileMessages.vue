<template>
  <div class="m-page calm-m-messages">
    <div class="row" style="margin-bottom: 10px">
      <button class="btn btn-sm btn-ghost" aria-label="返回上一页" @click="goBack">← 返回</button>
      <div>
        <h1 class="m-greet" style="font-size: 20px">站内信</h1>
        <p class="small muted">未读 {{ inbox.unread || 0 }} 条 · 交易类通知不可关闭</p>
      </div>
      <span class="spacer"></span>
      <button class="btn btn-sm btn-ghost" @click="load">刷新</button>
    </div>

    <div v-if="setting.visible" class="m-card" style="margin-bottom: 10px">
      <div class="row">
        <div>
          <b>营销类通知</b>
          <div class="small muted">续费提醒等营销类可关闭；报名、退费、合同仍会发送</div>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-sm" :class="{ 'btn-primary': !setting.marketingEnabled }"
                @click="toggleMarketing">{{ setting.marketingEnabled ? '已开启' : '已关闭' }}</button>
      </div>
    </div>

    <div class="m-list">
      <div v-for="item in inbox.items" :key="item.id" class="m-row" :class="{ unread: !item.read }"
           @click="markRead(item)">
        <div class="meta">
          <b>{{ item.title || item.templateCode }}</b>
          <span>{{ item.content }}</span>
          <span class="small muted">{{ item.createdAt }}</span>
        </div>
        <span v-if="!item.read" class="tag tag-cinnabar">未读</span>
      </div>
      <div v-if="!inbox.items.length" class="empty"><b>暂无站内信</b>系统通知与业务提醒会出现在这里</div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const router = useRouter()
const inbox = reactive({ items: [], unread: 0 })
const setting = reactive({ visible: false, marketingEnabled: true })
const toast = ref('')
const notify = (text) => { toast.value = text; setTimeout(() => (toast.value = ''), 1500) }
// 站内信是二级页：有历史就后退，直接从链接进来则回「我的」
const goBack = () => {
  if (window.history.length > 1) router.back()
  else router.push('/m/more')
}

const load = async () => {
  inbox.items = (await api.msgInbox({ page: 1, size: 50 })).items || []
  inbox.unread = (await api.msgInbox({ page: 1, size: 1 })).unread || 0
  Object.assign(setting, await api.msgInboxSetting({}))
}

const markRead = async (item) => {
  if (item.read) return
  await api.readMsg(item.id)
  item.read = true
  inbox.unread = Math.max(0, inbox.unread - 1)
}

const toggleMarketing = async () => {
  const next = !setting.marketingEnabled
  Object.assign(setting, await api.saveMsgInboxSetting({ marketingEnabled: next }))
  notify(next ? '已开启营销类通知' : '已关闭营销类通知，交易类不受影响')
}

onMounted(load)
</script>
