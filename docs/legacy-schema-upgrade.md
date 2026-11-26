# 旧库升级兼容说明（admin 登录失败 / session 写入失败）

## 现象

- `admin / admin123` 登录失败；
- 登录接口返回 `{"code":4,"message":"服务器异常"}`；
- 日志里出现：

```
Caused by: java.sql.SQLException: Field 'sessionId' doesn't have a default value
```

## 原因

老版本使用的列名是驼峰（`passwordMd5`、`sessionId`、`createDt`、`updateDt`、`portraitUrl`、`operationDesc`），
当前实体映射为下划线（`password_md5`、`session_id`、`create_dt`、`update_dt`、`portrait_url`、`operation_desc`）。

老库直接升级会出现两个问题：

1. `t_user.password_md5` 为 NULL，而旧密码在 `t_user.passwordMd5` 里 → 登录密码校验失败；
2. `shiro_session.sessionId` 是旧主键且 `NOT NULL` 无默认值，新代码只写 `session_id` → 登录写 session 直接报错。

## 新版本的自动兼容

当前版本启动时会执行 `LegacySchemaMigrationRunner`（幂等）：

- 把旧列数据补到新列：`password_md5`、`create_dt`、`update_dt`、`portrait_url`、`operation_desc`；
- 把 `shiro_session.sessionId` 放宽为可空（MySQL/H2/达梦分别适配），使登录写会话不再失败。

全新库没有旧列，迁移器会自动跳过，不影响启动。

## 手工处理（旧 jar 或想彻底清理旧列时）

> 操作前先备份数据库。

```sql
-- 1) 备份
CREATE TABLE bak_t_user_YYYYMMDD AS SELECT * FROM t_user;
CREATE TABLE bak_shiro_session_YYYYMMDD AS SELECT * FROM shiro_session;
CREATE TABLE bak_t_organization_YYYYMMDD AS SELECT * FROM t_organization;
CREATE TABLE bak_t_relationship_YYYYMMDD AS SELECT * FROM t_relationship;
CREATE TABLE bak_t_optlog_YYYYMMDD AS SELECT * FROM t_optlog;

-- 2) 旧列数据补到新列（幂等，可在升级前执行）
UPDATE t_user         SET password_md5   = passwordMd5   WHERE password_md5   IS NULL AND passwordMd5   IS NOT NULL;
UPDATE t_organization SET create_dt      = createDt      WHERE create_dt      IS NULL AND createDt      IS NOT NULL;
UPDATE t_organization SET update_dt      = updateDt      WHERE update_dt      IS NULL AND updateDt      IS NOT NULL;
UPDATE t_organization SET portrait_url   = portraitUrl   WHERE portrait_url   IS NULL AND portraitUrl   IS NOT NULL;
UPDATE t_employee     SET portrait_url   = portraitUrl   WHERE portrait_url   IS NULL AND portraitUrl   IS NOT NULL;
UPDATE t_optlog       SET operation_desc = operationDesc WHERE operation_desc IS NULL AND operationDesc IS NOT NULL;
UPDATE t_relationship SET create_dt      = createDt      WHERE create_dt      IS NULL AND createDt      IS NOT NULL;
UPDATE t_relationship SET update_dt      = updateDt      WHERE update_dt      IS NULL AND updateDt      IS NOT NULL;

-- 3) 处理旧 session 主键（二选一）
-- 3.1 放宽为可空（推荐，保留旧列）
ALTER TABLE shiro_session MODIFY COLUMN sessionId varchar(128) NULL DEFAULT NULL;
-- 3.2 或直接删除旧列（先确认已经备份）
-- ALTER TABLE shiro_session DROP COLUMN sessionId;

-- 4) 清理无效旧会话（可选）
DELETE FROM shiro_session WHERE session_id IS NULL OR session_id = '';

-- 5) 确认管理员密码已在新列
SELECT account, role, (password_md5 IS NOT NULL) AS has_password FROM t_user;
```

处理完成后重启服务，用 `admin / admin123` 登录，并**立即修改默认密码**。

## 全新部署

`data.sql` 已修正为写入新列 `password_md5`，初始账号：

```
账号：admin
密码：admin123
```

登录后请立刻修改密码。

生产环境建议在初始化完成后把 `spring.sql.init.mode` 改为 `false`（或删除 `data.sql` 初始化），
避免每次启动都尝试插入默认管理员。

## 高管表按公司维度升级（不迁移历史高管数据）

多公司版本中 `t_executive` 主键从 `employee_id` 改为 `(employee_id, company_id)`，
历史高管数据**不做迁移**。升级前需要删除旧表，启动后由 Hibernate 自动创建新表：

```sql
-- 旧表结构不兼容，直接删除（如需保留旧数据，可先改名备份）
DROP TABLE IF EXISTS t_executive;
-- 可选：保留旧数据备份
-- RENAME TABLE t_executive TO bak_t_executive_YYYYMMDD;
```

删除后重启服务，`t_executive` 会按新结构自动创建：

```sql
CREATE TABLE t_executive (
  employee_id varchar(64) NOT NULL,
  company_id int NOT NULL,
  created_at bigint,
  PRIMARY KEY (employee_id, company_id)
);
```

高管需要在管理后台「高管管理」中按公司重新维护。
