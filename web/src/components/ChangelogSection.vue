<script setup>
import { useI18n } from '../composables/useI18n'
import { computed, ref, watch } from 'vue'
import ChannelSwitch from './ChannelSwitch.vue'
import ChangelogText from './ChangelogText.vue'
import { useChangelog } from '../composables/useChangelog'

const { t } = useI18n()
const { channel, setChannel, loading, error, latest, history, changelogUrl } = useChangelog()
const pick = ref(0)
const editions = computed(() => {
    const current = latest.value
    if (!current) return []
    return [current, ...history.value.filter((item) => item.version !== current.version)].slice(0, 5)
})
const edition = computed(() => editions.value[pick.value] || latest.value)
watch(channel, () => {
    pick.value = 0
})
</script>
<template>
    <section id="changelog" class="release" v-reveal>
        <div class="issue">
            <div class="issuebar">
                <h2>{{ t.changelog.eyebrow }}</h2>
                <ChannelSwitch :model-value="channel" @update:model-value="setChannel" />
            </div>
            <p>{{ t.changelog.lede }}</p>
            <nav v-if="!loading && !error" class="versions">
                <button v-for="(e, i) in editions" :key="e.version" :aria-pressed="pick === i" @click="pick = i">
                    <time>{{ e.date }}</time>
                    <b>v{{ e.version }}</b>
                    <span>{{ i === pick ? '●' : '○' }}</span>
                </button>
            </nav>
            <a href="#/timeline">{{ t.changelog.allVersions }} ↗</a>
        </div>
        <div class="notes" aria-live="polite" :key="channel + pick">
            <p v-if="loading">{{ t.changelog.loadingAria }}</p>
            <a v-else-if="error || !edition" :href="changelogUrl">{{ t.changelog.gotoGithub }} ↗</a>
            <template v-else-if="edition">
                <header>
                    <h3>v{{ edition.version }}</h3>
                    <span>{{ edition.date }}</span>
                </header>
                <article v-for="cat in edition.categories" :key="cat.name">
                    <small>{{ t.changelog.categories[cat.name] || cat.name }}</small>
                    <ul>
                        <li v-for="(x, index) in cat.items" :key="index">
                            <strong v-if="x.title.length">
                                <ChangelogText :nodes="x.title" />
                                　
                            </strong>
                            <ChangelogText :nodes="x.desc" />
                        </li>
                    </ul>
                </article>
            </template>
        </div>
    </section>
</template>
