package cn.wildfirechat.org.pojo;

import java.util.List;

/** 管理员管理范围（返回给管理后台） */
public class AdminScopePojo {
    public String scopeType;
    public int organizationId;
    public String organizationName;
    public int companyId;
    public String companyName;
    public boolean includeChildren;
    public boolean companyNode;
}
