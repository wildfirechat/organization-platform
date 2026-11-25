package cn.wildfirechat.org.pojo;

/** 删除组织前的检查结果：前端据此展示确认文案，服务端仍会再次校验 */
public class OrganizationDeleteInfoPojo {
    public int id;
    public String name;
    public boolean isCompany;
    public int parentId;
    public String parentName;
    public int childCount;
    public int employeeCount;
    public boolean canDelete;
    public String message;
}
