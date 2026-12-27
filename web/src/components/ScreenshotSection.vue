<script setup>
import MacFrame from './MacFrame.vue'
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { useI18n } from '../composables/useI18n'
import rhone from '../assets/img/themes/rhone.webp'
import veryPeri from '../assets/img/themes/veryPeri.webp'
import waterLilies from '../assets/img/themes/waterLilies.webp'
import almondBlossom from '../assets/img/themes/almondBlossom.webp'
import impressionSunrise from '../assets/img/themes/impressionSunrise.webp'
import morandiRose from '../assets/img/themes/morandiRose.webp'
import morandiSage from '../assets/img/themes/morandiSage.webp'
import candyGradMint from '../assets/img/themes/candyGradMint.webp'
import candyGradCoral from '../assets/img/themes/candyGradCoral.webp'
import orientalRouge from '../assets/img/themes/orientalRouge.webp'
import orientalIndigo from '../assets/img/themes/orientalIndigo.webp'
import jade from '../assets/img/themes/jade.webp'
import velvet from '../assets/img/themes/velvet.webp'
import starryNight from '../assets/img/themes/starryNight.webp'

const { t } = useI18n()
const copy = computed(() => t.value.screenshots)
const scenes = [
    { key: 'rhone', src: rhone, dot: '#edcc73' },
    { key: 'veryPeri', src: veryPeri, dot: '#8c93e4' },
    { key: 'waterLilies', src: waterLilies, dot: '#708f90' },
    { key: 'almondBlossom', src: almondBlossom, dot: '#85d3cb' },
    { key: 'impressionSunrise', src: impressionSunrise, dot: '#ff8666' },
    { key: 'morandiRose', src: morandiRose, dot: '#c9959c' },
    { key: 'morandiSage', src: morandiSage, dot: '#95af98' },
    { key: 'candyGradMint', src: candyGradMint, dot: '#3fecc4' },
    { key: 'candyGradCoral', src: candyGradCoral, dot: '#ff86a8' },
    { key: 'orientalRouge', src: orientalRouge, dot: '#cd334e' },
    { key: 'orientalIndigo', src: orientalIndigo, dot: '#34517c' },
    { key: 'jade', src: jade, dot: '#388567' },
    { key: 'velvet', src: velvet, dot: '#d43c61' },
    { key: 'starryNight', src: starryNight, dot: '#f0cd5e' },
]
const root = ref(),
    strip = ref(),
    active = ref(0),
    old = ref(-1)
const reduced = matchMedia('(prefers-reduced-motion: reduce)')
const playing = ref(!reduced.matches),
    count = scenes.length
const title = computed(() => copy.value.themes[scenes[active.value].key])
const two = (n) => String(n).padStart(2, '0')
const duration = 4000,
    travel = 620
let elapsed = 0,
    shift = travel,
    turn = 0,
    dir = 1,
    last = null,
    raf,
    visible = false,
    io
// One clock drives both moving frames, the light beam and the reels.
function paint() {
    const style = root.value.style
    const p = Math.min(1, shift / travel),
        ease = p * p * (3 - 2 * p)
    const pulse = Math.sin(Math.PI * p)
    style.setProperty('--move', `${dir * (1 - ease) * 101}%`)
    style.setProperty('--exit', `${-dir * ease * 101}%`)
    style.setProperty('--turn', `${turn}deg`)
    style.setProperty('--lamp', 1 - 0.78 * pulse)
    style.setProperty('--gate', 1 - 0.56 * pulse)
    style.setProperty('--feed', `${dir * 12 * (1 - ease)}px`)
    style.setProperty('--progress', elapsed / duration)
    if (p === 1) old.value = -1
}
function select(i, manual = true, direction = 0) {
    if (manual) playing.value = false
    const target = (i + count) % count
    if (target !== active.value) {
        dir = direction || Math.sign(target - active.value)
        old.value = active.value
        active.value = target
        shift = reduced.matches ? travel : 0
        elapsed = 0
        nextTick(() => {
            const el = strip.value
            if (!el) return
            const cell = el.children[target]
            el.scrollTo({
                left: cell.offsetLeft - (el.clientWidth - cell.offsetWidth) / 2,
                behavior: reduced.matches ? 'instant' : 'smooth',
            })
        })
    }
    paint()
    if (manual) schedule()
}
function tick(now) {
    const dt = last === null ? 0 : Math.max(0, Math.min(100, now - last))
    last = now
    if (playing.value) elapsed += dt
    if (elapsed >= duration) {
        const carry = elapsed - duration
        select(active.value + 1, false, 1)
        elapsed = carry
    }
    if (!reduced.matches) {
        turn += dt * (shift < travel ? 0.17 * dir : 0.018)
        shift += dt
    }
    paint()
    if (playing.value || shift < travel) raf = requestAnimationFrame(tick)
}
function schedule() {
    cancelAnimationFrame(raf)
    last = null
    if (visible && !document.hidden && (playing.value || shift < travel)) raf = requestAnimationFrame(tick)
}
function toggle() {
    playing.value = !playing.value
    schedule()
}
function motion() {
    if (reduced.matches) {
        playing.value = false
        shift = travel
        paint()
    }
    schedule()
}
function key(e) {
    if (!['ArrowLeft', 'ArrowRight'].includes(e.key)) return
    e.preventDefault()
    const d = e.key === 'ArrowLeft' ? -1 : 1
    select(active.value + d, true, d)
    strip.value.children[active.value].focus({ preventScroll: true })
}
onMounted(() => {
    paint()
    io = new IntersectionObserver(
        ([e]) => {
            visible = e.intersectionRatio >= 0.25
            schedule()
        },
        { threshold: [0, 0.25] },
    )
    io.observe(root.value)
    document.addEventListener('visibilitychange', schedule)
    reduced.addEventListener('change', motion)
})
onBeforeUnmount(() => {
    io.disconnect()
    cancelAnimationFrame(raf)
    document.removeEventListener('visibilitychange', schedule)
    reduced.removeEventListener('change', motion)
})
</script>
<template>
    <section
        id="screenshots"
        ref="root"
        :aria-label="copy.eyebrow"
        :style="{ '--tint': scenes[active].dot }"
        @keydown="key"
    >
        <div class="house">
            <div class="booth">
                <div class="screen">
                    <MacFrame v-if="old >= 0" class="outgoing" :src="scenes[old].src" />
                    <MacFrame class="incoming" :src="scenes[active].src" :alt="copy.home + ' · ' + title.name" />
                </div>
                <div class="machine" aria-hidden="true">
                    <div class="beam"></div>
                    <svg viewBox="0 0 218 160" fill="none">
                        <defs>
                            <linearGradient id="steel" x2=".3" y2="1">
                                <stop stop-color="#b2bebf" />
                                <stop offset=".45" stop-color="#657276" />
                                <stop offset="1" stop-color="#273036" />
                            </linearGradient>
                            <linearGradient id="box" x2="0" y2="1">
                                <stop stop-color="#465154" />
                                <stop offset="1" stop-color="#171f24" />
                            </linearGradient>
                            <g id="spool">
                                <circle r="35" fill="#11171a" stroke="url(#steel)" stroke-width="2" />
                                <circle r="31" fill="url(#steel)" />
                                <circle
                                    v-for="n in 6"
                                    :transform="`rotate(${n * 60})`"
                                    cy="-20"
                                    r="8.4"
                                    fill="#11171a"
                                />
                                <circle r="7" fill="#172126" stroke="#cbd6d1" />
                                <circle r="2" fill="#c9d2cd" />
                            </g>
                        </defs>
                        <path d="M49 54L72 92H162L179 45" stroke="#717c7a" stroke-width="4" />
                        <g transform="translate(78 40)"><use href="#spool" class="wheel" /></g>
                        <g transform="translate(157 40)"><use href="#spool" class="wheel" /></g>
                        <path d="M74 133L66 151M154 133L162 151" stroke="#677577" stroke-width="9" />
                        <rect
                            x="42"
                            y="73"
                            width="147"
                            height="65"
                            rx="12"
                            fill="url(#box)"
                            stroke="url(#steel)"
                            stroke-width="2"
                        />
                        <path d="M46 96H28L10 87V125L28 116H46Z" fill="#344044" stroke="#81918f" />
                        <rect x="5" y="87" width="10" height="38" rx="3" fill="url(#steel)" />
                        <rect x="3" y="89" width="4" height="34" rx="2" fill="#fffde3" class="bulb" />
                        <g stroke="#0a1014" stroke-width="3" stroke-linecap="round">
                            <path v-for="n in 6" :d="`M${59 + n * 6} 94v23`" />
                        </g>
                        <rect x="115" y="89" width="54" height="33" rx="5" fill="#0c1417" />
                        <text
                            x="142"
                            y="112"
                            fill="#d6fc75"
                            font-size="19"
                            font-family="monospace"
                            text-anchor="middle"
                        >
                            {{ two(active + 1) }}
                        </text>
                        <path d="M48 152H184" stroke="#465256" stroke-width="5" stroke-linecap="round" />
                    </svg>
                </div>
                <div class="readout">
                    <div class="counter">{{ copy.eyebrow }}　{{ two(active + 1) }} / {{ count }}</div>
                    <h2 :class="{ long: title.name.length > 10 }">{{ title.name }}</h2>
                    <p>{{ title.line }}</p>
                    <div class="transport">
                        <button :aria-label="copy.prevFrame" @click="select(active - 1, true, -1)">
                            <svg viewBox="0 0 24 24"><path d="M5 5h2v14H5zM19 5v14L8 12z" /></svg>
                        </button>
                        <button class="run" @click="toggle" :aria-label="playing ? copy.pause : copy.play">
                            <svg viewBox="0 0 24 24">
                                <path :d="playing ? 'M6 4h4v16H6zM14 4h4v16h-4z' : 'M6 3l15 9-15 9z'" />
                            </svg>
                            {{ playing ? copy.pause : copy.play }}
                        </button>
                        <button :aria-label="copy.nextFrame" @click="select(active + 1, true, 1)">
                            <svg viewBox="0 0 24 24"><path d="M17 5h2v14h-2zM5 5v14l11-7z" /></svg>
                        </button>
                    </div>
                </div>
            </div>
            <div ref="strip" class="stock" role="group" :aria-label="copy.eyebrow">
                <button
                    v-for="(s, i) in scenes"
                    :key="s.key"
                    :aria-pressed="i === active"
                    :title="copy.themes[s.key].name"
                    :aria-label="copy.themes[s.key].name"
                    @click="select(i)"
                >
                    <MacFrame :src="s.src" />
                    <span>
                        <i :style="{ background: s.dot }"></i>
                        {{ two(i + 1) }}
                    </span>
                </button>
            </div>
        </div>
    </section>
</template>
<style scoped>
#screenshots {
    width: 100%;
    isolation: isolate;
    position: relative;
    --lime: #d6fc75;
    --lamp: 1;
    --gate: 1;
    --move: 0%;
    --progress: 0;
    padding: clamp(32px, 4vw, 68px) 0;
    color: #eef4f4;
    background: #0b1014;
    overflow: hidden;
}
#screenshots:before {
    content: '';
    position: absolute;
    inset: 0;
    z-index: -1;
    background: radial-gradient(ellipse at 38% 45%, var(--tint), transparent 65%);
    opacity: 0.23;
}
.house {
    width: min(90%, 1390px, 181svh);
    margin: auto;
}
.booth {
    display: grid;
    position: relative;
    grid-template-columns: 61% 27%;
    justify-content: space-between;
    grid-template-rows: 43% 57%;
    align-items: center;
    container-type: inline-size;
}
.screen {
    grid-row: 1/3;
    aspect-ratio: 1840/1172;
    position: relative;
    overflow: hidden;
    background: #090c10;
    border-radius: 1.2cqw;
    box-shadow:
        0 0 0 1px #ffffff45,
        0 2cqw 4cqw -2cqw #000b;
    z-index: 2;
    filter: brightness(var(--gate));
}
.screen .mac-frame {
    position: absolute;
    inset: 0;
    height: 100%;
}
.incoming {
    transform: translateY(var(--move));
}
.outgoing {
    transform: translateY(var(--exit));
}
.machine {
    width: 15cqw;
    position: relative;
    align-self: end;
    margin: 0 0 1.6cqw 4cqw;
}
.machine svg {
    width: 100%;
    display: block;
    position: relative;
    filter: drop-shadow(0 8px 10px #0006);
}
.wheel {
    transform: rotate(var(--turn));
}
.bulb {
    filter: drop-shadow(0 0 5px white);
}
.beam {
    position: absolute;
    width: 16.55cqw;
    right: 97%;
    height: 37cqw;
    top: -3.3cqw;
    opacity: var(--lamp);
    background: linear-gradient(90deg, color-mix(in srgb, var(--tint) 17%, transparent), #fffed750 80%, #fffde7bd);
    clip-path: polygon(0 0, 100% 25.5%, 100% 31.5%, 0 100%);
    mask-image: linear-gradient(90deg, #0005, #000);
}
.readout {
    align-self: start;
    padding-top: 1cqw;
}
.counter {
    color: var(--lime);
    font:
        600 clamp(12px, 1.1cqw, 16px) ui-monospace,
        monospace;
    letter-spacing: 0.07em;
}
.readout h2 {
    font-size: 4.4cqw;
    line-height: 1.12;
    margin: 1cqw 0;
}
.readout h2.long {
    font-size: 2.6cqw;
}
.readout p {
    color: #c2ccce;
    font-size: clamp(14px, 1.34cqw, 20px);
    margin: 0;
    line-height: 1.5;
}
.transport {
    display: flex;
    gap: 0.6cqw;
    margin-top: 1.7cqw;
    align-items: center;
}
.transport button {
    display: flex;
    align-items: center;
    justify-content: center;
    min-width: 44px;
    min-height: 44px;
    border: 1px solid #ffffff3b;
    border-radius: 50px;
    color: white;
}
.transport svg {
    width: 18px;
    fill: currentColor;
}
.transport .run {
    padding: 0 1.25cqw;
    gap: 6px;
    font-size: clamp(13px, 1.13cqw, 17px);
    font-weight: 650;
    color: #101915;
    background: var(--lime);
    border: none;
    position: relative;
    overflow: hidden;
}
.run:after {
    content: '';
    position: absolute;
    bottom: 0;
    left: 0;
    height: 4px;
    width: 100%;
    background: #618718;
    transform-origin: left;
    transform: scaleX(var(--progress));
}
.transport button:hover {
    transform: translateY(-2px);
    border-color: var(--lime);
}
.stock::-webkit-scrollbar {
    display: none;
}
.stock {
    display: flex;
    overflow-x: auto;
    position: relative;
    gap: 5px;
    background: #151c20;
    padding: 16px 6px;
    margin-top: clamp(26px, 3.3vw, 52px);
    border-block: 1px solid #ffffff26;
    scrollbar-width: none;
    scrollbar-color: #77838a #151c20;
    background-image:
        repeating-linear-gradient(90deg, #788183 0 9px, transparent 9px 18px),
        repeating-linear-gradient(90deg, #788183 0 9px, transparent 9px 18px);
    background-size: 100% 5px;
    background-repeat: no-repeat;
    background-position:
        var(--feed, 0px) 5px,
        var(--feed, 0px) calc(100% - 5px);
}
.stock button {
    position: relative;
    flex: 1 0 64px;
    border: 2px solid transparent;
    border-radius: 4px;
    overflow: hidden;
    opacity: 0.72;
    min-height: 44px;
}
.stock .mac-frame {
    min-height: 44px;
}
.stock span {
    position: absolute;
    bottom: 0;
    left: 0;
    display: flex;
    align-items: center;
    gap: 4px;
    padding: 3px 6px;
    background: #080e13dd;
    color: #fff;
    font: 600 11px monospace;
    border-radius: 0 5px 0 0;
}
.stock i {
    width: 9px;
    height: 9px;
    border-radius: 50%;
}
.stock button:is(:hover, :focus-visible, [aria-pressed='true']) {
    opacity: 1;
    border-color: var(--lime);
}
.stock button[aria-pressed='true'] span {
    background: var(--lime);
    color: #131c18;
}
.stock button:focus-visible {
    outline-offset: 0;
}
@media (max-width: 1000px) {
    .house {
        width: 92%;
    }
    .booth {
        grid-template-columns: 56% 32%;
        grid-template-rows: 40% 60%;
    }
    .machine {
        width: 14cqw;
        margin-left: 1cqw;
    }
    .beam {
        width: 13.6cqw;
        height: 34cqw;
        top: -1.6cqw;
        clip-path: polygon(0 0, 100% 21%, 100% 28%, 0 100%);
    }
    .transport .run {
        font-size: 12px;
    }
    .readout h2 {
        font-size: 4cqw;
    }
    .readout p {
        font-size: 13px;
    }
    .stock button {
        flex-basis: 74px;
    }
}
@media (max-width: 800px) {
    .house {
        width: min(91%, 590px);
    }
    .booth {
        display: flex;
        flex-direction: column;
        gap: 20px;
    }
    .screen {
        width: 100%;
        border-radius: 10px;
    }
    .readout {
        width: 100%;
        padding: 0;
        display: grid;
        grid-template-columns: 64% 36%;
        position: relative;
    }
    .counter,
    .readout h2,
    .readout p {
        grid-column: 1;
    }
    .readout h2 {
        font-size: clamp(26px, 7.8cqw, 40px);
        margin: 8px 0;
    }
    .readout h2.long {
        font-size: 6cqw;
    }
    .readout p {
        font-size: 14px;
    }
    .machine {
        position: absolute;
        right: 0;
        top: calc(63.7cqw + 25px);
        width: 29cqw;
        transform: rotate(38deg);
        z-index: 1;
    }
    .beam {
        width: 36cqw;
        height: 32cqw;
        top: -2cqw;
        right: 97%;
        transform: none;
        clip-path: polygon(0 0, 45% 0, 100% 43%, 100% 56%, 0 58%);
        opacity: calc(0.78 * var(--lamp));
    }
    .transport {
        grid-column: 1/-1;
        justify-content: center;
        gap: 16px;
        margin-top: 20px;
    }
    .transport .run {
        font-size: 14px;
        padding: 0 20px;
    }
    .stock {
        margin-top: 20px;
    }
    .stock button {
        flex-basis: 84px;
    }
}
</style>
