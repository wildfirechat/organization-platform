# 《多公司、多管理员组织架构服务产品设计》评审意见

评审对象：`docs/multi-company-multi-admin-product-design.md`
评审方式：逐条对照当前 `organization-server` / `organization-web` 代码实现，验证设计假设、产品规则可落地性与改造影响面。
评审日期：以本次会话为准。

---

## 0. 结论

**方向正确，产品规则覆盖度较高，但还不能直接进入开发。**

- 设计的产品语义（多公司、多范围管理员、跨公司人员全局资料只读、祖先只读、离职自动决定 IM 用户、导入两阶段全量预检、客户端可见性）是自洽且合理的，和“全局人员 + 多公司任职”的模型匹配，比大多数同类方案考虑得更细。
- 与现有代码的事实核对基本准确，复用的判断（根组织=公司、`bottom=true`=直接任职、employeeId=IM userId）成立。
- 但存在 **3 个必须先定死的定义问题**（任职模型粒度、`t_employee` 字段拆分归属、离职/删除语义），这些会直接改变表结构与接口契约，不澄清就开发必然返工。
- 存在 **7 个“只有要求、没有落地机制”的点**（范围计算、管理端/客户端接口分离、导入事务与 IM 一致性、错误明细存储、日志范围归属、客户端缓存失效、高管维度与迁移清单），是本次改造的主要工程量与风险所在。
- 建议结论：**有条件通过**——先补一版“详细设计”（数据模型 + 接口权限矩阵 + 迁移脚本 + 影响面清单），再按分两期的节奏实施。

风险分布：

| 等级 | 主题 | 说明 |
| --- | --- | --- |
| P0 | 数据模型定义 | 任职粒度、字段归属、离职语义，会改表/改接口 |
| P1 | 权限与范围落地 | 范围计算机制、双主体接口、查询全量过滤 |
| P1 | 导入与可见性 | 事务/IM 一致性、客户端改造依赖 |
| P2 | 规则补全 | 组织状态、会话、授权引用完整性、验收补充 |
| P2 | 迁移交付 | 无 Flyway、ddl-auto=update、集团结构映射、回滚 |

---

## 1. 评审依据（已核对的代码）

- 实体与仓储：`EmployeeEntity`、`OrganizationEntity`、`RelationshipEntity`、`User`、`ExecutiveEntity`、`ImportJobEntity`、`OperationLogEntity`、各 Repository。
- 认证鉴权：`ShiroConfig`、`PasswordRealm`、`AuthCodeRealm`、`WfPermissionsAuthorizationFilter`、`DBSessionDao`、`ShiroSession`。
- 业务：`ServiceImpl`（登录、组织增删改移、员工增删改移、导入、高管、使用情况、日志）、`ApiController`。
- 配置与数据：`application.properties`（`ddl-auto=update`、三数据源、`allow_external_staff_access`、`sync_user_mobile`）、`data.sql`。
- 前端：`organization-web/src/api/api.js`、`store/stores/orgStore.js`、`router/index.js`、`AppSidebar.vue`、`Login.vue`、`Home.vue`。

---

## 2. 设计做对的地方（建议保留）

1. **权限与可见性分离**（§4.4）：后台按授权范围、客户端按全局可见性，两条链路各自计算。这是多公司场景最容易被做错的地方，文档明确分开是对的。
2. **祖先只读导航**（§6.3）+ **默认拒绝**（§4.5）+ **服务端强制**（§4.6）：规则清晰，且明确“上级节点只返回基础导航字段”，可直接转成 DTO 契约和测试用例。
3. **跨公司人员的全局资料只读**（§7.2）：包括“即使同一管理员负责多家公司也默认只读”，这个边界划得很干净，避免了互相覆盖。
4. **取消人工勾选“删除 IM 用户”**（§7.5）：改为按“是否仍有任意公司有效任职”自动判断，方向正确；并补充了“删除失败要记录并可重试/补偿”。
5. **导入完整预检 + 整批失败**（§8.3–§8.5）：明确“不产生任何业务副作用”，比现有“遇错即返回”的实现严格得多，是必要升级。
6. **§9.2 与 `allow_external_staff_access` 的组合规则**：外部用户在本公司可见模式下没有有效任职 → 看不到数据，这条容易漏，文档补上了。
7. **§8.2 越权示例、§14 验收标准**：写得具体，可直接用于测试用例设计。

---

## 3. 与现有代码的核对

### 3.1 判断准确的部分

| 设计中的判断 | 代码事实 |
| --- | --- |
| `t_organization` 用 `parentId` 建树，已支持多根节点，根节点可直接作公司 | `OrganizationEntity.parentId`、`OrganizationEntityRepository.findRootEntity()`、`ServiceImpl.queryRootOrganization()` |
| `t_relationship` 用 `bottom=true` 表示直接任职，其余行是祖先冗余 | `RelationshipEntity.bottom`；`addEmployeeToOrganization()` 逐级写入、`bottom = (orgEntity.id == organizationEntity.id)` |
| employeeId 与 IM userId 统一，创建/更新/删除都操作 IM | `createEmployee()` 先调 IM 再落库；`updateEmployee()` 按字段 mask 同步；`deleteEmployee()` 调 `UserAdmin.destroyUser` |
| 当前 `admin/view` 权限没有公司/部门范围 | `ShiroConfig` 只有 URL 级 `perms[user:admin]` / `perms[user:view]`，无数据范围；Service 层只有零散的 `isPermitted("user:admin")` 兜底 |
| 当前删除员工可删全局员工和 IM 用户 | `deleteEmployee(employeeId, destroyIMUser)` |
| 当前导入遇到已存在手机号/用户 ID 整批拒绝 | `ServiceImpl` 约 2408–2425 行；且首次导入（`employeeEntityRepository.count()==0`）会跳过检查 |
| 当前导入按路径自动创建组织 | 约 2528–2572 行，路径任意一段不存在就 `new OrganizationEntity()` 创建（**包括根节点/公司**） |
| 当前变更部门 = 重算并替换该员工全部组织关系 | `moveEmployee()` 先取全部关系、重建目标关系、删除差集 |
| 前端已支持多根组织、多部门选择 | `orgStore.getRootOrganizationsWithChildren()`、`transferEmployee(employeeId, targetOrgIds)` |

### 3.2 需要修正或补充的表述

1. **§3.2 说“当前 `admin/view` 权限”**：不准确。`t_user.role` 的取值是 `admin` / `user`，`user:admin` / `user:view` 是 `PasswordRealm` 里硬编码的字符串映射（约 48–53 行），数据库里并没有权限表。建议改成“当前是 URL 级的两档权限 + 硬编码角色映射，没有数据范围”。
2. **管理员账号其实已经是独立表**：`t_user` 与 `t_employee` 完全分离，`data.sql` 只预置了一个 `admin`。所以 §5.1/§5.2 的“管理员与员工分离”不是从零新建，而是**扩展 `t_user`**。§12.2 只在括号里说了一句“管理员账号需要具备状态、角色等基本字段”，建议明确：
   - 沿用 `t_user`（还是新建 `t_admin`）？
   - `role` 如何从 `admin`/`user` 收敛为 `super_admin`/`admin`（以及历史 `user` 角色怎么处理）？
   - `data.sql` 的 `admin` 初始化与“最后一个超管不能停用/删除”如何兼容（当前每次启动 `spring.sql.init.mode=always` 都会 insert，靠 `continue-on-error` 吞异常）。
3. **§3.1 说祖先关系已由其他记录保存**：应补一句风险——`t_relationship` 主键是 `(employee_id, organization_id, depth, bottom)`，主键含 `depth`，所以同一员工同一部门在不同 depth 下可以同时存在多条记录。组织移动后若重算不彻底会残留脏关系。本次改造应把“关系表一致性校验/修复”列为前置项。
4. **术语混用**：§5.7 的“任职关系（员工×公司×直接部门）”、§7.3 的“部门任职”、§12.3 的“直接任职关系/祖先关系”指代不完全一致。建议增加术语表，并区分“雇佣关系（员工×公司）”与“部门任职（员工×部门）”（见 P0-1）。

---

## 4. 必须先澄清的定义问题（P0）

### P0-1 任职模型的粒度，以及“主部门”

文档 §5.7 的定义是“任职关系 = 员工在某家公司、某个直接部门的任职”，但列举的任职信息（职位、级别、工号、入职时间、员工类型、办公地点、分机、工作城市、部门内排序、任职状态）大部分是**公司级属性**，只有“部门内排序”是部门级属性。同时 §5.7 又说：

- 同一家公司可以在多个部门任职；
- 在不同公司拥有不同的职位、工号和入职时间。

这会产生二义性，且会直接影响下面这些规则：

| 规则 | 受粒度影响的方式 |
| --- | --- |
| “从本公司离职”（§7.4/§7.5） | 结束公司下所有部门任职 vs 结束一条部门任职 |
| “是否仍在任意公司拥有有效任职” | 以公司为单位判断，还是以部门关系行为单位 |
| 工号唯一性（§8.4） | 工号是公司内唯一还是全局唯一 |
| 高管维度（§10.2） | 按公司还是按任职行 |
| 部门群同步（§10.1） | 公司级变动是否要动所有部门的群 |
| 部门内排序（§5.7） | 部门级，放公司级记录里就没法排 |

**建议**：明确拆成两层，并在文档中写出表结构草案。

- `t_employment`：`employee_id + company_id`，保存职位、级别、工号、入职时间、员工类型、办公地点、分机、工作城市、任职状态、起止时间。主键/唯一键 `(employee_id, company_id)`。
- `t_employment_dept`：`employee_id + company_id + department_id`，保存部门内排序、是否主部门、部门级状态。
- 现有 `t_relationship` 继续只承担“组织树/祖先查询”，由 `t_employment_dept` 同步维护；或者干脆由新表驱动生成关系行，避免两套写入路径。

**另外必须定义“主部门”**：现在 `t_employee.organization_id` 隐含承担了“主任部门”职责——`moveEmployee` 会把它设为 `organizations.get(0)`；高管列表用它取部门名；`queryOrganizationEx` 用它排序；使用情况 CSV 用 `bottom=true` 的关系取部门名。多公司/多部门后，“客户端详情、高管列表、使用情况、部门群”展示哪个部门，必须有明确规则（例如：主部门标记；或当前请求公司下的第一个部门），否则同类页面会出现不同结果。

### P0-2 `t_employee` 的字段拆分归属与兼容策略

§12.3 只说“建议引入人员直接任职关系，保存员工、公司、直接部门及职位、工号等任职字段”，但**没有说 `t_employee` 现有字段怎么办**：

- 现状 `t_employee` 同时有全局资料（`employee_id`、`name`、`mobile`、`email`、`gender`、`portrait_url`）和公司内任职信息（`organization_id`、`title`、`level`、`job_number`、`join_time`、`office`、`ext`、`city`、`type`、`sort`）。
- 读路径几乎全部依赖这些字段：`convertEmployee()`、`EmployeePojo`、高管列表（`title`）、搜索（`EmployeeEntityRepository.searchBy*` 按 `sort` 排序）、使用情况、前端 `Member.vue`/`UpdateEmployee.vue`、导入写入。

三种可选策略的代价完全不同，文档必须选一个：

| 策略 | 代价 | 风险 |
| --- | --- | --- |
| A. 全部迁到 `t_employment`，`t_employee` 只留全局资料 | 读路径全部改 join，前端 DTO 改，导入改，迁移改 | 改造面最大，但模型最干净 |
| B. `t_employee` 保留为“当前公司视图”冗余，新表为权威 | 双写一致性、公司切换时冗余字段要刷新 | 容易出现双源漂移，离职/多公司时尤其危险 |
| C. `t_employee` 保留全局 + “默认公司”字段，多公司时按公司覆盖 | 折中，改动中等 | “公司内任职字段”只对默认公司成立，其他公司要新表 |

**建议**：选 A，并在文档中补一张“字段对照表 + 受影响读路径清单”。否则第 3 阶段（全局人员与任职拆分）的工时会被严重低估——这也是当前设计里最大的缺口。

### P0-3 “离职”到底是软状态还是删除，§7.5 与 §7.6 自相矛盾

- §5.7 列了“任职状态”，§7.5 说“结束本次操作覆盖的任职关系”，并检查“是否仍在任意公司拥有有效任职”——这暗示**软删/带状态**。
- 但 §7.5 第 4 步说“从组织通讯录中移除”，§7.6 又说“删除全局人员档案”**仅超级管理员**可执行。
- 于是：普通管理员对“最后一家公司”执行本公司离职时，是否顺带删除 `t_employee` 全局档案？按 §14.4 验收标准“已无任何公司有效任职时自动删除 IM 用户”，普通管理员确实会触发 IM 用户删除，但全局档案删不删没有统一说法。

**建议明确**：

1. 任职关系一律**软删**（`status=离职` + `end_time`），保留历史；
2. `t_employee`（全局人员）**保留**，人员生命周期独立于任职；“从组织通讯录移除”= 无有效任职即所有查询不可见；
3. §7.6 的“删除全局人员档案”改为“清理无任何任职的历史人员数据（超管）”，并明确删除前的引用检查（IM 用户、高管、部门领导、密码库、日志）；
4. 补充“重新入职 / 工号复用 / 历史任职审计”规则——软删之后这些是必然要回答的问题。

---

## 5. 落地机制缺失（P1）

### P1-1 范围计算与查询过滤没有机制，只有原则

§6.1 要求范围“包含未来新增的部门”，这意味着授权**不能落成固定的组织 ID 集合**，必须在请求时按祖先/后代动态展开。但文档只写了“需要统一的范围计算与校验能力”（§12.4），没有给数据结构和算法，而现有查询全是 native SQL：

- `OrganizationEntityRepository.searchEntity()`：全表 `name like`，无范围；
- `EmployeeEntityRepository.searchByKeyword()` / `searchByOrganization()`：子查询 `t_relationship.organization_id`，无范围；
- `RelationshipEntityRepository.getOrganizationMembers()` / `getOrganizationBatchMembers()`：同上；
- 组织表目前**没有 `company_id`、没有 depth/path**，只能递归 `parentId`。

逐接口手工拼 `IN (orgIds)` 的问题：大组织 IN 列表过长、分页 count 性能劣化、**漏改一个接口就是越权**。建议在详细设计中给出：

1. 组织表增加 `company_id`（公司归属，过滤主用）+ 可选的 `path`/`depth`（或复用 `t_relationship` 的 `depth + parent_organization_id` 做后代查询）；
2. 统一 `ScopeContext`（`superAdmin ? ALL : {companyIds, orgIds}`），在请求入口解析一次；
3. **Repository 层不提供无 scope 的重载**——强制所有查询方法都带 scope 参数，从编译期减少漏改；
4. 一张“接口 × 权限 × 范围来源”矩阵（附录 A 给了草案）。

### P1-2 管理端与客户端共用同一套接口，且现有权限规则有漏配（文档完全没提）

现状：管理后台和 IM 客户端调的是**同一批** `/api/organization/*`、`/api/employee/*`，只靠 Shiro 的 `perms[user:admin]` / `perms[user:view]` 分流。而且已经存在漏配：

- `/api/organization/employees`、`/api/organization/batch_employees` **不在** `ShiroConfig` 的规则表里，落到 `/** login`（约 90 行），任何登录主体（含客户端用户）都能调用；
- `/api/account` 配了 `perms[user:admin]`，但它内部是拿 principal 去 IM 查用户资料（`ServiceImpl` 约 349–374 行），管理员账号在 IM 里不存在，语义本身就是错的（后台首页 `Home.vue` 却在调它）。

新模型下，“同一 URL 对两种主体返回不同集合”（管理员=范围，客户端=可见性）是最容易出越权的结构。建议二选一并在文档中定死：

- **A（推荐）**：拆命名空间 `/api/admin/**`（管理后台，需管理员+范围）与 `/api/client/**`（客户端，需可见性），Shiro 规则一一对应，避免“同接口双语义”；
- B：保留现有路径，在统一 `PrincipalContext` 中按主体类型分派，但必须补一份完整的权限矩阵，并补齐现有漏配。

无论哪种，都建议把 §11.2 的“菜单”升级为**服务端权限矩阵**（哪个接口对哪种角色/主体开放），作为实现和测试的共同契约。

### P1-3 导入的“整批事务”与 IM 外部调用不可兼得

§8.6 同时要求“本地数据库尽量整批事务”和“IM 外部调用需要预检/补偿/重试”，但没有给取舍。现状是 10 线程并发，每个员工先调 IM 创建用户、再写库（`createEmployee` + `importEmployees` 约 2719–2787 行），IM 用户创建**不可回滚**：

- 本地事务回滚 → 已创建的 IM 用户成为孤儿；
- IM 调用失败 → 本地无记录，重试可能重复建号。

建议明确三层方案：

1. **阶段 A 预检**：只读，全量错误汇总，不写任何业务数据；
2. **阶段 B 本地落库**：单事务写组织、人员、任职、领导、成员数；
3. **阶段 C IM 同步**：异步、幂等（按 employeeId upsert）、失败重试 + 孤儿对账任务；导入任务记录 IM 同步状态，不把“IM 未完成”报成完全成功（与 §7.5 的失败补偿要求一致）。

另外还有一个并发漏洞：`t_employee` 的 `mobile`/`email` **只有普通索引，没有唯一约束**（`EmployeeEntity` 约 7 行）。预检“手机号未被占用”在并发导入/手工新增时可能失效。建议加数据库唯一约束（或幂等键），否则 §8.4 的“数据库一致性检查”不能提供强保证。

### P1-4 “返回全部错误明细”与现有存储不匹配

`ImportJobEntity.errorMessage` 和 `failDetails` 各 4000 字符，20MB 文件的全量错误明细根本装不下；而当前导入是“遇错即 return”，与“汇总全部错误”差距很大。

建议：新增 `t_import_job_error(job_id, row_no, column, reason)` 明细表，并提供分页查询接口；同时定义错误条数上限与“仅展示前 N 条 + 总条数”的截断策略，避免恶意/超大文件把库和内存打爆。

### P1-5 操作日志没有范围归属，无法按范围过滤

`OperationLogEntity` 只有 `userId / operation / operationDesc / result / timestamp`，没有 `company_id`、`organization_id`、操作对象（类型/ID）。§10.4 要求“普通管理员只能查看自己范围内的日志”，但**日志没有范围归属字段就实现不了**。建议：

- 增加 `company_id`、`target_type`、`target_id` 字段，写日志时由 `ScopeContext` 填充；
- 普通管理员默认只能看“自己范围内对象”的日志；如需“自己产生的日志”视图，单独定义；
- 同时注意日志内容本身不能泄露范围外公司名/部门名（§10.4 已提到，写入侧也要控制）。

### P1-6 客户端可见性依赖客户端改造，且缓存失效没有机制

- §9.3 要求客户端能“切换公司、每次只展示所选公司”，但当前 API 的 `organization/root` 一次返回所有根组织，查询接口没有 `companyId` 参数。这是**接口契约变化 + 客户端 UI/协议改造**，不是纯服务端工作。
- §9.5 要求在可见性切换后“生成新的通讯录版本、通知客户端刷新、清缓存”，但服务端目前**没有任何版本号机制**（README 只说客户端本地缓存、先缓存后刷新）。
- 这两项需要在文档里写出具体契约（例如 `/client/visible_companies`、查询接口带 `companyId`、`/client/org_version` + IM 系统通知），并标注客户端排期依赖。否则 §14.6 的验收无法闭环。

### P1-7 高管维度与迁移清单缺口

- `t_executive` 目前是 `employee_id` 单主键的全局表（`ExecutiveEntity`），§10.2 要求增加公司/范围维度，但没有给表结构和“存量高管数据归属哪家公司”的迁移规则（多公司员工尤其无解）。
- §13 数据迁移只覆盖了组织、`admin`、`relationship`、`t_employee.organization_id`、可见性默认值，**完全没有提**：`t_executive`、`t_import_job`、`t_operation_log`、`t_shiro_session`、部门群 `groupId` 的归属。建议补全迁移清单与校验项。

---

## 6. 规则补充（P2）

| # | 问题 | 建议 |
| --- | --- | --- |
| 1 | §6.2 提到“停用部门”，但组织表没有状态字段，也没定义停用语义（停用后能否挂人、客户端是否可见、群是否保留、范围是否仍包含） | 增加 `status` 字段与语义说明；公司停用与部门停用分开定义 |
| 2 | §6.5 要求停用/收回权限立即生效，但现有 Shiro session 是 `globalSessionTimeout=Long.MAX_VALUE` + DB 存储；权限虽每次请求重算，但**被停用的账号只要 session 未失效仍能通过认证**；客户端 session 同样永不过期 | 明确：停用管理员/重置密码时删除其 Shiro session（`DBSessionDao.getActiveSessions()` 可遍历删除）；过滤链增加账号状态校验；客户端侧说明“可见性按请求实时计算”作为兜底 |
| 3 | 授权引用完整性：删除公司/部门、移动部门时 `admin_scope` 会悬空；范围指向的部门被移出公司后语义不清 | 把“删除/移动组织”列入授权一致性校验点，删除前检查 scope 引用，移动后重算有效范围 |
| 4 | §5.5 要求领导必须属于该部门，但现有 `setOrganizationManager` 不校验、`updateOrganization` 会把领导自动加入部门；全局删除时现 `deleteEmployee` 是“拒绝删除”策略 | 明确“领导离岗/移出部门强制换人”；全局删除前清理所有 `managerId` 或沿用拒绝策略并写入文档 |
| 5 | §8.2 越权示例只覆盖“已有上级路径”，缺“路径中间层不存在”的用例 | 管理员导入 `A公司/新中心/研发部/组`（其中“新中心”不存在）时，新建动作会落在范围外祖先下，必须整批失败——建议补成明确用例 |
| 6 | 同一自然人出现在导入文件的多行（不同公司）如何处理？现有实现以手机号建 map，重复即报错 | 明确“一行 = 一条公司任职 + 多部门路径”，跨公司需多行时的合并规则与越权校验 |
| 7 | 使用情况（§10.3）对客户端是否开放？现状 `/api/usage/today` 给 `user:view`，客户端用户可查自己部门，服务层有临时校验 | 明确产品边界；若客户端也要用，规则并入客户端可见性设计 |
| 8 | §13 迁移：现有部署是 jar + config + `data.sql`，`ddl-auto=update` 自动建表，**没有 Flyway**；本次要加表/加列/回填/改语义；“根组织=公司”对“集团→子公司”的存量数据需要人工映射（当前可能只有一个根节点） | 引入 Flyway（或可重复执行的 SQL + 校验 SQL）；补备份/回滚/灰度方案；提供根节点→公司的映射工具或人工确认清单 |
| 9 | §14 验收缺非功能项 | 补：规模/容量（单公司人数、管理员数、范围数量）、分页 count 性能、并发（两人同时移动、导入与手工操作并发）、安全测试矩阵（IDOR、导出、搜索、批量接口、日志泄露）、升级顺序（server/web/客户端）与回滚 |
| 10 | 文档术语“任职/任职关系/雇佣/组织关系”混用 | 增加术语表，与 P0-1 的模型分层对齐 |
| 11 | 管理员“最后一个超管不能停用/降级”需要并发保护（两人同时停用最后两个超管） | 用事务 + 计数校验或数据库约束兜底 |

---

## 7. 对实施顺序的建议（对 §15 的调整）

文档 §15 的九步顺序整体合理，但建议做以下调整：

1. **把“统一范围校验 + 接口权限矩阵”提前到第 1 阶段**。它是所有查询改造的地基，且第 2 阶段要动全部查询接口；先定契约再改代码，避免返工。
2. **把“数据库脚本化（Flyway）+ 迁移可行性验证”提前做 PoC**。在真实客户数据上验证“根组织→公司”映射、`t_relationship` 脏数据、`t_employee` 字段拆分影响面，否则后面的估算会严重偏低。
3. **把“`t_employee` 字段拆分影响面盘点”作为前置任务**（见 P0-2），先出“字段对照表 + 读写路径清单”。
4. **客户端可见性（第 6 步）依赖客户端团队排期，应并行启动**，不要排在最后——否则服务端做完了也验收不了。

**建议分两期交付**（一期内做完风险过于集中）：

- **一期**：多公司数据模型（公司归属 + 任职拆分）+ 管理员账号与范围 + 服务端范围校验 + 后台多角色/祖先只读/导出过滤 + 离职规则。
- **二期**：导入两阶段全量预检 + 客户端可见性与缓存失效 + 高管/日志/使用情况的维度化收尾。

---

## 附录 A：建议补充的接口权限矩阵（草案）

现状（`ShiroConfig`）中 `/** login` 兜底，未列出的接口等于“仅需登录”。以下为改造目标草案：

| 命名空间 | 典型接口 | 主体 | 权限/范围 |
| --- | --- | --- | --- |
| `/api/admin/**` | 管理员增删改、授权、客户端设置、清空数据 | 管理员 | `role=super_admin` |
| `/api/admin/**` | 组织/员工/导入/高管/日志/使用情况 | 管理员 | `role in (super_admin, admin)` + ScopeContext 校验 |
| `/api/client/**` | root/query/query_ex/query_list/search/employees/relationship/query_list | IM 客户端 | `user:view` + 可见性过滤 |
| `/api/client/**` | account | IM 客户端 | `user:view`（管理员资料单独接口） |
| 公共 | login / user_login | 匿名 | — |

必须补齐的现有漏配：`/api/organization/employees`、`/api/organization/batch_employees`、`/api/account` 的语义拆分。

## 附录 B：数据模型草案（供详细设计参考）

```
t_user（沿用/扩展）      account, role(super_admin|admin), status, mobile, email, salt, password_md5
t_admin_scope            id, admin_account, scope_type(company|department), org_id, include_children, creator, create_dt
t_organization（扩展）   id, parent_id, company_id, name, status, ..., sort
t_employee（收敛）       employee_id, name, mobile, email, gender, portrait_url, account_status
t_employment             employee_id, company_id, title, level, job_number, join_time, type, office, ext, city, status, start/end, 唯一(employee_id, company_id)
t_employment_dept        employee_id, company_id, department_id, is_primary, sort, status
t_relationship（保留）   employee_id, organization_id, depth, parent_organization_id, bottom  ← 由 t_employment_dept 同步生成
t_executive（扩展）      employee_id, company_id
t_import_job（扩展）     + operator_account, scope_snapshot; 明细另表 t_import_job_error
t_operation_log（扩展）  + company_id, target_type, target_id
t_organization_visibility 或配置项：客户端可见性（all|own_company）+ version
```

关键索引建议：`t_organization(company_id, parent_id)`、`t_employment(company_id)`、`t_employment_dept(department_id)`、`t_employment_dept(employee_id)`、`t_employee(mobile)`/`(email)` 唯一约束、`t_admin_scope(admin_account)`。

## 附录 C：验收标准补充项

1. 越权测试矩阵：对每个读接口（组织树、详情、搜索、批量、员工关系、使用情况、导出）用范围外 ID 直连，均应 403/空结果；管理员与客户端两种主体分别测。
2. 并发测试：两个管理员同时把同一部门移到不同父节点；导入与手工新增同名部门/同手机号并发；两名超管同时停用对方。
3. 一致性校验任务：`t_relationship` 与 `t_employment_dept` 对账、`member_count` 与关系数对账、`managerId` 必须存在且属于该部门、无有效任职人员不得出现在通讯录。
4. 数据迁移验收：迁移前后人数/部门数一致；每个 `parent_id=0` 节点有且仅映射到一家公司；`bottom=true` 关系与任职记录一一对应；`t_executive`/`t_import_job`/`t_operation_log`/`t_shiro_session` 有明确处置。
5. 会话安全：停用管理员后，其已有 admin session 立即失效；可见性从“全部可见”切换为“本公司可见”后，客户端无法用旧缓存读到已收回数据。
6. 升级与回滚：给出 server/web/客户端的升级顺序、配置兼容项、回滚步骤与数据备份校验。
