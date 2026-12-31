import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import './styles/tokens.css'
import './styles/theme.css'
import App from './App.vue'
import router from './router'
import { setUnauthorizedHandler } from './api/http'
import { clearCurrentUser } from './stores/auth'

setUnauthorizedHandler(() => {
  clearCurrentUser()
  const current = router.currentRoute.value
  if (current.path === '/login') {
    return
  }
  void router.replace({ path: '/login', query: { redirect: current.fullPath } })
})

createApp(App).use(router).use(ElementPlus).mount('#app')
