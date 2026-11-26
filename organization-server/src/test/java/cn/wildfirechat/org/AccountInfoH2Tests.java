package cn.wildfirechat.org;

import cn.wildfirechat.org.jpa.User;
import cn.wildfirechat.pojos.OutputApplicationUserInfo;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/** 管理后台账号信息：直接返回 t_user 管理员ID，不依赖 IM 用户信息。 */
@Transactional
class AccountInfoH2Tests extends H2IntegrationTestSupport {

    @Test
    void getAccountReturnsAdminIdInsteadOfLoadingImUser() {
        createAdminUser("org_admin", User.ROLE_ADMIN, 0);
        bindAdmin("org_admin", true);

        RestResult result = service.getAccount();
        assertEquals(0, result.getCode(), () -> result.getMessage());
        OutputApplicationUserInfo info = (OutputApplicationUserInfo) result.getResult();
        assertEquals("org_admin", info.getUserId());
        assertEquals("org_admin", info.getDisplayName());
    }
}
