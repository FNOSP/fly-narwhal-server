import { createApp } from 'vue'
import App from './App.vue'
import { vReveal } from './directives/reveal'
import 'semi-design-vue3/style.css'
import './styles/main.css'
import './styles/landing.css'

createApp(App).directive('reveal', vReveal).mount('#app')
