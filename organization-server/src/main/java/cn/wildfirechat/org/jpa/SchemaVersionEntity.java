package cn.wildfirechat.org.jpa;

import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.Id;
import javax.persistence.Table;

/** 数据迁移版本表：替代 Flyway（本项目需兼容 MySQL/H2/达梦，SQL 方言差异不适合 Flyway） */
@Entity
@Table(name = "t_schema_version")
public class SchemaVersionEntity {

    @Id
    @Column
    public int version;

    @Column(name = "applied_dt")
    public long appliedDt;

    public SchemaVersionEntity() {
    }

    public SchemaVersionEntity(int version, long appliedDt) {
        this.version = version;
        this.appliedDt = appliedDt;
    }
}
