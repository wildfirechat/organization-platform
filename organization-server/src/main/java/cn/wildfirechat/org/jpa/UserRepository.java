package cn.wildfirechat.org.jpa;

import org.springframework.data.repository.CrudRepository;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends CrudRepository<User, String> {
    Optional<User> findByAccount(String account);

    List<User> findAll();

    List<User> findByRole(String role);

    long countByRoleAndStatus(String role, int status);

    long countByRole(String role);
}
