package cn.wildfirechat.org.config;

import cn.wildfirechat.org.jpa.SystemConfigEntity;
import cn.wildfirechat.org.jpa.SystemConfigRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 平台级配置读写。客户端可见性与通讯录版本号都放在 t_system_config，
 * 这样超级管理员可以在后台修改，不需要改配置文件重启。
 */
@Service
public class SystemConfigService {

    @Autowired
    private SystemConfigRepository systemConfigRepository;

    public String get(String key, String defaultValue) {
        return systemConfigRepository.findById(key)
                .map(entity -> entity.configValue == null ? defaultValue : entity.configValue)
                .orElse(defaultValue);
    }

    public void put(String key, String value) {
        systemConfigRepository.save(new SystemConfigEntity(key, value, System.currentTimeMillis()));
    }

    public String getClientVisibility() {
        String value = get(SystemConfigEntity.KEY_CLIENT_VISIBILITY, SystemConfigEntity.VISIBILITY_ALL);
        if (SystemConfigEntity.VISIBILITY_OWN_COMPANY.equals(value)) {
            return value;
        }
        return SystemConfigEntity.VISIBILITY_ALL;
    }

    public void setClientVisibility(String visibility) {
        String value = SystemConfigEntity.VISIBILITY_OWN_COMPANY.equals(visibility)
                ? SystemConfigEntity.VISIBILITY_OWN_COMPANY : SystemConfigEntity.VISIBILITY_ALL;
        put(SystemConfigEntity.KEY_CLIENT_VISIBILITY, value);
        bumpOrgVersion();
    }

    /** 组织/人员/可见性变更后自增，供客户端判断缓存是否失效 */
    public long bumpOrgVersion() {
        long version;
        try {
            version = Long.parseLong(get(SystemConfigEntity.KEY_CLIENT_ORG_VERSION, "1")) + 1;
        } catch (NumberFormatException e) {
            version = 2;
        }
        put(SystemConfigEntity.KEY_CLIENT_ORG_VERSION, String.valueOf(version));
        return version;
    }

    public long getOrgVersion() {
        try {
            return Long.parseLong(get(SystemConfigEntity.KEY_CLIENT_ORG_VERSION, "1"));
        } catch (NumberFormatException e) {
            return 1L;
        }
    }
}
