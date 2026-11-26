import { defineStore } from 'pinia';
import Api from '@/api/api';

export const useUserStore = defineStore('user', {
  state: () => ({
    account: '',
    me: null,
    role: '',
    superAdmin: false,
    readOnly: false,
    scopes: []
  }),

  actions: {
    setAccount(account) {
      this.account = account;
    },

    login(payload) {
      console.log('login');
      return Api.login(payload);
    },

    async getAccount() {
      const account = await Api.getAccount();
      this.account = account;
    },

    /** 当前管理员信息：角色 / 是否超管 / 管理范围 */
    async fetchMe() {
      try {
        const me = await Api.getAdminMe();
        this.me = me;
        this.role = me.role || '';
        this.superAdmin = !!me.superAdmin;
        this.readOnly = !!me.readOnly;
        this.scopes = me.scopes || [];
        // 注意：me.account 是管理员ID字符串；顶部展示用的是 getAccount() 返回的对象，
        // 不能用字符串覆盖，否则页面右上角会取不到 displayName 而显示“-”。
        if (!this.account && me.account) {
          this.account = {userId: me.account, displayName: me.account};
        }
        return me;
      } catch (e) {
        console.warn('fetch admin info failed', e);
        return null;
      }
    },

    updatePwd(payload) {
      console.log('updatePwd');
      return Api.udpatePwd(payload);
    }
  }
});
