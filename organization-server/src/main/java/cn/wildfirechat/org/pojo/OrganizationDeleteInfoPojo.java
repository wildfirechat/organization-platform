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
    /** 没有其它部门、但仍在其它公司任职：结束本公司任职但保留 IM 用户 */
    public int leaveCompanyCount;
    /** 没有其它任何任职：结束任职并自动删除 IM 用户 */
    public int leaveAllCount;
    public boolean canDelete;
    public String message;
}
