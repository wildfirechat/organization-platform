package cn.wildfirechat.org.jpa;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.CrudRepository;
import org.springframework.transaction.annotation.Transactional;

public interface ImportJobErrorRepository extends CrudRepository<ImportJobErrorEntity, Long> {

    Page<ImportJobErrorEntity> findByJobIdOrderByRowNoAscIdAsc(String jobId, Pageable pageable);

    long countByJobId(String jobId);

    @Transactional
    void deleteByJobId(String jobId);
}
