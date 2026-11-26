package cn.wildfirechat.org;

import cn.wildfirechat.org.migration.LegacySchemaMigrationRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 旧版 schema 兼容迁移测试。
 *
 * <p>模拟历史库：表里存在驼峰旧列（passwordMd5/createDt/sessionId），新列（password_md5/create_dt）
 * 为 NULL 或旧列 NOT NULL 导致写入失败；迁移器启动后应把数据补到新列、并把旧 NOT NULL 列放宽。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.hikari.jdbc-url=jdbc:h2:mem:org_legacy_schema;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.datasource.hikari.username=sa",
        "spring.datasource.hikari.password=",
        "spring.datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.datasource.hikari.maximum-pool-size=4",
        "spring.secondary-datasource.hikari.jdbc-url=jdbc:h2:mem:org_legacy_secondary;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.secondary-datasource.hikari.username=sa",
        "spring.secondary-datasource.hikari.password=",
        "spring.secondary-datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.im-datasource.hikari.jdbc-url=jdbc:h2:mem:org_legacy_im;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.im-datasource.hikari.username=sa",
        "spring.im-datasource.hikari.password=",
        "spring.im-datasource.hikari.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect.storage_engine=",
        "spring.jpa.show-sql=false",
        "spring.sql.init.mode=never",
        "spring.jpa.defer-datasource-initialization=true",
        "im.admin_id=admin",
        "im.admin_url=http://127.0.0.1:18080",
        "im.admin_secret=test_secret",
        "im.usage.timezone=Asia/Shanghai",
        "im.session.timestamp-unit=auto",
        "media.server.media_type=-1",
        "media.server_url=",
        "media.access_key=",
        "media.secret_key=",
        "media.bucket_name=",
        "media.bucket_domain=",
        "organization.sync_user_mobile=true",
        "organization.allow_external_staff_access=true",
        "wfc.all_client_support_ssl=false",
        "server.port=0"
})
class LegacySchemaMigrationTests {

    @Autowired
    private LegacySchemaMigrationRunner legacySchemaMigrationRunner;
    @Autowired
    @Qualifier("primaryDataSource")
    private DataSource primaryDataSource;

    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate = new JdbcTemplate(primaryDataSource);
        jdbcTemplate.update("delete from t_user");
        jdbcTemplate.update("delete from shiro_session");
        jdbcTemplate.update("delete from t_organization");
        dropColumnIfExists("t_user", "passwordMd5");
        dropColumnIfExists("shiro_session", "sessionId");
        dropColumnIfExists("t_organization", "createDt");
    }

    private void dropColumnIfExists(String table, String column) {
        try {
            jdbcTemplate.execute("alter table " + table + " drop column " + column);
        } catch (Exception ignored) {
        }
    }

    @Test
    void copiesLegacyPasswordColumn() {
        jdbcTemplate.execute("alter table t_user add column passwordMd5 varchar(128)");
        jdbcTemplate.update("insert into t_user(account, mobile, email, role, salt, passwordMd5)"
                + " values('legacy_admin', '13900001111', 'legacy@example.com', 'admin', 'salt', 'hash-value')");

        legacySchemaMigrationRunner.migrate();

        assertEquals("hash-value", jdbcTemplate.queryForObject(
                "select password_md5 from t_user where account = 'legacy_admin'", String.class));
    }

    @Test
    void relaxesLegacyNotNullSessionIdColumn() {
        jdbcTemplate.execute("alter table shiro_session add column sessionId varchar(128) not null");
        // 迁移前：新代码只写 session_id，旧 sessionId NOT NULL 无默认值 → 插入失败
        assertThrows(Exception.class, () -> jdbcTemplate.update(
                "insert into shiro_session(session_id, session_data) values('sid_before', null)"));

        legacySchemaMigrationRunner.migrate();

        assertDoesNotThrow(() -> jdbcTemplate.update(
                "insert into shiro_session(session_id, session_data) values('sid_after', null)"));
        assertEquals("YES", jdbcTemplate.queryForObject(
                "select is_nullable from information_schema.columns"
                        + " where lower(table_name) = 'shiro_session' and lower(column_name) = 'sessionid'",
                String.class));
    }

    @Test
    void copiesLegacyCreateDtColumn() {
        jdbcTemplate.execute("alter table t_organization add column createDt bigint");
        jdbcTemplate.update("insert into t_organization(parent_id, name, createDt) values(0, '旧公司', 123456789)");

        legacySchemaMigrationRunner.migrate();

        assertEquals(123456789L, jdbcTemplate.queryForObject(
                "select create_dt from t_organization where name = '旧公司'", Long.class));
    }

    @Test
    void migrationIsIdempotent() {
        jdbcTemplate.execute("alter table t_user add column passwordMd5 varchar(128)");
        jdbcTemplate.update("insert into t_user(account, mobile, email, role, salt, passwordMd5)"
                + " values('legacy_admin2', '13900002222', 'legacy2@example.com', 'admin', 'salt', 'hash-2')");
        legacySchemaMigrationRunner.migrate();
        legacySchemaMigrationRunner.migrate();
        assertEquals("hash-2", jdbcTemplate.queryForObject(
                "select password_md5 from t_user where account = 'legacy_admin2'", String.class));
    }
}
