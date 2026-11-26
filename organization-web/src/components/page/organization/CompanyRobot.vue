<template>
    <div class="robot-page">
        <PageHeader title="机器人管理"
                    description="按公司维护机器人列表：客户端可按顺序获取，拖动当前页内的行可调整顺序">
            <template #extra>
                <el-select v-model="companyId" placeholder="选择公司" style="width: 220px; margin-right: 12px"
                           @change="onCompanyChange">
                    <el-option v-for="company in companies" :key="company.id"
                               :label="company.name" :value="company.id"/>
                </el-select>
                <el-button type="primary" :icon="Plus" :disabled="!companyId" @click="openAddDialog">
                    添加机器人
                </el-button>
            </template>
        </PageHeader>

        <div class="wf-panel robot-panel">
            <div v-if="!companyId" class="empty-tip">请先选择公司</div>
            <div v-else-if="loading" class="empty-tip">加载中...</div>
            <div v-else-if="robots.length === 0" class="empty-tip">
                该公司还没有机器人，点右上角「添加机器人」
            </div>
            <div v-else class="robot-list">
                <div v-for="(robot, index) in robots"
                     :key="robot.robotId"
                     class="robot-row"
                     :class="{dragging: draggingIndex === index, 'drag-over': dragOverIndex === index}"
                     draggable="true"
                     @dragstart="onDragStart($event, index)"
                     @dragover.prevent="onDragOver(index)"
                     @dragleave="onDragLeave(index)"
                     @drop.prevent="onDrop(index)"
                     @dragend="onDragEnd">
                    <span class="drag-handle" title="拖动调整顺序">
                        <el-icon><Rank/></el-icon>
                    </span>
                    <el-avatar :size="34" :src="robot.portraitUrl">
                        {{ (robot.robotName || robot.robotId || '?').slice(0, 1) }}
                    </el-avatar>
                    <div class="robot-info">
                        <div class="robot-name">{{ robot.robotName || robot.robotId }}</div>
                        <div class="robot-id">ID：{{ robot.robotId }}</div>
                    </div>
                    <el-button link type="danger" @click.stop="removeRobot(robot)">删除</el-button>
                </div>
            </div>
            <div v-if="companyId && total > 0" class="robot-pagination">
                <el-pagination background
                               layout="total, sizes, prev, pager, next"
                               :current-page="page + 1"
                               :page-size="pageSize"
                               :page-sizes="[10, 20, 50, 100]"
                               :total="total"
                               @current-change="handlePageChange"
                               @size-change="handleSizeChange"/>
            </div>
        </div>

        <el-dialog v-model="showAddDialog" title="添加机器人" width="480px"
                   :close-on-click-modal="false" @closed="resetAddForm">
            <el-form label-width="90px" @submit.prevent>
                <el-form-item label="机器人ID">
                    <el-input v-model.trim="robotIdInput" clearable
                              placeholder="请输入 IM 机器人用户ID"
                              @keyup.enter="submitAdd"/>
                </el-form-item>
                <div v-if="addError" class="add-error">{{ addError }}</div>
            </el-form>
            <template #footer>
                <div class="wf-actions">
                    <el-button @click="showAddDialog = false">取消</el-button>
                    <el-button type="primary" :loading="adding" @click="submitAdd">添加</el-button>
                </div>
            </template>
        </el-dialog>
    </div>
</template>

<script>
import api from "@/api/api";
import PageHeader from "@/components/common/PageHeader.vue";
import {useOrgStore} from "@/store/stores/orgStore";
import {Plus} from '@element-plus/icons-vue';

export default {
    name: "CompanyRobot",
    components: {PageHeader},
    setup() {
        const orgStore = useOrgStore();
        return {orgStore};
    },
    data() {
        return {
            Plus,
            companies: [],
            companyId: 0,
            robots: [],
            page: 0,
            pageSize: 20,
            total: 0,
            loading: false,
            showAddDialog: false,
            robotIdInput: '',
            addError: '',
            adding: false,
            draggingIndex: null,
            dragOverIndex: null
        }
    },
    async created() {
        await this.loadCompanies();
        await this.loadRobots();
    },
    methods: {
        async loadCompanies() {
            try {
                if (!this.orgStore.rootOrganizationsLoaded) {
                    await this.orgStore.getRootOrganizationsWithChildren();
                }
                this.companies = (this.orgStore.rootOrganizations || []).filter(o => o.parentId === 0);
                if (!this.companyId && this.companies.length > 0) {
                    this.companyId = this.companies[0].id;
                }
            } catch (e) {
                console.error('load companies failed', e);
                this.$message.error('加载公司列表失败，请稍后重试');
            }
        },
        onCompanyChange() {
            this.page = 0;
            this.loadRobots();
        },
        async loadRobots(page = this.page) {
            if (!this.companyId) {
                this.robots = [];
                this.total = 0;
                return;
            }
            this.loading = true;
            try {
                const result = await api.listCompanyRobots(this.companyId, page, this.pageSize);
                this.robots = (result && result.contents) || [];
                this.total = (result && result.totalCount) || 0;
                this.page = (result && result.currentPage) || 0;
                // 删除后当前页可能已经不存在（比如删了最后一页最后一条），回退一页
                if (this.robots.length === 0 && this.total > 0 && this.page > 0) {
                    await this.loadRobots(this.page - 1);
                }
            } catch (e) {
                console.error('load company robots failed', e);
                this.robots = [];
                this.total = 0;
            } finally {
                this.loading = false;
            }
        },
        handlePageChange(currentPage) {
            this.page = currentPage - 1;
            this.loadRobots();
        },
        handleSizeChange(size) {
            this.pageSize = size;
            this.page = 0;
            this.loadRobots();
        },
        openAddDialog() {
            if (!this.companyId) {
                this.$message.warning('请先选择公司');
                return;
            }
            this.robotIdInput = '';
            this.addError = '';
            this.showAddDialog = true;
        },
        resetAddForm() {
            this.robotIdInput = '';
            this.addError = '';
            this.adding = false;
        },
        async submitAdd() {
            if (!this.robotIdInput) {
                this.addError = '请输入机器人ID';
                return;
            }
            this.adding = true;
            this.addError = '';
            try {
                const result = await api.addCompanyRobot(this.companyId, this.robotIdInput);
                const robotId = (result && result.robotId) || this.robotIdInput;
                this.$message.success('机器人 ' + robotId + ' 添加成功');
                this.showAddDialog = false;
                const targetPage = Math.max(0, Math.ceil((this.total + 1) / this.pageSize) - 1);
                await this.loadRobots(targetPage);
            } catch (e) {
                // 查询不到机器人时保留弹窗，提示具体原因
                this.addError = (e && e.message) || '没有找到机器人，请检查机器人ID';
            } finally {
                this.adding = false;
            }
        },
        async removeRobot(robot) {
            try {
                await this.$confirm('确定把机器人「' + (robot.robotName || robot.robotId) + '」从该公司移除吗？', '提示', {
                    confirmButtonText: '确定',
                    cancelButtonText: '取消',
                    type: 'warning'
                });
            } catch (e) {
                return;
            }
            try {
                await api.deleteCompanyRobot(this.companyId, robot.robotId);
                this.$message.success('已移除');
                await this.loadRobots();
            } catch (e) {
                console.error('remove company robot failed', e);
            }
        },
        onDragStart(event, index) {
            this.draggingIndex = index;
            this.dragOverIndex = index;
            if (event.dataTransfer) {
                event.dataTransfer.effectAllowed = 'move';
                event.dataTransfer.setData('text/plain', String(index));
            }
        },
        onDragOver(index) {
            if (this.draggingIndex === null) {
                return;
            }
            this.dragOverIndex = index;
        },
        onDragLeave(index) {
            if (this.dragOverIndex === index) {
                this.dragOverIndex = null;
            }
        },
        async onDrop(index) {
            if (this.draggingIndex === null || this.draggingIndex === index) {
                this.onDragEnd();
                return;
            }
            const moved = this.draggingIndex;
            const list = this.robots.slice();
            const [robot] = list.splice(moved, 1);
            list.splice(index, 0, robot);
            this.robots = list;
            this.draggingIndex = null;
            this.dragOverIndex = null;
            try {
                // 分页场景：拖拽只改变当前页内的顺序，提交时需要拼出全量顺序
                const allIds = await api.listCompanyRobotIds(this.companyId) || [];
                const offset = this.page * this.pageSize;
                const orderedPageIds = list.map(item => item.robotId);
                const fullOrder = allIds.slice();
                fullOrder.splice(offset, orderedPageIds.length, ...orderedPageIds);
                if (fullOrder.length !== allIds.length) {
                    throw new Error('机器人列表已变化，请刷新后重试');
                }
                await api.sortCompanyRobots(this.companyId, fullOrder);
                await this.loadRobots();
            } catch (e) {
                console.error('sort company robots failed', e);
                await this.loadRobots();
            }
        },
        onDragEnd() {
            this.draggingIndex = null;
            this.dragOverIndex = null;
        }
    }
}
</script>

<style scoped>
.robot-page {
    display: flex;
    flex-direction: column;
    height: 100%;
    overflow: hidden;
}

.robot-panel {
    flex: 1;
    min-height: 0;
    display: flex;
    flex-direction: column;
    overflow: hidden;
    padding: 8px 16px;
}

.empty-tip {
    padding: 48px 0;
    text-align: center;
    color: var(--wf-text-3);
    font-size: 13px;
}

.robot-list {
    flex: 1;
    min-height: 0;
    overflow: auto;
    display: flex;
    flex-direction: column;
    gap: 8px;
}

.robot-pagination {
    display: flex;
    justify-content: flex-end;
    padding: 10px 0 4px;
    flex-shrink: 0;
}

.robot-row {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 14px;
    border: 1px solid var(--wf-border);
    border-radius: var(--wf-radius);
    background: var(--wf-surface);
    cursor: grab;
    transition: border-color 0.15s ease, box-shadow 0.15s ease, opacity 0.15s ease;
}

.robot-row:active {
    cursor: grabbing;
}

.robot-row.dragging {
    opacity: 0.45;
}

.robot-row.drag-over {
    border-color: var(--wf-brand);
    box-shadow: inset 0 2px 0 var(--wf-brand);
}

.drag-handle {
    display: inline-flex;
    align-items: center;
    color: var(--wf-text-3);
    cursor: grab;
}

.robot-info {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 2px;
}

.robot-name {
    font-size: 14px;
    color: var(--wf-text-1);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
}

.robot-id {
    font-size: 12px;
    color: var(--wf-text-3);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
}

.add-error {
    margin-left: 90px;
    color: var(--wf-danger);
    font-size: 13px;
}
</style>
