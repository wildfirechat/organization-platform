package cn.wildfirechat.org.shiro;


import cn.wildfirechat.org.jpa.User;
import cn.wildfirechat.org.jpa.UserRepository;
import org.apache.shiro.authc.*;
import org.apache.shiro.authz.AuthorizationInfo;
import org.apache.shiro.authz.SimpleAuthorizationInfo;
import org.apache.shiro.realm.AuthorizingRealm;
import org.apache.shiro.subject.PrincipalCollection;
import org.apache.shiro.util.ByteSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

@Service
public class PasswordRealm extends AuthorizingRealm {

    @Autowired
    private PasswordMatcher passwordMatcher;
    @Autowired
    private UserRepository userRepository;

    @PostConstruct
    private void initMatcher() {
        setCredentialsMatcher(passwordMatcher);
    }

    @Override
    protected AuthorizationInfo doGetAuthorizationInfo(PrincipalCollection principalCollection) {
        SimpleAuthorizationInfo info = new SimpleAuthorizationInfo();
        if(!principalCollection.isEmpty()) {
            String account = (String)principalCollection.getPrimaryPrincipal();
            Optional<User> optionalUser = userRepository.findByAccount(account);

            if(optionalUser.isPresent() && optionalUser.get().isEnabled()) {
                Set<String> stringSet = new HashSet<>();
                Set<String> roleSet = new HashSet<>();
                String role = optionalUser.get().getRole();
                if (role == null) {
                    role = User.ROLE_VIEWER;
                }
                roleSet.add(role);
                info.setRoles(roleSet);

                if (User.ROLE_SUPER_ADMIN.equals(role)) {
                    stringSet.add("user:view");
                    stringSet.add("user:admin");
                    stringSet.add("user:super");
                } else if (User.ROLE_ADMIN.equals(role)) {
                    stringSet.add("user:view");
                    stringSet.add("user:admin");
                } else {
                    // viewer / 未知角色：最小权限，只读
                    stringSet.add("user:view");
                }
                info.setStringPermissions(stringSet);
            }
        }

        return info;
    }

    @Override
    protected AuthenticationInfo doGetAuthenticationInfo(AuthenticationToken authenticationToken) throws AuthenticationException {
        if(authenticationToken instanceof UsernamePasswordToken) {
            String account = (String) authenticationToken.getPrincipal();
            Optional<User> optionalUser = userRepository.findByAccount(account);
            if (optionalUser.isPresent()) {
                if (!optionalUser.get().isEnabled()) {
                    throw new LockedAccountException("account disabled");
                }
                SimpleAuthenticationInfo simpleAuthenticationInfo = new SimpleAuthenticationInfo(account, optionalUser.get().getPasswordMd5(), getName());
                simpleAuthenticationInfo.setCredentialsSalt(ByteSource.Util.bytes(optionalUser.get().getSalt()));
                return simpleAuthenticationInfo;
            }
        }
        return null;
    }
}