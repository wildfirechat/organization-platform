package cn.wildfirechat.org.jpa;

import javax.persistence.*;
import java.io.Serializable;

@Entity
@Table(name = "t_optlog", indexes = {@Index(name = "idx_optlog_timestamp", columnList = "timestamp")})
public class OperationLogEntity implements Serializable {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column
    public int id;

    @Column(length = 64, name = "user_id")
    public String userId;

    @Column(length = 64)
    public String operation;

    @Column(length = 1024, name = "operation_desc")
    public String operationDesc;

    @Column
    public int result;

    @Column
    public long timestamp;

    /** 操作对象所属公司；0 表示平台级/历史日志（仅超管与只读管理员可见） */
    @Column(name = "company_id", nullable = false, columnDefinition = "integer default 0")
    public int companyId;

    /** 操作对象类型：organization/employee/admin/config/import/executive... */
    @Column(length = 32, name = "target_type")
    public String targetType;

    /** 操作对象 ID */
    @Column(length = 64, name = "target_id")
    public String targetId;
}
