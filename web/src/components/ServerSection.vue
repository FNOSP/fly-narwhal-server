<script setup>
import { useI18n } from '../composables/useI18n'

const { t } = useI18n()
</script>
<template>
    <section id="server" class="engine" v-reveal>
        <div>
            <small>10　/　{{ t.server.eyebrow }}</small>
            <h2>{{ t.server.h2 }}</h2>
            <p>{{ t.server.lede }}</p>
        </div>
        <div class="steps">
            <article v-for="x in t.server.milestones" :key="x.label">
                <small>{{ x.label }}</small>
                <b>{{ x.value }}</b>
                <p>{{ x.note }}</p>
            </article>
        </div>
        <div class="measures">
            <article v-for="x in t.server.measures" :key="x.title">
                <h3>{{ x.title }}</h3>
                <p>{{ x.desc }}</p>
            </article>
        </div>
        <p class="fine">{{ t.server.footnote }}</p>
    </section>
</template>
