package cn.wildfirechat.org.pojo;

import java.util.ArrayList;
import java.util.List;

/** 管理员账号信息 */
public class AdminPojo {
    public String account;
    public String role;
    public int status;
    public String mobile;
    public String email;
    public boolean superAdmin;
    public boolean readOnly;
    public List<AdminScopePojo> scopes = new ArrayList<>();
}
