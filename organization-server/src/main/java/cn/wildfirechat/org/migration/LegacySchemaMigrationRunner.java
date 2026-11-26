package cn.wildfirechat.org.migration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.sql.DataSource;
import java.sql.Connection;

/**
 * 旧版本 schema 兼容迁移。
 *
 * <p>历史版本使用驼峰列名（如 {@code passwordMd5}、{@code sessionId}、{@code createDt}），
 * 当前实体映射为下划线列名（{@code password_md5}、{@code session_id}、{@code create_dt}）。
 * 直接升级时会出现两类问题：
 * <ul>
 *   <li>旧列有值、新列为 NULL：初始管理员密码读不到，登录失败；</li>
 *   <li>旧列 NOT NULL 且无默认值（典型是 {@code shiro_session.sessionId}）：登录写 session 直接报错。</li>
 * </ul>
 * 这里做幂等兼容处理：把旧列数据补到新列，并尽量把旧 NOT NULL 列放宽为可空。
 * 所有操作都容忍“旧列不存在”（全新库），失败只告警不阻塞启动。
 */
@Component
@Order(0)
public class LegacySchemaMigrationRunner implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LegacySchemaMigrationRunner.class);

    @Autowired
    @Qualifier("primaryDataSource")
    private DataSource primaryDataSource;

    private JdbcTemplate jdbcTemplate;

    @PostConstruct
    private void init() {
        jdbcTemplate = new JdbcTemplate(primaryDataSource);
    }

    @Override
    public void run(ApplicationArguments args) {
        migrate();
    }

    /** 供测试/手动调用；幂等 */
    public void migrate() {
        // 1. 旧 camelCase 列 -> 新下划线列
        copyColumn("t_user", "password_md5", "passwordMd5");
        copyColumn("t_organization", "create_dt", "createDt");
        copyColumn("t_organization", "update_dt", "updateDt");
        copyColumn("t_organization", "portrait_url", "portraitUrl");
        copyColumn("t_employee", "portrait_url", "portraitUrl");
        copyColumn("t_optlog", "operation_desc", "operationDesc");
        copyColumn("t_relationship", "create_dt", "createDt");
        copyColumn("t_relationship", "update_dt", "updateDt");

        // 2. 旧 shiro_session.sessionId 是 NOT NULL 主键，登录写会话会失败：放宽为可空
        relaxLegacySessionIdColumn();
    }

    private void copyColumn(String table, String targetColumn, String legacyColumn) {
        try {
            int updated = jdbcTemplate.update("update " + table + " set " + targetColumn + " = " + legacyColumn
                    + " where " + targetColumn + " is null and " + legacyColumn + " is not null");
            if (updated > 0) {
                LOG.warn("legacy schema migrated: {}.{} -> {} , rows: {}", table, legacyColumn, targetColumn, updated);
            }
        } catch (Exception e) {
            // 全新库没有旧列，属于正常情况
            LOG.debug("legacy column {}.{} not present: {}", table, legacyColumn, e.getMessage());
        }
    }

    private void relaxLegacySessionIdColumn() {
        if (!columnExists("select sessionId from shiro_session where 1 = 0")) {
            return;
        }
        String product = databaseProductName();
        String sql;
        if (product.contains("H2")) {
            sql = "alter table shiro_session alter column sessionId set null";
        } else if (product.contains("MySQL") || product.contains("MariaDB")) {
            sql = "alter table shiro_session modify column sessionId varchar(128) null default null";
        } else {
            // 达梦/Oracle 风格
            sql = "alter table shiro_session modify sessionId varchar(128) null";
        }
        try {
            jdbcTemplate.execute(sql);
            LOG.warn("legacy schema migrated: shiro_session.sessionId relaxed to nullable (db={})", product);
        } catch (Exception e) {
            LOG.warn("legacy shiro_session.sessionId exists but relaxing failed (db={}): {}", product, e.getMessage());
        }
    }

    private boolean columnExists(String probeSql) {
        try {
            jdbcTemplate.queryForList(probeSql);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String databaseProductName() {
        try (Connection connection = primaryDataSource.getConnection()) {
            return connection.getMetaData().getDatabaseProductName();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
