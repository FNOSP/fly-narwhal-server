<script setup>
import { useI18n } from '../composables/useI18n'

const { t } = useI18n()
</script>
<template>
    <section id="features" class="core" v-reveal>
        <div class="intro">
            <small>03　/　{{ t.features.eyebrow }}</small>
            <h2>{{ t.features.headline }}</h2>
            <div class="numbers">
                <div v-for="(s, i) in t.features.stats" :key="i">
                    <b>{{ [3, 7, 2][i] }}</b>
                    {{ s.label }}
                </div>
            </div>
        </div>
        <div class="featureset">
            <article v-for="(x, i) in t.features.items" :key="i">
                <span>{{ String(i + 1).padStart(2, '0') }}</span>
                <div>
                    <h3>{{ x.title }}</h3>
                    <p>{{ x.desc }}</p>
                </div>
            </article>
        </div>
    </section>
</template>
