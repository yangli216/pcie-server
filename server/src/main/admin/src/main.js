import Vue from 'vue'
import App from './App.vue'
import router from './router'
import { installPageRecovery } from './utils/pageLoad'
import { AdminPagination } from './components/ui'
import './plugins/element'
import './styles/global.css'
import 'virtual:admin-icons.css'

Vue.config.productionTip = false
Vue.component('AdminPagination', AdminPagination)
installPageRecovery(router, message => Vue.prototype.$message.error(message))

new Vue({
  router,
  render: h => h(App)
}).$mount('#app')
