<template>
    <div class="client-settings">
        <h2>客户端设置</h2>
        <p class="wf-muted">该设置只影响 IM 客户端的通讯录可见范围，不影响管理后台的管理范围。</p>

        <el-card shadow="never" class="settings-card">
            <div class="setting-item">
                <div>
                    <p class="setting-title">客户端可见性</p>
                    <p class="wf-muted">切换后会更新通讯录版本号，客户端下一次刷新将按新规则拉取数据。</p>
                </div>
            </div>
            <el-radio-group v-model="visibility" :disabled="loading">
                <el-radio label="all">
                    全部可见
                    <span class="wf-muted">（客户端可以查看所有公司、部门和人员，保持升级前行为）</span>
                </el-radio>
                <el-radio label="own_company">
                    本公司可见
                    <span class="wf-muted">（客户端只能查看自己有有效任职关系的公司；无任职的外部人员看不到组织数据）</span>
                </el-radio>
            </el-radio-group>

            <div class="version-line">
                当前通讯录版本号：<b>{{ orgVersion }}</b>
            </div>

            <div class="wf-actions">
                <el-button type="primary" :loading="saving" @click="save">保存</el-button>
            </div>
        </el-card>
    </div>
</template>

<script>
import Api from '@/api/api';

export default {
    name: 'ClientSettings',
    data() {
        return {
            loading: false,
            saving: false,
            visibility: 'all',
            orgVersion: 1
        };
    },
    created() {
        this.load();
    },
    methods: {
        async load() {
            this.loading = true;
            try {
                const data = await Api.getClientVisibility();
                this.visibility = data.visibility || 'all';
                this.orgVersion = data.orgVersion || 1;
            } finally {
                this.loading = false;
            }
        },
        async save() {
            this.saving = true;
            try {
                const data = await Api.setClientVisibility({visibility: this.visibility});
                this.visibility = data.visibility || this.visibility;
                this.orgVersion = data.orgVersion || this.orgVersion;
                this.$message.success('已保存，新的通讯录版本号：' + this.orgVersion);
            } catch (e) {
                // 拦截器已提示
            } finally {
                this.saving = false;
            }
        }
    }
};
</script>

<style scoped>
.client-settings {
    padding: 20px 24px;
    max-width: 860px;
}

.client-settings h2 {
    font-size: 18px;
    color: var(--wf-text-1);
    margin: 0 0 6px;
}

.settings-card {
    margin-top: 16px;
}

.setting-item {
    margin-bottom: 12px;
}

.setting-title {
    font-size: 15px;
    font-weight: 600;
    color: var(--wf-text-1);
    margin: 0 0 4px;
}

.el-radio-group {
    display: flex;
    flex-direction: column;
    gap: 10px;
}

.version-line {
    margin: 18px 0;
    font-size: 13px;
    color: var(--wf-text-2);
}
</style>
