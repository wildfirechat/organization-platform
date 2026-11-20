<template>
    <div class="delete-employee">
        <div class="profile">
            <el-avatar :size="52" :src="employee.portraitUrl">
                {{ (employee.name || '').slice(0, 1) }}
            </el-avatar>
            <div class="profile-meta">
                <p class="name">{{ employee.name }}</p>
                <p class="id wf-muted">{{ `用户 ID: ${employee.employeeId}` }}</p>
                <p class="id wf-muted" v-if="employee.companyId">
                    {{ `当前公司 ID: ${employee.companyId}，当前部门 ID: ${employee.organizationId}` }}
                </p>
            </div>
        </div>

        <el-alert type="warning" :closable="false" show-icon
                  title="请选择处理方式"
                  description="「移出部门」只解除该部门任职；「从本公司离职」结束该公司全部任职。若员工在其他公司仍有有效任职，IM 用户会保留；否则系统自动删除 IM 用户，无需人工勾选。"/>

        <div class="wf-dialog-actions action-wrap">
            <el-button @click="onDeleteEmployee(false)">取消</el-button>
            <el-button v-if="employee.organizationId" @click="onRemoveDepartment">移出当前部门</el-button>
            <el-button v-if="employee.companyId" type="warning" @click="onLeaveCompany">从本公司离职</el-button>
            <el-button v-if="isSuperAdmin" type="danger" @click="onGlobalDelete">全局删除员工</el-button>
        </div>
    </div>
</template>

<script>
import {useOrgStore} from "@/store/stores/orgStore";
import {useUserStore} from "@/store/stores/userStore";

export default {
    name: "DeleteEmployee",
    props: {
        employee: {
            type: Object,
            required: true,
        },
        onDeleteEmployee: {
            type: Function,
            required: true,
        }
    },

    setup() {
        const orgStore = useOrgStore();
        const userStore = useUserStore();
        return {orgStore, userStore};
    },
    computed: {
        isSuperAdmin() {
            return !!this.userStore.superAdmin;
        }
    },
    methods: {
        finish(ok) {
            this.onDeleteEmployee(ok);
        },
        async onRemoveDepartment() {
            try {
                await this.orgStore.removeFromDepartment({
                    employeeId: this.employee.employeeId,
                    departmentId: this.employee.organizationId
                });
                this.$message.success('已移出该部门');
                this.finish(true);
            } catch (e) {
                this.finish(false);
            }
        },
        async onLeaveCompany() {
            try {
                await this.$confirm('确认结束该员工在本公司的全部任职吗？', '本公司离职', {type: 'warning'});
            } catch (e) {
                return;
            }
            try {
                await this.orgStore.leaveCompany({
                    employeeId: this.employee.employeeId,
                    companyId: this.employee.companyId
                });
                this.$message.success('已办理本公司离职');
                this.finish(true);
            } catch (e) {
                this.finish(false);
            }
        },
        async onGlobalDelete() {
            try {
                await this.$confirm('全局删除会移除该员工的档案、全部公司任职和 IM 用户，且不可恢复。确认继续？',
                    '全局删除员工', {type: 'error'});
            } catch (e) {
                return;
            }
            try {
                await this.orgStore.deleteEmployee({employeeId: this.employee.employeeId, destroyIMUser: true});
                this.$message.success('已全局删除');
                this.finish(true);
            } catch (e) {
                this.finish(false);
            }
        }
    }
}
</script>

<style scoped>
.profile {
    display: flex;
    align-items: center;
    gap: 14px;
    padding-bottom: 16px;
    margin-bottom: 16px;
    border-bottom: 1px solid var(--wf-border-light);
}

.profile :deep(.el-avatar) {
    background: var(--wf-brand-bg);
    color: var(--wf-brand);
    font-size: 18px;
}

.name {
    font-size: 16px;
    font-weight: 600;
    color: var(--wf-text-1);
}

.id {
    margin-top: 2px;
    font-size: 13px;
}

.action-wrap {
    flex-wrap: wrap;
    gap: 8px;
}
</style>
