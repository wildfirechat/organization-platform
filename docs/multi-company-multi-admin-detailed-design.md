# 多公司、多管理员组织架构服务详细设计

本文档承接 `multi-company-multi-admin-product-design.md`（产品设计）与 `multi-company-multi-admin-design-review.md`（评审意见），
用于把评审中必须澄清的定义、缺失的落地机制固化为可实现、可测试的方案。

**本文档的约束优先级**：详细设计 > 产品设计 > 评审意见。若冲突以本文档为准，并回写产品设计。

---

## 1. P0 决策（评审要求先定死的问题）

### 1.1 任职模型：两层（员工×公司、员工×部门）

评审 P0-1 指出“任职关系 = 员工×公司×部门”存在二义性。最终决定拆成两层：

| 层 | 表 | 语义 | 关键字段 |
| --- | --- | --- | --- |
| 雇佣关系 | `t_employment` | 员工在某公司的任职，公司级属性唯一 | 职位、级别、工号、入职时间、员工类型、办公地点、分机、工作城市、任职状态、起止时间 |
| 部门任职 | `t_employment_dept` | 员工在某公司某部门的任职，部门级属性 | 部门内排序、是否主部门、部门级状态 |

- 主键：`t_employment(employee_id, company_id)`；`t_employment_dept(employee_id, department_id)`。
- 唯一约束：`t_employment_dept` 上同一员工同一公司只允许一个 `is_primary=1`（由服务层保证，数据库加普通索引）。
- **主部门（is_primary）规则**：员工在每家公司有且仅有一个主部门；员工详情、高管列表、使用情况、客户端详情默认展示主部门；主部门被删除/员工被移出主部门时，自动改选该公司下剩余任职中排序最靠前的一个；该公司无部门任职时，主部门为空。
- **`t_relationship` 仍保留**，继续承担组织树/祖先查询，由部门任职变更同步维护。一期不改变“关系表由员工部门操作驱动”的写入方式，二期再考虑改为由 `t_employment_dept` 统一派生（届时关系表降级为只读索引结构）。

### 1.2 `t_employee` 字段拆分：采用策略 A（全局资料留在员工表，公司内任职迁出）

- `t_employee` 只保留：`employee_id`、`name`、`mobile`、`email`、`gender`、`portrait_url`、`create_dt`、`update_dt`。
- 公司内任职字段（`title`、`level`、`job_number`、`join_time`、`type`、`office`、`ext`、`city`、`sort`、`organization_id`）**迁到 `t_employment` / `t_employment_dept`**。
- 兼容策略（一期）：
  1. 迁移程序把现有值一次性回填到新表；
  2. 服务端所有**读路径**改为从新表组装（`EmployeeViewAssembler`），不再依赖 `t_employee` 的旧列；
  3. 旧列保留在表中但**标记为 legacy、不再写入**（避免删列导致回滚困难），二期删除；
  4. 前端 `EmployeePojo` 字段形状保持不变（`title`、`jobNumber` 等仍在），只是数据来源变化，前端可零改动过渡。
- `t_employee.organization_id` 语义改为“主部门 ID 的派生值”，由主部门维护，禁止前端直接写。

### 1.3 离职语义：软删 + 全局人员归档

- **任职关系一律软删**：`status=1(离职)` + `end_dt`，保留历史。
- **`t_employee` 永久保留**（全局人员生命周期独立于任职），“从组织通讯录移除”= 无有效任职即所有查询不可见。
- 无任何有效任职时：自动删除 IM 用户（失败记录 + 可重试/对账），保留 `t_employee` 与操作审计。
- 删除全局人员档案、合并人员仅超级管理员可执行，且必须先清理：任职关系、IM 用户、高管标记、部门领导引用、密码库记录、客户端会话/缓存版本。
- 重新入职：新建/复活该公司 `t_employment`，工号在本公司内唯一（软删记录不占用）。

### 1.4 角色模型：`super_admin` / `admin` / `viewer`

| 角色 | 来源 | 权限 |
| --- | --- | --- |
| `super_admin` | 现有 `role=admin` 迁移而来 | 平台全量（含管理员管理、客户端设置、清空数据） |
| `admin` | 新建 | 被授权的公司/部门范围内全业务权限 |
| `viewer` | 现有 `role=user` 迁移而来 | 兼容旧“只读管理员”：全局只读，不可写 |

- 新增 `t_user.status`（0 正常 / 1 停用）。停用账号登录失败（`LockedAccountException`），且已有会话在停用时删除。
- 至少保留一名**可用**的 `super_admin`：停用/删除/降级最后一个可用超管一律拒绝；并发场景用事务内计数校验。

---

## 2. 数据模型

### 2.1 表清单与新增字段

```
t_user（改）        + status TINYINT NOT NULL DEFAULT 0
                    role 取值收敛为 super_admin/admin/viewer（迁移映射，数据初始化脚本同步）
t_organization（改） + company_id INT NOT NULL DEFAULT 0     -- 所属公司（根节点=自身 id）
                    + status TINYINT NOT NULL DEFAULT 0      -- 0 正常 / 1 停用
                    + org_type TINYINT NOT NULL DEFAULT 1    -- 0 公司 / 1 部门（冗余，便于查询）
t_admin_scope（新）  id BIGINT AUTO_INCREMENT PK
                    admin_account VARCHAR(64) NOT NULL
                    scope_type VARCHAR(16) NOT NULL          -- company / department
                    organization_id INT NOT NULL
                    include_children TINYINT NOT NULL DEFAULT 1
                    creator VARCHAR(64)
                    create_dt BIGINT
                    UNIQUE KEY uk_admin_scope(admin_account, scope_type, organization_id)
t_employment（新）   employee_id VARCHAR(64) NOT NULL
                    company_id INT NOT NULL
                    title VARCHAR(512) / level INT / job_number VARCHAR(64) / join_time VARCHAR(16)
                    type INT / office VARCHAR(1024) / ext VARCHAR(64) / city VARCHAR(64)
                    status TINYINT NOT NULL DEFAULT 0
                    start_dt BIGINT / end_dt BIGINT
                    create_dt BIGINT / update_dt BIGINT
                    PRIMARY KEY(employee_id, company_id)
                    INDEX(company_id, status)
t_employment_dept（新） employee_id VARCHAR(64) NOT NULL
                    company_id INT NOT NULL
                    department_id INT NOT NULL
                    is_primary TINYINT NOT NULL DEFAULT 0
                    sort INT / status TINYINT NOT NULL DEFAULT 0
                    create_dt BIGINT / update_dt BIGINT
                    PRIMARY KEY(employee_id, department_id)
                    INDEX(department_id, status) / INDEX(employee_id, company_id)
t_system_config（新） config_key VARCHAR(64) PK / config_value VARCHAR(1024) / update_dt BIGINT
t_operation_log（改） + company_id INT / target_type VARCHAR(32) / target_id VARCHAR(64)
t_import_job（改）    + operator_account VARCHAR(64) / scope_snapshot VARCHAR(4000)
t_executive（改）     PK 改为 (employee_id, company_id)
```

### 2.2 索引与约束

- `t_employee(mobile)`、`t_employee(email)` 增加**唯一约束**（先清洗存量重复数据；若客户数据存在重复，迁移程序记录冲突清单并允许“先跳过建约束”，由运维确认后补建）。
- 迁移程序负责：`t_organization.company_id/org_type/status` 回填、`t_employment*` 回填、`t_executive` 补公司维度、`t_operation_log` 补 company_id、角色映射、默认配置写入。
- 多数据库兼容（MySQL / H2 / 达梦）：**不引入 Flyway**（评审建议的 Flyway 在达梦/多方言下不可用），改为 Java 版幂等迁移器 `DataMigrationRunner` + `t_schema_version` 版本表。理由与评审建议的偏差在此说明。

### 2.3 迁移版本规划

| 版本 | 内容 | 幂等策略 |
| --- | --- | --- |
| V1 | `t_organization` 回填 `company_id/org_type`；为每个根节点建公司 | 按 `company_id=0` 记录判定 |
| V2 | `t_user` 角色映射（admin→super_admin，user→viewer），写默认配置 | 按 role 值判定 |
| V3 | 由 `bottom=true` 关系 + `t_employee` 旧列回填 `t_employment` / `t_employment_dept`（主部门=旧 organization_id 或排序最前） | 已存在公司任职则跳过 |
| V4 | `t_executive` 公司维度回填；`t_operation_log.company_id` 回填（可空，老日志 company_id=0 仅超管可见） | 按是否存在目标行判定 |
| V5 | 去重检查与唯一约束补建（失败仅告警，不阻塞启动） | 由数据库异常兜底 |

---

## 3. 管理范围（Scope）设计

### 3.1 范围解析

`ScopeService.current()` 返回 `ScopeContext`：

```java
class ScopeContext {
    boolean platformAdmin;          // super_admin / viewer：全局
    boolean readOnly;               // viewer
    Set<Integer> managedOrgIds;     // 可管理组织（范围内 + 全部下级）
    Set<Integer> visibleOrgIds;     // 可导航组织 = 可管理组织 + 其祖先路径
    Set<Integer> companyIds;        // 可管理公司
    Set<Integer> visibleCompanyIds; // 可见公司（导航 + 管理）
    boolean canManageOrg(int orgId);
    boolean canViewOrg(int orgId);   // 含祖先导航
    boolean isNavOnlyOrg(int orgId); // visible 且不可管理
    boolean canManageCompany(int companyId);
}
```

- `super_admin`/`viewer`：`platformAdmin=true`，全部 true。
- `admin`：从 `t_admin_scope` 读取；**公司范围**=公司 + 全部下级部门；**部门范围**=部门 + 全部下级部门；多范围取并集。
- 范围计算不落库为固定 ID 集合，必须请求时动态展开，保证“未来新增部门自动纳入”。
- 组织树快照：`OrganizationTreeCache` 在启动时与组织写入后重建（`id/parentId/name/companyId/status` 全量，量级为千级），用于后代/祖先/公司归属的 O(1)~O(n) 计算，避免递归 SQL 与多数据库方言问题。
- 停用公司/部门仍保留在范围内（历史数据可见），但禁止新增写入，由 `canWriteOrg()` 判定。

### 3.2 祖先只读

- 祖先组织只返回导航字段：`id/parentId/name/companyId/orgType/status/sort/hasChildren`；`managerId/memberCount/groupId/portraitUrl/description/tel/office` 置空。
- 祖先组织不返回人员、领导、人数、使用情况、群信息；所有写操作拒绝。

### 3.3 范围校验落点

- 统一入口 `ScopeGuard`（Service 层），提供 `checkOrgManage/checkOrgView/checkCompanyManage/checkEmployeesVisible/checkExecutive...`，失败抛 `ScopeDeniedException`，全局异常处理转 `ERROR_NO_RIGHT`。
- **Repository 层不提供无范围重载**：所有列表/搜索接口必须显式传 `ScopeContext` 或 `companyIds/orgIds`，从编译期防止漏改。
- Controller 不做数据范围判断（只做角色级 Shiro 控制）。

### 3.4 管理端 / 客户端接口分离

- 管理后台接口统一前缀 **`/api/admin/**`**（新增 `AdminController`），客户端接口保留在 **`/api/**`**（`ClientController`，路径与现有 IM 客户端兼容）。
- 旧管理后台路径保持不变的服务端方法内部复用，但不再对客户端语义生效：管理后台前端改为调用 `/api/admin/**`。
- 权限规则（Shiro）：

| 路径 | 主体 | 规则 |
| --- | --- | --- |
| `/api/login`、`/api/user_login` | 匿名 | anon |
| `/api/admin/**` | 管理员 | `perms[user:admin]`；超管专属接口在 Service 内校验 `user:super` |
| `/api/**`（客户端读） | IM 客户端 | `perms[user:view]` + 可见性过滤 |
| `/**` | 其他 | login |

- 补齐现有漏配：`organization/employees`、`organization/batch_employees` 必须显式配置 `perms[user:view]` 并做可见性校验；`account` 拆分为客户端 `/api/account`（返回 IM 资料）与管理员 `/api/admin/me`（返回后台账号信息）。

---

## 4. 员工与任职业务规则

### 4.1 创建 / 关联

- 新增人员：匹配 `employee_id` / `mobile` / `email`，命中已有人员则进入“关联已有”分支。
- 关联已有：
  - 允许在管理范围内新增本公司任职；
  - 不修改全局资料、不修改 IM 资料、不重置密码；
  - 不返回其他公司信息；
  - 多部门一次提交（`organizations` 列表）。
- 匹配冲突（不同标识指向不同人员）→ 拒绝，交超管。
- 全局资料可编辑判定：`super_admin` 或（该员工仅有一家有效任职公司 且 该公司在本管理员范围内）。

### 4.2 修改

- 全局字段（name/mobile/email/gender/portraitUrl）按 4.1 判定；
- 公司内任职字段按 `company_id` 权限；
- 修改全局字段时同步 IM 资料（沿用现有 mask 逻辑）。

### 4.3 调整部门

- `moveEmployee` 语义调整：**只处理当前公司**的部门任职集合；不再替换员工全部组织关系。
- 新增部门任职需要目标部门管理权限；移除需要原部门权限；
- 其他公司/范围外关系保持不变（普通管理员无法触碰，因为不在其范围内）。
- 跨公司调动由超管单独接口 `transferCompany` 执行。

### 4.4 移出部门 / 本公司离职

- `removeFromDepartment(employeeId, departmentId)`：需要部门管理权限；删除该部门任职与关系行，重算人数/群；若删掉主部门则按 1.1 规则改选主部门。
- `leaveCompany(employeeId, companyId)`：需要“可管理该员工在该公司的全部任职”（即公司范围内），软删该公司 employment 及全部部门任职，删除该公司关系行、退群、重算人数；随后按 4.5 处理 IM 用户。
- 普通管理员看不到“删除员工”入口与接口；`deleteEmployee` 仅超管，语义改为“全局删除（清理所有任职 + IM 用户 + 档案）”。

### 4.5 IM 用户生命周期

- 每次任职变更后检查 `employmentRepository.countActiveByEmployee(employeeId)`：
  - `>0`：保留 IM 用户，不更新全局资料；
  - `==0`：删除 IM 用户（失败记录到 `t_employee.remark`? 一期写入操作日志 + 导入任务失败明细，并提供对账任务 TODO）。
- 不再由前端传入 `destroyIMUser`，接口参数忽略/标注 deprecated。

---

## 5. 客户端可见性

- 配置：`t_system_config` 的 `client.visibility` = `all`（默认，保持现状）/ `own_company`。
- 客户端主体识别：`AuthCodeRealm` 认证成功 = 客户端员工；`PasswordRealm` = 管理员。Service 通过 `PrincipalContext` 判断。
- `all`：客户端与现状一致，可查看全部组织数据。
- `own_company`：
  - 客户端只能查询自己有**有效任职**的公司；
  - `organization/root` 只返回可见公司；其余查询校验目标组织属于可见公司；
  - 员工详情只返回可见公司内的任职关系；
  - 外部人员（无任职）不返回任何组织数据（即使 `allow_external_staff_access=true`）；
  - 客户端会话不因可见性变化而强制失效，数据按请求实时过滤兜底。
- 缓存版本：`t_system_config.client.org_version` 自增；新增 `GET /api/org_version`（客户端）与组织/人员变更时自增；二期接入 IM 系统通知。
- 可见性从 all 切到 own_company 时版本自增。

---

## 6. 操作日志与导入任务

- `recordOpLog` 增加 `companyId/targetType/targetId`；普通管理员查询只返回其可见公司日志，`company_id=0` 的历史日志仅超管/只读管理员可见。
- 导入任务增加 `operator_account` 与 `scope_snapshot`（JSON：{companyIds, orgIds}）；查询校验归属：普通管理员只能看自己创建的任务。
- 导入两阶段（预检 + 执行）已实现：
  - 阶段 A 整文件预检：读取全部数据行，汇总全部错误（行号/字段/原因），落 `t_import_job_error`，零错误才继续；预检失败不产生任何业务副作用；
  - 阶段 B 执行前复检：重新校验操作管理员状态与本任务的管理范围，范围被收回则终止；
  - 阶段 C 执行：按计划创建组织、创建/关联人员与任职、设置部门领导、重算人数；
  - 禁止普通管理员通过导入创建根公司；路径中所有新增/修改/关联必须落在管理范围内。

---

## 7. 接口权限矩阵（一期落地版本）

| 接口 | 方法 | 主体 | 权限 | 数据范围 |
| --- | --- | --- | --- | --- |
| `/api/login` | POST | 匿名 | anon | - |
| `/api/user_login` | POST | 匿名 | anon | - |
| `/api/update_pwd` | POST | 管理员 | admin | 本人 |
| `/api/account` | GET | 客户端 | view | 本人 IM 资料 |
| `/api/org_version` | GET | 客户端 | view | - |
| `/api/organization/root` | POST | 客户端 | view | 可见公司 |
| `/api/organization/query` | POST | 客户端 | view | 可见组织 |
| `/api/organization/query_ex` | POST | 客户端 | view | 可见组织 |
| `/api/organization/query_list` | POST | 客户端 | view | 可见组织 |
| `/api/organization/search` | POST | 客户端 | view | 可见组织 |
| `/api/organization/employees` | POST | 客户端 | view | 可见组织 |
| `/api/organization/batch_employees` | POST | 客户端 | view | 可见组织 |
| `/api/employee/query`、`query_ex`、`query_list` | POST | 客户端 | view | 可见公司员工 |
| `/api/employee/search` | POST | 客户端 | view | 可见公司员工 |
| `/api/relationship/employee` | POST | 客户端 | view | 可见公司关系 |
| `/api/usage/today`、`export` | POST | 客户端 | view | 本人部门及下级（沿用现状） |
| `/api/admin/me` | GET | 管理员 | admin | 本人 |
| `/api/admin/companies` | GET/POST | 管理员 | admin | 超管可建公司 |
| `/api/admin/organization/*` | POST | 管理员 | admin | 管理范围 |
| `/api/admin/employee/*` | POST | 管理员 | admin | 管理范围 |
| `/api/admin/employee/leave_company` | POST | 管理员 | admin | 公司范围 |
| `/api/admin/employee/remove_department` | POST | 管理员 | admin | 部门范围 |
| `/api/admin/employee/delete` | POST | 超管 | super | 全局 |
| `/api/admin/employee/transfer_company` | POST | 超管 | super | 全局 |
| `/api/admin/executive/*` | POST | 管理员 | admin | 管理范围 |
| `/api/admin/usage/*` | POST | 管理员 | admin | 管理范围 |
| `/api/admin/logs`、`logs/clear` | POST | 管理员 | admin（clear 超管） | 可见公司 |
| `/api/admin/import`、`import/{jobId}`、`template` | GET/POST | 管理员 | admin | 本人任务 + 范围 |
| `/api/admin/admins/**` | GET/POST | 超管 | super | 全局 |
| `/api/admin/config/client_visibility` | GET/POST | 超管 | super | 全局 |
| `/api/admin/reset_all` | POST | 超管 | super | 全局 |

---

## 8. 影响面清单（一期代码）

| 模块 | 文件 | 改动 |
| --- | --- | --- |
| 实体 | `User`、`OrganizationEntity`、`ExecutiveEntity`、`OperationLogEntity`、`ImportJobEntity` | 新增字段/改主键 |
| 新实体 | `AdminScopeEntity`、`EmploymentEntity`、`EmploymentDeptEntity`、`SystemConfigEntity`、`SchemaVersionEntity` | 新建 |
| 仓储 | 各 Repository | 新查询（范围/公司/任职） |
| 迁移 | `DataMigrationRunner`、`OrganizationTreeCache` | 新建 |
| 鉴权 | `PasswordRealm`、`AuthCodeRealm`、`ShiroConfig`、`DBSessionDao` | 角色映射、状态校验、路径规则、会话踢出 |
| 核心 | `ScopeService`、`ScopeContext`、`ScopeGuard`、`PrincipalContext`、`EmployeeViewAssembler` | 新建 |
| 业务 | `ServiceImpl`（组织/员工/高管/使用情况/日志/导入） | 范围校验 + 任职双写/拆分 |
| 控制器 | 新增 `AdminController`；`ApiController` 收敛为客户端接口 | 路径与语义分离 |
| 前端 | `api.js`、`router`、`AppSidebar`、新增管理员/公司/客户端设置页面 | 角色菜单与授权页 |

---

## 9. 分阶段交付与验收

### 一期（本阶段目标）

1. 数据模型 + 幂等迁移器 + 组织树缓存；
2. 管理员角色（super_admin/admin/viewer）、账号状态、会话踢出；
3. 管理范围模型 + `/api/admin/**` 接口分离 + 服务端范围校验（组织/员工/高管/使用情况/日志/导入）；
4. 员工任职拆分后的读写改造、主部门规则、多公司离职与 IM 用户自动处理；
5. 管理后台：角色菜单、管理员与权限页面、公司创建/切换、范围授权；
6. 单元测试：范围解析、祖先只读、越权拒绝、离职规则、最后一个超管保护。

### 二期

1. 导入两阶段（全量预检 + 错误明细表 + 执行前复检）；
2. 客户端可见性（own_company）与版本/缓存失效、IM 通知；
3. 高管/日志/使用情况的维度收尾与报表；
4. 数据一致性对账任务与迁移校验工具。

### 验收补充

- 越权矩阵：所有读接口用范围外 ID 直连必须 403/空；管理端与客户端分别测。
- 并发：同时移动部门、导入与手工新增并发、两个超管互相停用。
- 一致性：`t_relationship` 与 `t_employment_dept` 对账、`member_count` 对账、`managerId` 归属校验。
- 迁移：人数/部门数一致、根节点↔公司一一对应、`bottom=true`↔部门任职一一对应。

---

## 10. 一期实现说明与偏差记录（2026-xx）

一期已落地的内容与本文档的偏差，避免后续开发按旧假设返工：

### 10.1 已落地

| 模块 | 实现 |
| --- | --- |
| 数据模型 | `t_employment` / `t_employment_dept` / `t_admin_scope` / `t_system_config` / `t_schema_version`；`t_user.status`、`t_organization.company_id/org_type/status`、`t_optlog.company_id/target_*`、`t_import_job.operator_account` |
| 迁移 | `DataMigrationRunner`：V1 组织公司归属、V2 角色映射与默认配置、V3 任职回填；启动时幂等执行，失败阻止启动；启动后检查重复手机号/邮箱并告警 |
| 范围 | `ScopeService` / `ScopeContext` / `ReadScope`：范围动态展开、祖先只读、平台全量、只读管理员；`OrganizationTreeCache` 内存快照重建 |
| 角色 | `super_admin` / `admin` / `viewer`；停用账号登录失败；停用/改密/降级踢出 Shiro 会话；最后一个可用超管保护 |
| 接口 | 新增 `/api/admin/**`（管理员管理、授权、公司、客户端设置）；补齐 `organization/employees`、`batch_employees` 权限；`account` 按主体返回；新增 `org_version` |
| 读写范围 | 组织树/详情/搜索/成员、员工查询/搜索/关系、高管、使用情况、日志、导入任务全部接入范围；写操作全部前置范围校验 |
| 员工 | `EmployeeDomainService`：新增/关联、全局资料只读判定、公司内任职增改、部门调整、移出部门（移出该公司最后一个部门时自动结束该公司任职）、本公司离职（软删）、跨公司调动（超管）、全局删除（超管）、无有效任职自动删 IM 用户 |
| 导入 | 两阶段：整文件预检（汇总全部错误、零错误才执行）+ 执行前权限/范围复检 + 执行；错误明细落 `t_import_job_error` 并支持分页查询/按行定位；预检失败不产生任何业务副作用 |
| 日志 | 新日志按公司归属，普通管理员只能看到可见公司日志；`company_id=0` 的历史/平台日志仅平台管理员可见 |
| 客户端 | 可见性 all / own_company；按请求实时计算；`client.org_version` 自增 + `/api/org_version` |
| 前端 | 管理员与权限页（增删改停用、范围授权、公司创建、重置密码）、客户端设置页、角色菜单、离职弹窗改为「移出部门 / 本公司离职 / 全局删除」、跨公司人员全局资料只读提示 |

### 10.2 与详细设计的偏差（有意为之，二期收敛）

1. **`t_executive` 未加公司维度**：一期保留全局表，列表/增删按员工所在范围过滤；二期再做 `(employee_id, company_id)` 主键迁移（涉及存量数据归属，单独迁移版本）。
2. **`t_employee` 旧列保留为“回滚镜像”**：读路径已改为 `t_employment`，写路径同时写旧列（一份单向镜像，不作为权威数据），二期删除旧列。这样一期可以快速回滚到旧版本。
3. **接口没有完全拆成 `/api/admin/**` 与 `/api/client/**`**：为兼容已有 IM 客户端，客户端读接口保留原路径；服务层通过 `ScopeService.principalType()` 区分管理员（范围）与客户端（可见性）。新增的管理类接口已放 `/api/admin/**`。二期再把客户端接口迁到 `/api/client/**` 并为旧路径保留别名。
4. **导入已实现两阶段预检**：整文件错误汇总、`t_import_job_error` 明细、执行前权限/范围复检、前端按行号展示；仍留在二期的是 IM 失败补偿队列与对账任务，以及预检规则的继续细化（如邮箱唯一约束补建后的一致性校验）。
5. **跨公司部门移动禁止**：跨公司会改变整棵子树的 `company_id`、任职与授权，一期直接拒绝，二期随 `transferCompany` 一起处理。
6. **唯一约束未加**：`t_employee.mobile/email` 的唯一约束需要先清洗存量重复数据，迁移器会在启动时列出重复项，确认后再补建。
7. **操作日志的范围归属覆盖了组织/员工/群操作**；高管、导入、全局删除等平台级操作仍记 `company_id=0`（仅平台管理员可见），二期补齐。

### 10.3 二期待办（按优先级）

1. 导入：IM 同步补偿队列与对账任务；预检规则继续细化（邮箱唯一约束、跨公司路径的更多边界用例）；
2. 客户端接口拆分 `/api/client/**` 与可见性缓存失效的 IM 通知；
3. `t_executive` 公司维度与迁移；`t_employee` 旧列删除；`mobile/email` 唯一约束补建；
4. 跨公司部门移动（整棵子树重算公司归属、任职与授权）；
5. 数据一致性对账任务（关系表 vs 任职表、member_count、managerId、IM 用户）；
6. 越权测试矩阵与并发测试（详见 §9 验收补充）。

---

## 11. 验收对照（目标 → 证据）

| 目标 | 落地位置 | 验证方式 |
| --- | --- | --- |
| P0 定义、表结构、权限矩阵、迁移与影响面 | 本文档 §1–§9；`data.sql`/`DataMigrationRunner` | 文档评审 |
| 多公司数据模型与迁移 | `t_employment`/`t_employment_dept`/`t_admin_scope`/`t_system_config`/`t_schema_version`；组织/用户/日志/导入任务扩展字段；`DataMigrationRunner` V1–V3 | `MultiCompanyH2IntegrationTests`（上下文、DDL、迁移版本、任职读写） |
| 管理员角色与范围 | `User` 三角色 + status；`ScopeService`/`ScopeContext`/`ReadScope`；`AdminManageService`/`AdminController`；会话踢出；最后超管保护 | `ScopeContextTests`、`ScopeServiceScopeTests`（18 项）、`MultiCompanyH2IntegrationTests` |
| 服务端统一范围校验 | 组织/员工/高管/使用情况/日志/导入任务的读写路径全部接入；Repository 提供带范围的重载 | 单元测试 + 代码走查（Controller 调用清单已核对） |
| 多公司离职与 IM 用户规则 | `EmployeeDomainService`：软删任职、本公司离职、移出最后一个部门自动结束公司任职、无有效任职删 IM 用户、跨公司调动、全局删除 | 编译 + 人工联调（IM 依赖外部服务）；逻辑分支已覆盖代码走查 |
| 导入两阶段预检 | `ImportPrecheck`（整文件错误汇总 + 范围校验）、`t_import_job_error`、`ImportExecutor`、执行前复检、`/api/import/{jobId}/errors`、前端按行号展示 | `ImportPrecheckH2Tests`（11 项：字段/重复/资料冲突/密码/表头/范围/根公司/领导冲突） |
| 客户端可见性与缓存版本 | `clientVisibility` all/own_company；`ReadScope` 客户端分支；`client.org_version` + `/api/org_version` + 变更自增 | `ScopeServiceScopeTests` 中客户端可见性用例、`ScopeContextTests` 客户端 ReadScope 用例 |
| 管理后台角色菜单与授权页面 | `AdminManage.vue`（管理员/授权/公司）、`ClientSettings.vue`、侧边栏角色菜单、离职弹窗改造、全局资料只读提示 | `npm run build` 成功；接口与后端一致 |

全量测试：`mvn test` → **97 个测试全部通过**。详细用例矩阵、执行结果与联调清单见
[`multi-company-multi-admin-test-plan.md`](multi-company-multi-admin-test-plan.md)。
构建：`mvn -DskipTests package` 成功；`npm run build` 成功并同步到 server static（static 目录已 gitignore）。
