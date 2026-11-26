package cn.wildfirechat.org.jpa;

import javax.persistence.*;
import java.io.Serializable;

@Entity
@Table(name = "t_import_job")
public class ImportJobEntity implements Serializable {
    @Id
    @Column(length = 64, name = "job_id")
    public String jobId;

    @Column(length = 16)
    public String status;

    @Column
    public int total;

    @Column
    public int processed;

    @Column(name = "success_count")
    public int successCount;

    @Column(name = "fail_count")
    public int failCount;

    @Column(name = "department_count")
    public int departmentCount;

    @Column(length = 4000, name = "error_message")
    public String errorMessage;

    @Column(length = 4000, name = "fail_details")
    public String failDetails;

    @Column(name = "create_dt")
    public long createDt;

    @Column(name = "update_dt")
    public long updateDt;

    /** 提交导入的管理员账号；普通管理员只能查询自己的任务 */
    @Column(length = 64, name = "operator_account")
    public String operatorAccount;

    /** 导入时使用的管理范围快照（JSON），正式执行前用于复检 */
    @Column(length = 4000, name = "scope_snapshot")
    public String scopeSnapshot;
}
