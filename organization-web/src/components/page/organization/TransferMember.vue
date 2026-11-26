<template>
    <div v-if="employee">
        <p class="lead">
            {{ assignMode ? '将' : '将' }} <b>{{ employee.name }}</b>
            {{ assignMode ? '关联到以下部门：' : '变更至以下部门：' }}
        </p>

        <PickerField :items="selectedDepartments" placeholder="点击选择目标部门（可多选）"
                     @open="showChooseDepartmentDialog = true" @remove="onUncheckDepartment"/>

        <div class="wf-dialog-actions">
            <el-button @click="onCancel">取消</el-button>
            <el-button type="primary" :disabled="selectedDepartments.length === 0" @click="confirmTransfer">
                确定
            </el-button>
        </div>

        <el-dialog v-model="showChooseDepartmentDialog" append-to-body title="选择部门" width="760px">
            <ChooseDepartment
                :on-cancel="() => showChooseDepartmentDialog = false"
                :on-confirm="onCheckDepartment"/>
        </el-dialog>
    </div>
</template>

<script>
import {useOrgStore} from "@/store/stores/orgStore";
import api from "@/api/api";
import ChooseDepartment from "@/components/page/organization/dialog/ChooseDepartment.vue";
import PickerField from "@/components/common/PickerField.vue";

export default {
    name: "TransferMember",
    components: {PickerField, ChooseDepartment},
    props: {
        employee: {
            type: Object,
            required: true
        },
        onSuccess: {
            type: Function,
            required: false,
            default: () => {
            }
        },
        onCancel: {
            type: Function,
            required: true
        },
        /** true 时用于“未分配员工分配到部门”：只建立任职关系，不改全局资料 */
        assignMode: {
            type: Boolean,
            default: false
        }
    },

    setup() {
        const orgStore = useOrgStore();
        return {orgStore};
    },

    data() {
        return {
            selectedDepartments: [],
            showChooseDepartmentDialog: false
        };
    },

    methods: {
        onCheckDepartment(departments) {
            this.selectedDepartments = departments;
            this.showChooseDepartmentDialog = false;
        },

        onUncheckDepartment(department) {
            this.selectedDepartments = this.selectedDepartments.filter(d => d.id !== department.id);
        },

        async confirmTransfer() {
            if (!this.employee || this.selectedDepartments.length === 0) {
                this.$message.warning('请选择至少一个部门');
                return;
            }
            if (this.assignMode) {
                // 未分配员工没有任职关系，走“关联已有人员”接口逐个部门建立任职（不调用 IM、不改资料）
                try {
                    let employeeId = this.employee.employeeId;
                    for (const department of this.selectedDepartments) {
                        const result = await api.createEmployee({employeeId, organizationId: department.id});
                        if (result && result.employeeId) {
                            employeeId = result.employeeId;
                        }
                    }
                    this.$message.success('已分配到部门');
                    this.onSuccess();
                } catch (error) {
                    console.error('分配部门失败', error);
                }
                return;
            }
            const targetOrgIds = this.selectedDepartments.map(d => d.id);
            this.orgStore.transferEmployee(this.employee.employeeId, targetOrgIds)
                .then(() => {
                    this.$message.success('变更部门成功');
                    this.onSuccess();
                })
                .catch((error) => {
                    console.error('变更部门失败', error);
                    this.$message.error('变更部门失败');
                });
        }
    }
}
</script>

<style scoped>
.lead {
    margin-bottom: 12px;
    color: var(--wf-text-2);
}
</style>
