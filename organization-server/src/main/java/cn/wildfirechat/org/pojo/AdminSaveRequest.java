package cn.wildfirechat.org.pojo;

import java.util.List;

/** 创建/更新管理员请求；password 仅创建时使用 */
public class AdminSaveRequest {
    public String account;
    public String password;
    public String role;
    public Integer status;
    public String mobile;
    public String email;
    public List<AdminScopeInput> scopes;
}
