<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from '../composables/useI18n'
import {
    DIRECT_PROXY,
    PRESET_PROXIES,
    isDirectProxy,
    normalizeProxyUrl,
} from '../lib/downloadProxy'

const props = defineProps({
    // 当前生效的规范化代理地址（来自 useRelease 共享状态）；空串 = 不使用代理。
    modelValue: { type: String, required: true },
})
const emit = defineEmits(['update:modelValue'])

const { t } = useI18n()

const open = ref(false)
const root = ref(null)
const trigger = ref(null)
const menuRef = ref(null)
const input = ref(null)
// 菜单用 fixed 定位脱离 .console 的 overflow: hidden 裁剪，坐标实时取自触发器。
const menuStyle = ref({})

const isPreset = (value) => PRESET_PROXIES.includes(value)
// 用户在下拉里点了「自定义」，正在输入（尚未提交出合法地址）时也保持自定义
// 模式，输入框不回弹；已生效的代理仍是 modelValue，下载链接不受影响。
const customMode = ref(!isPreset(props.modelValue) && !isDirectProxy(props.modelValue))
const draft = ref(isPreset(props.modelValue) || isDirectProxy(props.modelValue) ? '' : props.modelValue)
const customError = ref('')

function updateMenuPosition() {
    const el = trigger.value
    if (!el) return
    const rect = el.getBoundingClientRect()
    const below = window.innerHeight - rect.bottom
    // 下方放不下时翻到触发器上面，避免菜单跑出视口。
    const estimated = 260
    const openUp = below < estimated && rect.top > below
    menuStyle.value = openUp
        ? { left: `${rect.left}px`, bottom: `${window.innerHeight - rect.top + 8}px` }
        : { left: `${rect.left}px`, top: `${rect.bottom + 8}px` }
}

async function toggleMenu() {
    open.value = !open.value
    if (open.value) {
        updateMenuPosition()
        await nextTick()
        updateMenuPosition()
    }
}

function pickPreset(url) {
    open.value = false
    customMode.value = false
    customError.value = ''
    emit('update:modelValue', url)
}

function pickDirect() {
    open.value = false
    customMode.value = false
    customError.value = ''
    draft.value = ''
    emit('update:modelValue', DIRECT_PROXY)
}

function pickCustom() {
    // 收起菜单，让用户直接在下方输入框里填写。
    open.value = false
    customMode.value = true
    customError.value = ''
    if (isPreset(props.modelValue) || isDirectProxy(props.modelValue)) draft.value = ''
    queueMicrotask(() => input.value?.focus())
}

function commitCustom() {
    const normalized = normalizeProxyUrl(draft.value)
    if (!normalized) {
        customError.value = t.value.download.proxyInvalidUrl
        return
    }
    customError.value = ''
    // 规范化结果回填到输入框，便于用户看到最终生效的地址。
    draft.value = normalized
    if (normalized !== props.modelValue) emit('update:modelValue', normalized)
}

function onDocumentPointerDown(event) {
    if (!open.value) return
    const hitTrigger = trigger.value && trigger.value.contains(event.target)
    const hitMenu = menuRef.value && menuRef.value.contains(event.target)
    if (!hitTrigger && !hitMenu) open.value = false
}

function onKeydown(event) {
    if (event.key === 'Escape') open.value = false
}

function onViewportChange() {
    if (open.value) updateMenuPosition()
}

// 外部（例如别处写入 localStorage / 预设变更）改了生效代理时同步界面。
watch(
    () => props.modelValue,
    (value) => {
        if (isPreset(value) || isDirectProxy(value)) {
            if (customMode.value) {
                customMode.value = false
                customError.value = ''
                draft.value = ''
            }
            return
        }
        customMode.value = true
        if (draft.value !== value) draft.value = value
    },
)

onMounted(() => {
    document.addEventListener('pointerdown', onDocumentPointerDown)
    document.addEventListener('keydown', onKeydown)
    window.addEventListener('scroll', onViewportChange, { passive: true, capture: true })
    window.addEventListener('resize', onViewportChange)
})

onBeforeUnmount(() => {
    document.removeEventListener('pointerdown', onDocumentPointerDown)
    document.removeEventListener('keydown', onKeydown)
    window.removeEventListener('scroll', onViewportChange, { capture: true })
    window.removeEventListener('resize', onViewportChange)
})

const triggerLabel = computed(() => {
    if (customMode.value) return t.value.download.proxyCustom
    if (isDirectProxy(props.modelValue)) return t.value.download.proxyDirect
    return props.modelValue
})
</script><template>
    <div ref="root" class="proxy-pick" :class="{ 'is-custom': customMode }">
        <span class="proxy-pick__label">{{ t.download.proxyLabel }}</span>
        <div class="proxy-pick__control">
            <button
                ref="trigger"
                type="button"
                class="proxy-pick__trigger"
                :aria-label="t.download.proxyLabel"
                :title="triggerLabel"
                aria-haspopup="menu"
                :aria-expanded="open"
                @click="toggleMenu"
            >
                <span class="proxy-pick__value">{{ triggerLabel }}</span>
                <svg class="proxy-pick__chevron" viewBox="0 0 24 24" width="14" height="14" fill="none"
                    stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"
                    aria-hidden="true">
                    <path d="M6 9l6 6 6-6" />
                </svg>
            </button>

            <Teleport to="body">
                <Transition name="proxy-pop">
                    <div v-if="open" ref="menuRef" class="proxy-menu" role="menu" :aria-label="t.download.proxyLabel"
                        :style="menuStyle">
                        <button
                            type="button"
                            role="menuitemradio"
                            :aria-checked="!customMode && isDirectProxy(modelValue)"
                            class="proxy-menu__item"
                            :class="{ 'is-active': !customMode && isDirectProxy(modelValue) }"
                            @click="pickDirect"
                        >
                            <span class="proxy-menu__label">{{ t.download.proxyDirect }}</span>
                            <svg v-if="!customMode && isDirectProxy(modelValue)" class="proxy-menu__check"
                                viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor"
                                stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                                <path d="m5 12.5 4.5 4.5L19 7" />
                            </svg>
                        </button>
                        <div class="proxy-menu__sep" role="separator"></div>
                        <button
                            v-for="url in PRESET_PROXIES"
                            :key="url"
                            type="button"
                            role="menuitemradio"
                            :aria-checked="!customMode && modelValue === url"
                            class="proxy-menu__item"
                            :class="{ 'is-active': !customMode && modelValue === url }"
                            @click="pickPreset(url)"
                        >
                            <span class="proxy-menu__label">{{ url }}</span>
                            <svg v-if="!customMode && modelValue === url" class="proxy-menu__check" viewBox="0 0 24 24"
                                width="15" height="15" fill="none" stroke="currentColor" stroke-width="2.2"
                                stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                                <path d="m5 12.5 4.5 4.5L19 7" />
                            </svg>
                        </button>
                        <div class="proxy-menu__sep" role="separator"></div>
                        <button
                            type="button"
                            role="menuitemradio"
                            :aria-checked="customMode"
                            class="proxy-menu__item"
                            :class="{ 'is-active': customMode }"
                            @click="pickCustom"
                        >
                            <span class="proxy-menu__label">{{ t.download.proxyCustom }}</span>
                            <svg v-if="customMode" class="proxy-menu__check" viewBox="0 0 24 24" width="15" height="15"
                                fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"
                                stroke-linejoin="round" aria-hidden="true">
                                <path d="m5 12.5 4.5 4.5L19 7" />
                            </svg>
                        </button>
                    </div>
                </Transition>
            </Teleport>
        </div>

        <div v-if="customMode" class="proxy-pick__custom">
            <input
                ref="input"
                v-model="draft"
                type="url"
                class="proxy-pick__input"
                :class="{ 'is-invalid': !!customError }"
                :placeholder="t.download.proxyPlaceholder"
                :aria-label="t.download.proxyPlaceholder"
                :aria-invalid="!!customError"
                spellcheck="false"
                autocomplete="off"
                @input="customError = ''"
                @keydown.enter.prevent="commitCustom"
                @blur="draft && commitCustom()"
            />
            <p v-if="customError" class="proxy-pick__error" role="alert">{{ customError }}</p>
        </div>
    </div>
</template>

<style scoped>
.proxy-pick {
    display: flex;
    align-items: center;
    gap: 10px;
    flex-wrap: wrap;
    margin-bottom: 16px;
}

.proxy-pick__label {
    font-size: 12.5px;
    font-weight: 650;
    letter-spacing: 0.02em;
    color: var(--ink-muted);
    white-space: nowrap;
}

.proxy-pick__control {
    position: relative;
}

.proxy-pick__trigger {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    max-width: 320px;
    padding: 8px 14px;
    border-radius: 999px;
    background: var(--bg);
    border: 1px solid var(--hairline);
    color: var(--ink-soft);
    font-size: 13.5px;
    font-weight: 600;
    transition: border-color 0.25s var(--ease), color 0.25s var(--ease),
        background-color 0.25s var(--ease);
}

.proxy-pick__trigger:hover {
    color: var(--ink);
    border-color: var(--hairline-strong);
}

.proxy-pick__value {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
}

.proxy-pick__chevron {
    flex-shrink: 0;
    transition: transform 0.25s var(--ease);
}

.proxy-pick__trigger[aria-expanded='true'] .proxy-pick__chevron {
    transform: rotate(180deg);
}

.proxy-menu {
    position: fixed;
    z-index: 60;
    min-width: 260px;
    max-width: min(360px, 80vw);
    padding: 5px;
    border-radius: var(--radius-sm);
    background: var(--surface);
    border: 1px solid var(--hairline);
    box-shadow: var(--shadow-md);
}

.proxy-pop-enter-active,
.proxy-pop-leave-active {
    transition: opacity 0.16s var(--ease), transform 0.16s var(--ease);
}

.proxy-pop-enter-from,
.proxy-pop-leave-to {
    opacity: 0;
    transform: translateY(-4px) scale(0.98);
}

.proxy-menu__item {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    width: 100%;
    padding: 8px 10px;
    border-radius: 8px;
    font-size: 13px;
    font-weight: 500;
    color: var(--ink-soft);
    text-align: left;
    white-space: nowrap;
    transition: background-color 0.18s var(--ease), color 0.18s var(--ease);
}

.proxy-menu__item:hover {
    background: var(--field);
    color: var(--ink);
}

.proxy-menu__item.is-active {
    color: var(--brand);
}

.proxy-menu__label {
    overflow: hidden;
    text-overflow: ellipsis;
}

.proxy-menu__check {
    flex-shrink: 0;
}

.proxy-menu__sep {
    height: 1px;
    margin: 4px 6px;
    background: var(--hairline);
}

.proxy-pick__custom {
    flex-basis: 100%;
}

.proxy-pick__input {
    width: 100%;
    padding: 10px 12px;
    border-radius: var(--radius-sm);
    border: 1px solid var(--hairline);
    background: var(--input-bg);
    color: var(--ink);
    font-size: 13.5px;
    outline: none;
    transition: border-color 0.25s var(--ease);
}

.proxy-pick__input:focus {
    border-color: var(--accent);
}

.proxy-pick__input.is-invalid {
    border-color: var(--danger);
}

.proxy-pick__error {
    margin-top: 6px;
    font-size: 12.5px;
    color: var(--danger);
}

@media (prefers-reduced-motion: reduce) {
    .proxy-pop-enter-active,
    .proxy-pop-leave-active {
        transition: none;
    }
}
</style>
