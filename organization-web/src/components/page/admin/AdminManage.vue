<template>
    <div class="admin-manage">
        <div class="page-head">
            <div>
                <h2>管理员与权限</h2>
                <p class="wf-muted">超级管理员的账号管理与普通管理员授权。管理员不属于任何公司，也不进入组织架构。</p>
            </div>
            <el-button type="primary" @click="openCreate">
                <el-icon><Plus/></el-icon>
                新建管理员
            </el-button>
        </div>

        <el-table :data="admins" v-loading="loading" stripe>
            <el-table-column prop="account" label="账号" min-width="140"/>
            <el-table-column label="角色" width="130">
                <template #default="{row}">
                    <el-tag :type="roleTagType(row.role)">{{ roleText(row.role) }}</el-tag>
                </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
                <template #default="{row}">
                    <el-tag :type="row.status === 0 ? 'success' : 'info'">
                        {{ row.status === 0 ? '正常' : '停用' }}
                    </el-tag>
                </template>
            </el-table-column>
            <el-table-column prop="mobile" label="手机号" min-width="130"/>
            <el-table-column prop="email" label="邮箱" min-width="180"/>
            <el-table-column label="管理范围" min-width="240">
                <template #default="{row}">
                    <template v-if="row.role === 'admin'">
                        <el-tag v-for="scope in row.scopes" :key="scope.organizationId + scope.scopeType"
                                size="small" class="scope-tag" :type="scope.companyNode ? 'danger' : 'warning'">
                            {{ scope.companyName }} / {{ scope.organizationName }}
                        </el-tag>
                        <span v-if="!row.scopes || row.scopes.length === 0" class="wf-muted">未授权（不可见任何数据）</span>
                    </template>
                    <span v-else class="wf-muted">平台全量</span>
                </template>
            </el-table-column>
            <el-table-column label="操作" width="300" fixed="right">
                <template #default="{row}">
                    <el-button v-if="row.role === 'admin'" link type="primary" @click="openScopes(row)">授权</el-button>
                    <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
                    <el-button link type="primary" @click="openResetPassword(row)">重置密码</el-button>
                    <el-button link type="danger" @click="removeAdmin(row)">删除</el-button>
                </template>
            </el-table-column>
        </el-table>

        <div class="page-head" style="margin-top: 32px">
            <div>
                <h2>公司</h2>
                <p class="wf-muted">公司是组织树的根节点；新建公司后可在「成员与部门」里继续建部门、导人员。</p>
            </div>
            <el-button type="primary" @click="openCreateCompany">
                <el-icon><Plus/></el-icon>
                新建公司
            </el-button>
        </div>
        <el-table :data="companies" stripe>
            <el-table-column prop="id" label="ID" width="80"/>
            <el-table-column prop="name" label="公司名称" min-width="200"/>
            <el-table-column prop="description" label="描述" min-width="240"/>
            <el-table-column label="操作" width="120">
                <template #default="{row}">
                    <el-button link type="primary" @click="gotoCompany(row)">进入</el-button>
                </template>
            </el-table-column>
        </el-table>

        <!-- 新建/编辑管理员 -->
        <el-dialog :title="form.accountEditing ? '编辑管理员' : '新建管理员'"
                   v-model="formVisible" width="520px" :close-on-click-modal="false">
            <el-form :model="form" label-width="90px">
                <el-form-item label="账号">
                    <el-input v-model.trim="form.account" :disabled="form.accountEditing" placeholder="登录账号"/>
                </el-form-item>
                <el-form-item label="角色">
                    <el-select v-model="form.role" style="width: 100%">
                        <el-option label="超级管理员（平台全量）" value="super_admin"/>
                        <el-option label="普通管理员（按范围授权）" value="admin"/>
                        <el-option label="只读管理员（兼容旧账号）" value="viewer"/>
                    </el-select>
                </el-form-item>
                <el-form-item v-if="!form.accountEditing" label="初始密码">
                    <el-input v-model.trim="form.password" type="password" show-password placeholder="至少 6 位"/>
                </el-form-item>
                <el-form-item label="手机号">
                    <el-input v-model.trim="form.mobile"/>
                </el-form-item>
                <el-form-item label="邮箱">
                    <el-input v-model.trim="form.email"/>
                </el-form-item>
                <el-form-item label="状态">
                    <el-switch v-model="form.enabled" active-text="正常" inactive-text="停用"/>
                </el-form-item>
            </el-form>
            <template #footer>
                <el-button @click="formVisible = false">取消</el-button>
                <el-button type="primary" :loading="saving" @click="saveAdmin">保存</el-button>
            </template>
        </el-dialog>

        <!-- 授权 -->
        <el-dialog :title="`授权 - ${scopeAccount}`" v-model="scopeVisible" width="620px"
                   :close-on-click-modal="false">
            <el-alert type="info" :closable="false" show-icon
                      title="选中公司代表整家公司（含后续新增部门）；选中部门代表该部门及其全部下级部门。多个范围取并集。"/>
            <div class="current-scopes" v-if="currentScopes.length">
                <span class="wf-muted">当前范围：</span>
                <el-tag v-for="scope in currentScopes" :key="scope.organizationId + scope.scopeType"
                        size="small" closable @close="removeCurrentScope(scope)" class="scope-tag">
                    {{ scope.organizationName }}
                </el-tag>
            </div>
            <el-tree ref="scopeTree" :props="treeProps" :load="loadNode" lazy show-checkbox node-key="id"
                     class="scope-tree"/>
            <template #footer>
                <el-button @click="scopeVisible = false">取消</el-button>
                <el-button type="primary" :loading="saving" @click="saveScopes">保存授权</el-button>
            </template>
        </el-dialog>

        <!-- 重置密码 -->
        <el-dialog title="重置密码" v-model="passwordVisible" width="420px" :close-on-click-modal="false">
            <el-form label-width="90px">
                <el-form-item label="账号">
                    <el-input :model-value="passwordForm.account" disabled/>
                </el-form-item>
                <el-form-item label="新密码">
                    <el-input v-model.trim="passwordForm.password" type="password" show-password placeholder="至少 6 位"/>
                </el-form-item>
            </el-form>
            <template #footer>
                <el-button @click="passwordVisible = false">取消</el-button>
                <el-button type="primary" :loading="saving" @click="resetPassword">确定</el-button>
            </template>
        </el-dialog>

        <!-- 新建公司 -->
        <el-dialog title="新建公司" v-model="companyVisible" width="460px" :close-on-click-modal="false">
            <el-form label-width="90px">
                <el-form-item label="公司名称">
                    <el-input v-model.trim="companyForm.name" placeholder="请输入公司名称"/>
                </el-form-item>
                <el-form-item label="描述">
                    <el-input v-model.trim="companyForm.description" type="textarea" :rows="3"/>
                </el-form-item>
            </el-form>
            <template #footer>
                <el-button @click="companyVisible = false">取消</el-button>
                <el-button type="primary" :loading="saving" @click="createCompany">确定</el-button>
            </template>
        </el-dialog>
    </div>
</template>

<script>
import Api from '@/api/api';
import {useUserStore} from '@/store/stores/userStore';
import {useOrgStore} from '@/store/stores/orgStore';

export default {
    name: 'AdminManage',
    setup() {
        const userStore = useUserStore();
        const orgStore = useOrgStore();
        return {userStore, orgStore};
    },
    data() {
        return {
            loading: false,
            saving: false,
            admins: [],
            companies: [],
            formVisible: false,
            form: this.emptyForm(),
            scopeVisible: false,
            scopeAccount: '',
            currentScopes: [],
            passwordVisible: false,
            passwordForm: {account: '', password: ''},
            companyVisible: false,
            companyForm: {name: '', description: ''},
            treeProps: {
                label: 'name',
                isLeaf: (data) => !data.hasChildren
            }
        };
    },
    created() {
        this.refresh();
        this.loadCompanies();
    },
    methods: {
        emptyForm() {
            return {
                accountEditing: false,
                account: '',
                password: '',
                role: 'admin',
                mobile: '',
                email: '',
                enabled: true
            };
        },
        roleText(role) {
            if (role === 'super_admin') return '超级管理员';
            if (role === 'admin') return '普通管理员';
            if (role === 'viewer') return '只读管理员';
            return role;
        },
        roleTagType(role) {
            if (role === 'super_admin') return 'danger';
            if (role === 'admin') return 'primary';
            return 'info';
        },
        async refresh() {
            this.loading = true;
            try {
                this.admins = await Api.listAdmins();
            } finally {
                this.loading = false;
            }
        },
        async loadCompanies() {
            this.companies = await Api.listCompanies();
        },
        openCreate() {
            this.form = this.emptyForm();
            this.formVisible = true;
        },
        openEdit(row) {
            this.form = {
                accountEditing: true,
                account: row.account,
                password: '',
                role: row.role,
                mobile: row.mobile || '',
                email: row.email || '',
                enabled: row.status === 0
            };
            this.formVisible = true;
        },
        async saveAdmin() {
            if (!this.form.account) {
                this.$message.warning('请输入账号');
                return;
            }
            if (!this.form.accountEditing && (!this.form.password || this.form.password.length < 6)) {
                this.$message.warning('初始密码至少 6 位');
                return;
            }
            this.saving = true;
            try {
                await Api.saveAdmin({
                    account: this.form.account,
                    password: this.form.password,
                    role: this.form.role,
                    status: this.form.enabled ? 0 : 1,
                    mobile: this.form.mobile,
                    email: this.form.email
                });
                this.$message.success('保存成功');
                this.formVisible = false;
                await this.refresh();
            } catch (e) {
                // 拦截器已提示
            } finally {
                this.saving = false;
            }
        },
        async removeAdmin(row) {
            try {
                await this.$confirm(`确定删除管理员 ${row.account} 吗？`, '提示', {type: 'warning'});
            } catch (e) {
                return;
            }
            try {
                await Api.deleteAdmin({account: row.account});
                this.$message.success('已删除');
                await this.refresh();
            } catch (e) {
                // 拦截器已提示
            }
        },
        openResetPassword(row) {
            this.passwordForm = {account: row.account, password: ''};
            this.passwordVisible = true;
        },
        async resetPassword() {
            if (!this.passwordForm.password || this.passwordForm.password.length < 6) {
                this.$message.warning('密码至少 6 位');
                return;
            }
            this.saving = true;
            try {
                await Api.resetAdminPassword(this.passwordForm);
                this.$message.success('密码已重置，该账号已有会话已失效');
                this.passwordVisible = false;
            } catch (e) {
                // 拦截器已提示
            } finally {
                this.saving = false;
            }
        },
        openScopes(row) {
            this.scopeAccount = row.account;
            this.currentScopes = (row.scopes || []).slice();
            this.scopeVisible = true;
            this.$nextTick(() => {
                if (this.$refs.scopeTree) {
                    this.$refs.scopeTree.setCheckedKeys([]);
                }
            });
        },
        async loadNode(node, resolve) {
            if (node.level === 0) {
                const companies = await Api.listCompanies();
                resolve(companies.map(c => ({
                    id: c.id,
                    name: c.name,
                    parentId: c.parentId,
                    hasChildren: true
                })));
                return;
            }
            if (!node.data.hasChildren) {
                resolve([]);
                return;
            }
            try {
                const data = await Api.queryOrganizationWithChildren(node.data.id);
                const children = (data.subOrganizations || []).map(o => ({
                    id: o.id,
                    name: o.name,
                    parentId: o.parentId,
                    hasChildren: !!o.hasChildren
                }));
                resolve(children);
            } catch (e) {
                resolve([]);
            }
        },
        async saveScopes() {
            const nodes = this.$refs.scopeTree.getCheckedNodes();
            if (nodes.length === 0) {
                this.$message.warning('请至少选择一个授权范围');
                return;
            }
            const scopes = nodes.map(node => ({
                organizationId: node.id,
                scopeType: node.parentId === 0 ? 'company' : 'department',
                includeChildren: true
            }));
            this.saving = true;
            try {
                await Api.setAdminScopes({account: this.scopeAccount, scopes});
                this.$message.success('授权已更新');
                this.scopeVisible = false;
                await this.refresh();
            } catch (e) {
                // 拦截器已提示
            } finally {
                this.saving = false;
            }
        },
        async removeCurrentScope(scope) {
            const scopes = this.currentScopes
                .filter(item => item.organizationId !== scope.organizationId)
                .map(item => ({
                    organizationId: item.organizationId,
                    scopeType: item.scopeType,
                    includeChildren: item.includeChildren
                }));
            try {
                await Api.setAdminScopes({account: this.scopeAccount, scopes});
                this.currentScopes = this.currentScopes.filter(item => item.organizationId !== scope.organizationId);
                this.$message.success('已收回该范围');
                await this.refresh();
            } catch (e) {
                // 拦截器已提示
            }
        },
        openCreateCompany() {
            this.companyForm = {name: '', description: ''};
            this.companyVisible = true;
        },
        async createCompany() {
            if (!this.companyForm.name) {
                this.$message.warning('请输入公司名称');
                return;
            }
            this.saving = true;
            try {
                await Api.createCompany(this.companyForm);
                this.$message.success('公司已创建');
                this.companyVisible = false;
                await this.loadCompanies();
                await this.orgStore.getRootOrganizationsWithChildren();
            } catch (e) {
                // 拦截器已提示
            } finally {
                this.saving = false;
            }
        },
        gotoCompany(row) {
            this.$router.push({path: '/organization/departmentanduser'});
        }
    }
};
</script>

<style scoped>
.admin-manage {
    padding: 20px 24px;
}

.page-head {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    margin-bottom: 16px;
}

.page-head h2 {
    font-size: 18px;
    color: var(--wf-text-1);
    margin: 0 0 6px;
}

.scope-tag {
    margin: 0 6px 6px 0;
}

.current-scopes {
    margin: 12px 0;
}

.scope-tree {
    max-height: 360px;
    overflow: auto;
    border: 1px solid var(--wf-border-light);
    border-radius: 6px;
    padding: 8px;
}
</style>
