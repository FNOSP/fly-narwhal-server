<script setup>
import { useI18n } from '../composables/useI18n'

const { t } = useI18n()
</script>
<template>
    <section id="renew" class="renewal" v-reveal>
        <div class="intro">
            <small>01　/　{{ t.renew.eyebrow }}</small>
            <h2>{{ t.renew.headline }}</h2>
            <p>{{ t.renew.lede }}</p>
        </div>
        <div class="pillarset">
            <article v-for="(x, i) in t.renew.pillars" :key="i">
                <b>{{ ['Flutter', 'mpv', 'Glass', '3 OS'][i] }}</b>
                <h3>{{ x.title }}</h3>
                <p>{{ x.desc }}</p>
            </article>
        </div>
    </section>
</template>
