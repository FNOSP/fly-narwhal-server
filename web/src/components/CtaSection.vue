<script setup>
import { useI18n } from '../composables/useI18n'

const { t } = useI18n()
defineEmits(['download', 'auth'])
</script>
<template>
    <section id="cta" class="end" v-reveal>
        <small>{{ t.cta.kicker }}</small>
        <h2>{{ t.cta.headline }}</h2>
        <p>{{ t.cta.lede }}</p>
        <div class="actions">
            <button @click="$emit('download')">↓　{{ t.cta.download }}</button>
            <button @click="$emit('auth')">{{ t.cta.getAuthCode }}</button>
        </div>
        <div class="links">
            <a href="https://github.com/FNOSP/FlyNarwhal">{{ t.cta.repoClient }}</a>
            <a href="https://github.com/FNOSP/fly-narwhal-server">{{ t.cta.repoServer }}</a>
            <a href="https://github.com/FNOSP/FlyNarwhal/releases">{{ t.cta.allReleases }}</a>
        </div>
    </section>
</template>
