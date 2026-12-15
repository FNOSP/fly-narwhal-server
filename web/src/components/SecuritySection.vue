<script setup>
import { useI18n } from '../composables/useI18n'

const { t } = useI18n()
</script>
<template>
    <section id="security" v-reveal>
        <div class="protection">
            <small>09　/　{{ t.security.eyebrow }}</small>
            <h2>
                {{ t.security.titleLine1 }}
                <br />
                {{ t.security.titleLine2 }}
            </h2>
            <p>{{ t.security.lede }}</p>
            <div class="signal" aria-hidden="true">
                <div class="glyphs">
                    <strong>••••••</strong>
                    <span>{{ t.security.password }}</span>
                </div>
                <i></i>
                <svg viewBox="0 0 84 84">
                    <circle cx="42" cy="42" r="40" stroke-opacity=".32" />
                    <circle cx="42" cy="42" r="35" stroke-dasharray="1 5" />
                    <path class="shackle" d="M32 38v-7a10 10 0 0120 0v7" />
                    <rect x="27" y="38" width="30" height="23" rx="5" />
                    <path d="M36 49l4 4 8-8" />
                </svg>
                <i></i>
                <div class="glyphs sealed">
                    <strong>7C 9A E2</strong>
                    <span>{{ t.security.storage }}</span>
                </div>
            </div>
        </div>
        <div class="process">
            <article v-for="(x, i) in t.security.steps" :key="i">
                <b>0{{ i + 1 }}</b>
                <div>
                    <h3>{{ x.title }}</h3>
                    <p>{{ x.desc }}</p>
                </div>
            </article>
            <div class="specs">
                <b v-for="g in t.security.guards" :key="g">{{ g }}</b>
            </div>
        </div>
    </section>
</template>
