package cn.wildfirechat.org.jpa;

import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.Id;
import javax.persistence.Table;

/** 平台级配置项（客户端可见性、通讯录版本号等） */
@Entity
@Table(name = "t_system_config")
public class SystemConfigEntity {

    /** 客户端可见性：全部可见 */
    public static final String KEY_CLIENT_VISIBILITY = "client.visibility";
    public static final String VISIBILITY_ALL = "all";
    public static final String VISIBILITY_OWN_COMPANY = "own_company";

    /** 通讯录版本号，组织/人员变更时自增，供客户端缓存失效 */
    public static final String KEY_CLIENT_ORG_VERSION = "client.org_version";

    @Id
    @Column(length = 64, name = "config_key")
    public String configKey;

    @Column(length = 1024, name = "config_value")
    public String configValue;

    @Column(name = "update_dt")
    public long updateDt;

    public SystemConfigEntity() {
    }

    public SystemConfigEntity(String key, String value, long updateDt) {
        this.configKey = key;
        this.configValue = value;
        this.updateDt = updateDt;
    }
}
