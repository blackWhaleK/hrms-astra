import { computed, ref, watch } from 'vue'

export const modelProviderKey = Symbol('modelProvider')

// 选择只在门户实例内共享。身份切换或清空时同步丢弃旧值。
export function useModelProvider(profile) {
  const providers = computed(() => profile.value?.modelProviders ?? [])
  const visible = computed(() => providers.value.length > 1)
  const selected = ref(null)

  function select(providerId) {
    if (providers.value.some(item => item.providerId === providerId)) selected.value = providerId
  }

  watch(profile, current => {
    selected.value = null
    select(current?.defaultModelProvider ?? providers.value[0]?.providerId)
  }, { immediate: true, flush: 'sync' })

  function withProvider(command) {
    // 仅在构建新命令时读取选择，重试沿用原命令的档位和幂等键。
    if (!selected.value || command.kind === 'STEER') return command
    return { ...command, modelProvider: selected.value }
  }

  return { providers, visible, selected, select, withProvider }
}

export function useModelLockNotice(selected, runState) {
  const notice = ref('')
  watch(selected, () => {
    if (runState.value === 'RUNNING' || runState.value === 'PARKED') {
      notice.value = '当前回合已锁定原模型，新选择将在下一回合生效'
    }
  })
  watch(runState, state => {
    if (!state || state === 'IDLE') notice.value = ''
  }, { flush: 'sync' })
  return notice
}
