package cn.wildfirechat.org.jpa;

import org.hibernate.annotations.Type;

import javax.persistence.*;
import java.io.Serializable;

@Entity
@Table(name = "t_user", uniqueConstraints = {
		@UniqueConstraint(columnNames={"mobile"}),
		@UniqueConstraint(columnNames={"email"})
})
public class User implements Serializable {
	@Id
	@Column(length = 64)
	private String account;

	@Column(length = 64)
	private String mobile;

	@Column(length = 64)
	private String email;

	@Column(length = 16)
	private String role;

	@Column(length = 128)
	private String salt;

	@Column(length = 128, name = "password_md5")
	private String passwordMd5;

	/** 账号状态：0 正常 / 1 停用。停用后不能登录，已有会话在停用时被踢出。 */
	@Column(nullable = false, columnDefinition = "integer default 0")
	private int status;

	/** 平台超级管理员：拥有平台全部权限，不属于任何公司/部门 */
	public static final String ROLE_SUPER_ADMIN = "super_admin";
	/** 普通管理员：权限受 t_admin_scope 限制 */
	public static final String ROLE_ADMIN = "admin";
	/** 兼容旧版本的只读管理员：全局只读，不可写 */
	public static final String ROLE_VIEWER = "viewer";

	public int getStatus() {
		return status;
	}

	public void setStatus(int status) {
		this.status = status;
	}

	public boolean isEnabled() {
		return status == 0;
	}

	public boolean isSuperAdmin() {
		return ROLE_SUPER_ADMIN.equals(role);
	}

	public boolean isViewer() {
		return ROLE_VIEWER.equals(role);
	}

	public String getAccount() {
		return account;
	}


	public void setAccount(String account) {
		this.account = account;
	}

	public String getSalt() {
		return salt;
	}

	public void setSalt(String salt) {
		this.salt = salt;
	}

	public String getPasswordMd5() {
		return passwordMd5;
	}

	public void setPasswordMd5(String passwordMd5) {
		this.passwordMd5 = passwordMd5;
	}

	public String getMobile() {
		return mobile;
	}

	public void setMobile(String mobile) {
		this.mobile = mobile;
	}

	public String getEmail() {
		return email;
	}

	public void setEmail(String email) {
		this.email = email;
	}

	public String getRole() {
		return role;
	}

	public void setRole(String role) {
		this.role = role;
	}
}
