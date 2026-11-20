# 多公司多管理员测试方案与执行报告

对应实现：分支 `feat/multi-company-multi-admin`。
关联文档：`multi-company-multi-admin-product-design.md`（产品设计）、`multi-company-multi-admin-design-review.md`（评审）、`multi-company-multi-admin-detailed-design.md`（详细设计）。

---

## 1. 结论摘要

| 项目 | 结果 |
| --- | --- |
| 自动化用例 | **97 个，全部通过**（`mvn test`：Tests run: 97, Failures: 0, Errors: 0） |
| 测试分层 | 纯单元（范围模型 / Shiro 授权映射）+ 服务层集成（H2 真实 JPA/SQL + 模拟登录主体）+ 迁移/导入集成 |
| 本轮发现并修复缺陷 | **3 个**（初始管理员脚本列名、全局删除对非高管报错、旧 admin 角色迁移被跳过） |
| 未自动化、需联调/手工验证 | 真实 IM 副作用、Web 页面交互、真实 MySQL/达梦升级、并发、性能、HTTP 层权限矩阵（见 §4.10、§6） |

测试策略的核心取舍：**不把 JPA/H2/SQL/迁移 mock 掉**。本次改动最大的风险是表结构、原生 SQL（`IN (?)` 集合参数）、多数据库方言和存量数据回填，这些只有跑真实 Spring 上下文才有意义；因此用 H2 内存库（MySQL 兼容模式）+ 模拟 Shiro 主体，覆盖从 HTTP 之外的完整服务链路。

---

## 2. 测试环境

| 项 | 说明 |
| --- | --- |
| JDK / Maven | JDK 21 运行、编译目标 JDK 8；Maven 3.9.x |
| 数据库 | H2 2.x 内存库（`MODE=MySQL;DATABASE_TO_LOWER=TRUE`），三个数据源分别指向独立内存库（primary / secondary / im） |
| 外部依赖 | IM 服务、OSS 用无效地址/关闭配置；不发起真实外部调用 |
| 登录态 | `ThreadContext.bind(mock(Subject))`：管理员主体（可授予 `user:admin`）、客户端主体（员工 ID） |
| 前端 | `npm run build`（Webpack 编译 + 拷贝到 server static） |

运行命令：

```bash
cd organization-server
mvn test                                  # 全量自动化用例
mvn -DskipTests package                   # 后端打包
cd ../organization-web && npm run build   # 管理后台构建
```

---

## 3. 测试分层与自动化落点

| 层 | 测试类 | 数量 | 覆盖目标 |
| --- | --- | --- | --- |
| 范围模型单元 | `ScopeContextTests` | 7 | `ScopeContext` / `ReadScope` 的权限语义（默认拒绝、祖先只读、平台全量、只读管理员、客户端可见性） |
| 范围解析单元 | `ScopeServiceScopeTests` | 11 | 公司/部门/多范围并集、停用账号、无范围、悬空授权、客户端 all/own_company/外部人员 |
| 认证授权单元 | `PasswordRealmTests` | 8 | 三角色 → 权限集、停用账号无权限且登录失败、未知账号、返回加盐凭据 |
| 服务层集成 | `ServiceScopeEnforcementH2Tests` | 29 | 组织/员工/高管/日志/导入任务的读写范围、公司离职、客户端可见性、版本号 |
| 管理员管理 | `AdminManageH2Tests` | 11 | 管理员增删改停用、范围授权、最后超管保护、重置密码、客户端设置、公司创建、`me` |
| 迁移集成 | `DataMigrationBackfillTests` | 4 | V1 公司归属、V2 角色映射、V3 任职回填（多公司/无关系兜底/幂等） |
| 导入预检集成 | `ImportPrecheckH2Tests` | 19 | 表头/字段/重复/资料冲突/密码/工号/范围/根公司/多部门/跨公司 |
| 上下文与仓储 | `MultiCompanyH2IntegrationTests` | 5 | 三数据源上下文、DDL、迁移版本、组织树缓存、任职/范围表读写、原生 SQL 集合参数 |
| 既有回归 | `EmployeeSearchRepositoryTests` | 3 | 原有员工搜索仓储 |

合计 **97** 个用例。

---

## 4. 用例矩阵

> 结果列：✅ 本轮通过（自动化）。所有用例均可在 CI 重复执行。

### 4.1 管理员认证与角色（AUTH）

| 编号 | 用例 | 预期 | 自动化落点 | 结果 |
| --- | --- | --- | --- | --- |
| AUTH-01 | 超管权限集 | 含 `user:view/admin/super` | `PasswordRealmTests.superAdminHasSuperPermission` | ✅ |
| AUTH-02 | 普通管理员权限集 | 含 view/admin，不含 super | `normalAdminHasAdminButNotSuperPermission` | ✅ |
| AUTH-03 | 只读管理员权限集 | 仅 view | `viewerOnlyHasViewPermission` | ✅ |
| AUTH-04 | 停用账号授权 | 权限集为空 | `disabledAccountHasNoPermissions` | ✅ |
| AUTH-05 | 未知账号授权 | 权限集为空 | `unknownAccountHasNoPermissions` | ✅ |
| AUTH-06 | 停用账号登录 | 抛 `LockedAccountException` | `disabledAccountCannotLogin` | ✅ |
| AUTH-07 | 未知账号登录 | 返回 null | `unknownAccountLoginReturnsNull` | ✅ |
| AUTH-08 | 正常账号登录 | 返回密文与盐、principal 正确 | `enabledAccountLoginReturnsSalt` | ✅ |

### 4.2 范围解析（SCOPE）

| 编号 | 用例 | 预期 | 自动化落点 | 结果 |
| --- | --- | --- | --- | --- |
| SCOPE-01 | 超管范围 | 平台全量、可管理任意组织 | `superAdminGetsPlatformScope` | ✅ |
| SCOPE-02 | 只读管理员范围 | 平台可见但不可写 | `viewerGetsReadOnlyPlatformScope` | ✅ |
| SCOPE-03 | 停用管理员范围 | 空范围（默认拒绝） | `disabledAdminGetsEmptyScope` | ✅ |
| SCOPE-04 | 无授权管理员 | 看不到任何数据 | `adminWithoutScopeSeesNothing` | ✅ |
| SCOPE-05 | 公司范围 | 含整棵子树与未来新增部门 | `companyScopeCoversWholeSubtreeAndFutureDepartments` | ✅ |
| SCOPE-06 | 部门范围 | 祖先只读、同级不可见、无公司管理权 | `departmentScopeMakesAncestorsNavOnly` | ✅ |
| SCOPE-07 | 多范围并集 | 并集可管理；共同祖先仍只读 | `multipleScopesAreUnion` | ✅ |
| SCOPE-08 | 悬空授权 | 忽略，不影响其它范围 | `danglingScopeIsIgnored` | ✅ |
| SCOPE-09 | 客户端 all 模式 | 全部可见（兼容旧行为） | `clientVisibilityAllKeepsLegacyBehaviour` | ✅ |
| SCOPE-10 | 客户端 own_company | 只可见有效任职公司 | `clientVisibilityOwnCompanyUsesActiveEmployments` | ✅ |
| SCOPE-11 | 外部人员 own_company | 无任何可见组织 | `externalUserSeesNothingInOwnCompanyMode` | ✅ |
| SCOPE-12 | ScopeContext 语义 | 平台/只读/空/祖先/并集 | `ScopeContextTests`（7 个用例） | ✅ |

### 4.3 组织读写与祖先只读（ORG）

| 编号 | 用例 | 预期 | 自动化落点 | 结果 |
| --- | --- | --- | --- | --- |
| ORG-01 | 部门管理员看根公司 | 仅可见公司，`navOnly=true`，无领导/人数/群 | `departmentAdminSeesOnlyVisibleRootCompanyWithNavOnlyFields` | ✅ |
| ORG-02 | 公司管理员看本公司 | 全字段可见 | `companyAdminSeesCompanyWithFullFields` | ✅ |
| ORG-03 | 祖先组织详情 | 导航字段，人员/下级为空 | `ancestorOrganizationDetailIsNavigationOnly` | ✅ |
| ORG-04 | 范围内部门详情 | 返回成员与下级 | `scopedDepartmentReturnsMembersAndChildren` | ✅ |
| ORG-05 | 范围外组织读 | 详情/组织成员/批量成员/使用情况拒绝；搜索过滤为空 | `outOfScopeOrganizationReadsAreDenied` | ✅ |
| ORG-06 | 范围外组织写 | 建/改/删/移动/设领导/群操作全部拒绝 | `outOfScopeOrganizationWritesAreDenied` | ✅ |
| ORG-07 | 普通管理员建根公司 | 拒绝 | `normalAdminCannotCreateRootCompany` | ✅ |
| ORG-08 | 范围内组织写 | 建部门成功且 companyId/orgType 正确；改名成功；删空部门成功 | `inScopeOrganizationWritesSucceed` | ✅ |
| ORG-09 | 设置部门领导 | 领导必须是该部门在职员工 | `setManagerRequiresEmployeeInDepartment` | ✅ |
| ORG-10 | 通讯录版本号 | 组织变更后自增 | `organizationWritesBumpClientOrgVersion` | ✅ |
| ORG-11 | 组织树缓存 | companyId/祖先/子树/是否公司 | `organizationTreeCacheComputesCompanyAncestorsAndSubtree` | ✅ |
| ORG-12 | 组织/范围表持久化 | company_id/org_type/admin_scope 落库正确 | `adminScopeAndOrganizationCompanyAttributionPersist` | ✅ |

### 4.4 员工与任职（EMP）

| 编号 | 用例 | 预期 | 自动化落点 | 结果 |
| --- | --- | --- | --- | --- |
| EMP-01 | 范围内员工读 | 可读详情，companyId/主部门正确 | `employeeReadsAreScoped` | ✅ |
| EMP-02 | 范围外员工读 | 详情/关系拒绝；关键字搜索过滤为空；按部门查询拒绝 | `employeeReadsAreScoped` | ✅ |
| EMP-03 | 批量查询 | 过滤掉范围外员工 | `batchEmployeeQueryFiltersOutOfScope` | ✅ |
| EMP-04 | 多公司员工视图 | 取可见公司的任职，不泄露其它公司职位/工号 | `employeeViewChoosesVisibleCompanyAndHidesOtherCompanyEmployment` | ✅ |
| EMP-05 | 全局资料可编辑判定 | 公司级管理员可编辑单公司员工；部门级/跨公司只读；超管可编辑 | `globalProfileEditableOnlyForSingleCompanyManagedByCurrentAdmin` | ✅ |
| EMP-06 | 员工组织关系 | 只返回可读组织的关系 | `employeeRelationshipsFilteredToReadableOrganizations` | ✅ |
| EMP-07 | 调部门（范围内） | 部门任职/关系/主部门镜像同步 | `moveEmployeeWithinCompanySucceedsAndKeepsScopedRelationships` | ✅ |
| EMP-08 | 调部门（范围外） | 拒绝 | `moveEmployeeToOutOfScopeDepartmentIsDenied` | ✅ |
| EMP-09 | 移出最后一个部门 | 自动结束该公司任职，其它公司保留 | `removeLastDepartmentInCompanyEndsEmploymentAndKeepsOtherCompany` | ✅ |
| EMP-10 | 本公司离职（多公司） | 仅结束该公司；其它公司任职/关系保留 | `leaveCompanyKeepsImUserWhenOtherCompanyActive` | ✅ |
| EMP-11 | 本公司离职（部门级管理员） | 要求公司范围，拒绝 | `leaveCompanyRequiresWholeCompanyScope` | ✅ |
| EMP-12 | 全局删除 | 仅超管；删除员工/任职/关系 | `globalDeleteIsSuperAdminOnly` | ✅ |
| EMP-13 | 只读管理员写操作 | 拒绝 | `viewerIsReadOnly` | ✅ |
| EMP-14 | 任职表读写 | 状态、主部门、按公司/员工查询 | `employmentRoundTripAndActiveCompanyQueries` | ✅ |

### 4.5 客户端可见性（CLI）

| 编号 | 用例 | 预期 | 自动化落点 | 结果 |
| --- | --- | --- | --- | --- |
| CLI-01 | all 模式 | 客户端可看全部公司/员工 | `clientAllVisibleModeKeepsLegacyBehaviour` | ✅ |
| CLI-02 | own_company 模式 | 仅本公司（含同级部门），他公司拒绝 | `clientOwnCompanyModeOnlySeesOwnCompany` | ✅ |
| CLI-03 | 多公司员工 | 两家公司都可切换查看 | `clientWithMultipleCompaniesSeesBothCompanies` | ✅ |
| CLI-04 | 外部人员 | 根公司为空、搜索为空、详情拒绝 | `externalClientWithoutEmploymentSeesNothingInOwnCompanyMode` | ✅ |
| CLI-05 | 客户端 ReadScope 映射 | all / own_company 两种 | `ScopeContextTests.readScopeForClientVisibility` | ✅ |

### 4.6 高管 / 日志 / 导入任务（EXEC-LOG-JOB）

| 编号 | 用例 | 预期 | 自动化落点 | 结果 |
| --- | --- | --- | --- | --- |
| EXEC-01 | 高管列表按范围过滤 | 只返回范围内员工 | `executiveListIsScoped` | ✅ |
| LOG-01 | 日志按可见公司过滤 | 可见公司 + 平台日志，不见其它公司 | `operationLogsAreScopedByVisibleCompany` | ✅ |
| JOB-01 | 导入任务归属 | 普通管理员只能查自己的；超管可查全部 | `importJobCanOnlyBeQueriedByItsOwner` | ✅ |

### 4.7 管理员管理（ADM）

| 编号 | 用例 | 预期 | 自动化落点 | 结果 |
| --- | --- | --- | --- | --- |
| ADM-01 | 创建管理员并授权 | 账号/角色/范围落库，列表返回范围名称 | `createAdminWithScopesAndList` | ✅ |
| ADM-02 | 提升为超管 | 角色变更且范围授权被清理 | `promoteAdminToSuperAdminClearsScopes` | ✅ |
| ADM-03 | 最后一个超管保护 | 降级/停用/删除均拒绝；有第二名超管时允许 | `cannotDisableOrDeleteTheLastSuperAdmin` | ✅ |
| ADM-04 | 重置密码 | 密文/盐变化 | `resetPasswordChangesPasswordHash` | ✅ |
| ADM-05 | 范围授权仅限普通管理员 | 平台角色拒绝 | `scopesCanOnlyBeSetForNormalAdminRole` | ✅ |
| ADM-06 | 授权组织校验 | 不存在的组织拒绝 | `scopeAssignmentRejectsUnknownOrganization` | ✅ |
| ADM-07 | 客户端可见性配置 | 读写正确、版本号自增、非法值回落 all | `clientVisibilityConfigAndOrgVersion` | ✅ |
| ADM-08 | 创建公司 | 仅超管；companyId/orgType 正确、版本号自增 | `onlySuperAdminCanCreateCompany` | ✅ |
| ADM-09 | 公司列表范围 | 普通管理员只看可见公司，超管看全部 | `listCompaniesIsScoped` | ✅ |
| ADM-10 | `me` 接口 | 返回角色/超管标记/范围 | `meReturnsRoleAndScopes` | ✅ |
| ADM-11 | 只读管理员管理接口 | 拒绝 | `viewerCannotManageAdmins` | ✅ |

### 4.8 数据迁移（MIG）

| 编号 | 用例 | 预期 | 自动化落点 | 结果 |
| --- | --- | --- | --- | --- |
| MIG-01 | 公司归属 + 角色 + 任职回填 | 公司/部门 companyId、orgType 正确；旧 admin→超管、旧 user→只读；任职字段/主部门正确 | `backfillsCompanyAttributionRolesAndEmployments` | ✅ |
| MIG-02 | 多公司旧员工 | 每家公司一条雇佣关系、各自主部门 | `multiCompanyLegacyEmployeeGetsOneEmploymentPerCompany` | ✅ |
| MIG-03 | 迁移幂等 | 重复执行不产生重复数据；版本表正确 | `migrationIsIdempotent` | ✅ |
| MIG-04 | 无关系员工回填 | 用旧 organizationId 兜底生成部门任职 | `employeeWithoutRelationshipIsBackfilledFromLegacyOrganizationId` | ✅ |
| MIG-05 | 迁移版本/初始化 | 启动后 V1-V3 已执行，`data.sql` 初始超管存在 | `contextLoadsAndMigrationsApplied` | ✅ |
| MIG-06 | 上下文与 DDL | 三数据源启动、全表建表成功 | `MultiCompanyH2IntegrationTests` | ✅ |

### 4.9 导入预检（IMP）

| 编号 | 用例 | 预期 | 自动化落点 | 结果 |
| --- | --- | --- | --- | --- |
| IMP-01 | 正常文件 | 零错误，已有部门解析为已有组织 | `validFilePassesPrecheck` | ✅ |
| IMP-02 | 必填缺失 | 错误带行号+字段 | `missingRequiredFieldIsReportedWithRowNumber` | ✅ |
| IMP-03 | 文件内手机号重复 | 报错 | `duplicateMobileInFileIsReported` | ✅ |
| IMP-04 | 部门越权 | 报错 | `departmentAdminCannotImportIntoOutOfScopeDepartment` | ✅ |
| IMP-05 | 祖先下新建部门 | 报错「无权在…下创建」 | `departmentAdminCannotCreateDepartmentUnderAncestor` | ✅ |
| IMP-06 | 范围内新建部门 | 零错误且生成组织计划 | `departmentAdminCanCreateDepartmentUnderManagedScope` | ✅ |
| IMP-07 | 普通管理员建公司 | 报错 | `departmentAdminCannotCreateRootCompany` | ✅ |
| IMP-08 | 已有人员资料不一致 | 报错 | `existingEmployeeWithDifferentProfileIsRejected` | ✅ |
| IMP-09 | 已有人员带密码 | 报错（不能覆盖密码） | `passwordForExistingEmployeeIsRejected` | ✅ |
| IMP-10 | 表头错误 | 报错 | `wrongHeaderIsRejected` | ✅ |
| IMP-11 | 同一部门多负责人 | 报错 | `managerConflictInFileIsRejected` | ✅ |
| IMP-12 | 已有人员同资料 | 允许关联并标记 existingEmployeeId | `existingEmployeeWithSameProfileCanBeLinked` | ✅ |
| IMP-13 | 级别/入职时间格式 | 报错 | `levelAndJoinTimeFormatIsReported` | ✅ |
| IMP-14 | 工号库内冲突 | 报错 | `jobNumberConflictInDatabaseIsReported` | ✅ |
| IMP-15 | 多部门+负责人一一对应 | 通过并记录负责人路径 | `multiDepartmentWithManagerMappingPasses` | ✅ |
| IMP-16 | 文件内用户ID重复 | 报错 | `duplicateUserIdInFileIsReported` | ✅ |
| IMP-17 | 空数据文件 | 报错 | `emptyDataRowsIsReported` | ✅ |
| IMP-18 | 超管跨公司导入 | 通过并解析两家公司 | `superAdminCanImportAcrossCompanies` | ✅ |
| IMP-19 | 部门管理员跨公司导入 | 拒绝 | `departmentAdminCannotImportIntoAnotherCompany` | ✅ |

### 4.10 手工 / 联调用例（MANUAL，需环境）

| 编号 | 用例 | 前置 | 步骤/预期 | 状态 |
| --- | --- | --- | --- | --- |
| MAN-01 | 新建员工创建 IM 用户 | 可用 IM 服务 | 组织页新增员工 → IM 后台出现用户、资料/手机同步正确 | 待联调 |
| MAN-02 | 修改全局资料同步 IM | 可用 IM 服务 | 单公司员工改名/手机 → IM 资料同步；跨公司员工普通管理员不可改 | 待联调 |
| MAN-03 | 关联已有人员不改 IM/密码 | 可用 IM 服务 + 两个公司 | 关联后 IM 资料与密码不变 | 待联调 |
| MAN-04 | 部门群创建/修复/解散 | 可用 IM 服务 | 建群成员正确、领导为群主；修复补齐差异成员 | 待联调 |
| MAN-05 | 离职删 IM 用户 | 可用 IM 服务 | 最后一家公司离职 → IM 用户被删除；失败时任务报错可重试 | 待联调 |
| MAN-06 | 离职失败补偿 | 人为让 IM 删除失败 | 返回明确失败提示，不报「完全成功」，数据可重试 | 待联调 |
| MAN-07 | 导入执行全流程 | 可用 IM 服务 | 预检通过 → 建组织/人员/任职/领导 → 进度与人数正确 | 待联调 |
| MAN-08 | 导入执行部分失败 | 构造 IM 失败行 | 失败行进入失败明细，成功行不回滚，任务状态为失败并提示行数 | 待联调 |
| MAN-09 | 管理员页交互 | 浏览器 | 新建/编辑/停用/删除/重置密码/范围授权树/建公司 | 待手工 |
| MAN-10 | 客户端设置页 | 浏览器 | 切换 all/own_company、版本号变化、刷新后生效 | 待手工 |
| MAN-11 | 角色菜单与直达 URL | 浏览器 | 普通管理员看不到管理员/客户端设置菜单；直达 URL 被服务端拒绝 | 待手工 |
| MAN-12 | 离职弹窗 | 浏览器 | 移出部门/本公司离职/全局删除按角色展示，无「手动删 IM」勾选 | 待手工 |
| MAN-13 | 跨公司员工只读提示 | 浏览器 | 只读提示出现，姓名/手机/邮箱字段禁用，保存被服务端拒绝 | 待手工 |
| MAN-14 | 导入预检错误展示 | 浏览器 | 错误表格按行号/字段/原因展示，可分页加载 | 待手工 |
| MAN-15 | 真实 MySQL 升级迁移 | MySQL 8 + 存量数据 | 备份 → 启动 → 校验公司归属/任职/角色/人数；回滚可用 | 待执行 |
| MAN-16 | 达梦升级迁移 | 达梦环境 | 同上（方言/DDL 差异重点验证） | 待执行 |
| MAN-17 | 并发移动部门 | 两个管理员同时操作 | 不出现脏关系/人数错乱；失败方有明确错误 | 待执行 |
| MAN-18 | 导入与手工操作并发 | 导入执行时手工建同名部门/同手机号 | 不产生重复数据（当前预检+执行间存在窗口，需验证） | 待执行 |
| MAN-19 | 越权矩阵（HTTP 层） | nginx/服务 | 逐个接口用范围外 ID 直连：管理端 14、客户端空/14；含批量与导出 | 待执行 |
| MAN-20 | 大数据量 | 千级组织/万级人员 | 组织树、搜索、分页、导入预检耗时在可接受范围 | 待执行 |

---

## 5. 本轮执行结果

### 5.1 自动化

```
mvn test  →  Tests run: 97, Failures: 0, Errors: 0, Skipped: 0   BUILD SUCCESS
mvn -DskipTests package → BUILD SUCCESS
```

### 5.2 前端构建

```
npm run build → DONE Build complete / Copied dist/ 到 server static
```

### 5.3 本轮发现并修复的缺陷

| 编号 | 严重度 | 问题 | 原因 | 修复 |
| --- | --- | --- | --- | --- |
| BUG-01 | 高 | 首次部署没有初始管理员 | `data.sql` 列名写成 `passwordMd5`，与 JPA 列 `password_md5` 不符，插入被 `continue-on-error` 静默吞掉 | 修正列名；H2 集成测试校验 `admin` 账号存在 |
| BUG-02 | 高 | 全局删除非高管员工时报服务器异常 | Spring Data JPA `deleteById` 在记录不存在时抛 `EmptyResultDataAccessException`，而 `t_executive` 里通常没有该员工 | 改为 `findById(...).ifPresent(delete)`；`globalDeleteIsSuperAdminOnly` 覆盖 |
| BUG-03 | 高 | 存量库升级后旧 `admin` 账号不会变成超管 | 新普通管理员角色也叫 `admin`，V2 迁移把它当“已是新角色”跳过 | V2 对非 super/viewer 角色统一映射：`admin`→超管，其余→只读；靠版本号保证只跑一次；迁移测试覆盖 |

### 5.4 测试暴露的实现细节问题（未改代码，已记录）

- **越权拒绝的返回形式不统一**：部分读接口返回 `ERROR_NO_RIGHT`，部分写接口抛 `ScopeDeniedException`（HTTP 层统一转 14，行为正确），但直接调用服务层的行为不一致。测试用「二者皆可」的断言兜住；建议后续统一为返回 `RestResult`。
- **跨范围关键字搜索返回空列表而不是报错**：这是有意的过滤语义（避免泄露对象是否存在），测试已按此断言，需在接口文档中写明。

---

## 6. 覆盖分析与残余风险

| 风险 | 当前覆盖 | 建议 |
| --- | --- | --- |
| IM 外部副作用（建号/销号/群/资料同步） | 未自动化（需要真实 IM 或可注入的 IM 客户端） | 联调清单 MAN-01~08；后续可把 IM 调用抽成可注入接口后补 mock 测试 |
| 真实 MySQL/达梦 DDL 与迁移 | 仅 H2（MySQL 兼容模式） | MAN-15/16；建议在 CI 增加一个 MySQL service 容器跑迁移冒烟 |
| 前端交互 | 只验证构建成功 | MAN-09~14；建议引入 Playwright/Cypress 冒烟 |
| HTTP 层权限矩阵（Shiro 规则） | 单元/服务层覆盖，未做过滤器级测试 | MAN-19；可加「启动时打印全部 URL→权限规则」自检，或为 ShiroConfig 增加规则完整性测试 |
| 并发 | 未覆盖 | MAN-17/18；建议加乐观锁/唯一约束后再补并发测试 |
| 性能 | 未覆盖 | MAN-20；大组织下 `IN (?)` 范围过滤与导入预检是重点 |
| 回滚 | 未验证 | 保留旧列镜像、迁移器幂等；MAN-15 需实际演练 |

---

## 7. 后续测试工作建议（优先级）

1. **IM 抽象 + mock 测试**：把 `UserAdmin/GroupAdmin` 调用收敛到一个可注入的 `ImClient`，补齐建号、销号、群同步、离职删号的自动化用例（同时解决 MAN-06 补偿逻辑验证）。
2. **HTTP 层越权矩阵自动化**：用 MockMvc + 真实 Shiro 过滤器链，按「接口 × 主体 × 范围」遍历，防止后续新增接口漏配权限。
3. **MySQL 迁移冒烟**：CI 起 MySQL 容器，跑「空库初始化 + 存量数据升级 + 回滚」三条路径。
4. **并发用例**：移动部门、导入与手工写并发、两超管互停，配合数据库唯一约束与幂等键。
5. **前端冒烟**：管理员授权页、导入错误页、离职弹窗三条主链路。
