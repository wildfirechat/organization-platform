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
    /** 只属于本部门、删除后需要移动到上级部门的员工数 */
    public int moveToParentCount;
    /** 同时属于其它部门、删除后只移出本部门、保留其它部门任职的员工数 */
    public int keepOtherDepartmentCount;
    public boolean canDelete;
    public String message;
}
