import { createRouter, createWebHistory } from 'vue-router'
import RepoList from '../views/RepoList.vue'
import RepoDetail from '../views/RepoDetail.vue'
import SnapshotTree from '../views/SnapshotTree.vue'
import SymbolSearch from '../views/SymbolSearch.vue'
import Investigation from '../views/Investigation.vue'
import TicketList from '../views/TicketList.vue'
import TicketDetail from '../views/TicketDetail.vue'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'repo-list', component: RepoList },
    { path: '/repositories/:id', name: 'repo-detail', component: RepoDetail },
    { path: '/snapshots/:id/tree', name: 'snapshot-tree', component: SnapshotTree },
    { path: '/snapshots/:id/index', name: 'snapshot-index', component: SymbolSearch },
    { path: '/snapshots/:id/investigations', name: 'snapshot-investigations', component: Investigation },
    { path: '/tickets', name: 'ticket-list', component: TicketList },
    { path: '/tickets/:id', name: 'ticket-detail', component: TicketDetail }
  ]
})

export default router
