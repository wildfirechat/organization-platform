package cn.wildfirechat.org.jpa;

import org.springframework.data.repository.CrudRepository;

public interface SchemaVersionRepository extends CrudRepository<SchemaVersionEntity, Integer> {
}
