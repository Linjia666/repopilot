import { createRouter, createWebHistory } from 'vue-router'
import RepoList from '../views/RepoList.vue'
import RepoDetail from '../views/RepoDetail.vue'
import SnapshotTree from '../views/SnapshotTree.vue'
import SymbolSearch from '../views/SymbolSearch.vue'
import Investigation from '../views/Investigation.vue'
import TicketList from '../views/TicketList.vue'
import TicketDetail from '../views/TicketDetail.vue'
import BusinessModuleList from '../views/BusinessModuleList.vue'
import BusinessModuleDetail from '../views/BusinessModuleDetail.vue'
import KnowledgeList from '../views/KnowledgeList.vue'
import KnowledgeDetail from '../views/KnowledgeDetail.vue'
import EventList from '../views/EventList.vue'
import EventDetail from '../views/EventDetail.vue'
import Login from '../views/Login.vue'
import { fetchMe } from '../api/auth'
import { authState, clearCurrentUser, setCurrentUser } from '../stores/auth'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', name: 'login', component: Login },
    { path: '/', name: 'repo-list', component: RepoList },
    { path: '/repositories/:id', name: 'repo-detail', component: RepoDetail },
    { path: '/snapshots/:id/tree', name: 'snapshot-tree', component: SnapshotTree },
    { path: '/snapshots/:id/index', name: 'snapshot-index', component: SymbolSearch },
    { path: '/snapshots/:id/investigations', name: 'snapshot-investigations', component: Investigation },
    { path: '/tickets', name: 'ticket-list', component: TicketList },
    { path: '/tickets/:id', name: 'ticket-detail', component: TicketDetail },
    { path: '/repositories/:id/modules', name: 'business-module-list', component: BusinessModuleList },
    { path: '/modules/:id', name: 'business-module-detail', component: BusinessModuleDetail },
    { path: '/knowledge', name: 'knowledge-list', component: KnowledgeList },
    { path: '/knowledge/:id', name: 'knowledge-detail', component: KnowledgeDetail },
    { path: '/events', name: 'event-list', component: EventList },
    { path: '/events/:id', name: 'event-detail', component: EventDetail }
  ]
})

router.beforeEach(async (to) => {
  if (to.path === '/login') {
    return authState.user ? { path: '/' } : true
  }
  if (!authState.user) {
    try {
      const user = await fetchMe()
      setCurrentUser(user)
    } catch {
      clearCurrentUser()
      return { path: '/login', query: { redirect: to.fullPath } }
    }
  }
  return true
})

export default router
